import {MAX_BYTES, Rejected, readBody, validate} from "./schema.js";
import {authorized, hex, keys, notify, open, seal, sha256, tag, validTag} from "./private.js";

export const ORIGIN = "https://feedback.vicofun-support.workers.dev";
const BASE = "/v1/reports";
const TICKET = /^\/v1\/reports\/(VF-[a-f0-9]{24})$/;
const HOUR = 3600000, DAY = HOUR * 24, RETENTION = DAY * 7;
const defaults = {"cache-control": "private, no-store", "x-content-type-options": "nosniff"};
function reply(status, value) {
  if (value === undefined) return new Response(null, {status, headers: defaults});
  return Response.json(value, {status, headers: defaults});
}
const failure = err => reply(err instanceof Rejected ? err.status : 503);
const hour = () => Math.floor(Date.now() / HOUR);
const admission = (window, client, digest) => "submit/" + window + "/" + client + "/" + digest;

export default {
  async fetch(req, env) {
    try {
      const {origin, pathname: path, search} = new URL(req.url);
      if (origin !== ORIGIN || search) return reply(404);
      if (path === "/v1/health" && req.method === "GET") {
        await keys(env);
        return reply(200, {ready: true});
      }
      const submit = path === BASE && req.method === "POST";
      if (!submit && !(path === BASE && req.method === "GET") &&
          !(TICKET.test(path) && ["GET", "DELETE"].includes(req.method))) return reply(404);
      const config = await keys(env);
      const headers = {};
      if (submit) {
        if (req.headers.has("origin") || req.headers.has("authorization")) return reply(403);
        if (req.headers.has("content-encoding") ||
            !/^application\/json\s*;\s*charset=utf-8$/i.test(req.headers.get("content-type") ?? "")) return reply(415);
        const size = req.headers.get("content-length");
        if (size && (!/^[0-9]+$/.test(size) || Number(size) > MAX_BYTES)) return reply(413);
        const digest = req.headers.get("x-report-sha256");
        const ip = req.headers.get("cf-connecting-ip");
        if (!ip || !digest || !/^[a-f0-9]{64}$/.test(digest)) return reply(400);
        const window = hour();
        const client = await tag(config.mac, "ip/" + window + "/" + ip);
        headers["x-digest"] = digest;
        headers["x-client"] = client;
        headers["x-admission"] = await tag(config.mac, admission(window, client, digest));
      } else {
        if (!await authorized(req, config)) return reply(404);
        // Recheck access at the storage boundary. The bearer is never sent
        // to GitHub, stored in SQLite or passed with a submission.
        headers.authorization = req.headers.get("authorization");
      }
      const inbox = env.REPORTS.get(env.REPORTS.idFromName("inbox-v1"));
      return await inbox.fetch(new Request("https://vault.invalid" + path, {
        method: req.method, headers, ...(submit ? {body: req.body, duplex: "half"} : {}),
      }));
    } catch (err) { return failure(err); }
  },
};

export class ReportVault {
  constructor(ctx, env) {
    this.env = env;
    this.storage = ctx.storage;
    this.sql = this.storage.sql;
    // Never put address-derived tags in SQL, the WAL or recoverable backups.
    this.clients = new Map();
    this.window = hour();
    this.sql.exec("CREATE TABLE IF NOT EXISTS reports (id TEXT PRIMARY KEY, digest TEXT UNIQUE NOT NULL, " +
      "expires INTEGER NOT NULL, iv BLOB NOT NULL, body BLOB NOT NULL, sent INTEGER NOT NULL DEFAULT 0)");
    this.sql.exec("CREATE INDEX IF NOT EXISTS expiry ON reports(expires)");
    this.sql.exec("CREATE TABLE IF NOT EXISTS limits (bucket TEXT PRIMARY KEY, hits INTEGER, expires INTEGER)");
    this.sql.exec("CREATE INDEX IF NOT EXISTS window ON limits(expires)");
  }

  one(query, ...params) {
    return this.sql.exec(query, ...params).toArray()[0];
  }

  // No awaits between checking and incrementing. All callers share one object.
  count(name, period, max) {
    const window = Math.floor(Date.now() / period);
    const key = name + "/" + window;
    if (this.one("SELECT hits FROM limits WHERE bucket=?", key)?.hits >= max) throw new Rejected(429);
    this.sql.exec("INSERT INTO limits VALUES (?,1,?) ON CONFLICT(bucket) DO UPDATE SET hits=hits+1",
      key, (window + 1) * period);
  }

  async schedule(time) {
    const current = await this.storage.getAlarm();
    if (current === null || current <= Date.now() || time < current) await this.cleanup(time);
  }

  async alarm() { await this.cleanup(Infinity); }

  async cleanup(deadline) {
    const now = Date.now();
    if (this.window !== hour()) {
      this.clients.clear();
      this.window = hour();
    }
    this.sql.exec("DELETE FROM reports WHERE expires<=?", now);
    this.sql.exec("DELETE FROM limits WHERE expires<=?", now);
    const next = this.one("SELECT min(t) AS t FROM (SELECT min(expires) t FROM reports UNION ALL SELECT min(expires) t FROM limits)");
    const target = Math.min(deadline, next.t ?? Infinity);
    if (Number.isFinite(target)) await this.storage.setAlarm(target);
  }

  async fetch(req) {
    try {
      const config = await keys(this.env);
      const path = new URL(req.url).pathname;
      if (req.method === "POST" && path === BASE) return await this.submit(req, config);
      if (!await authorized(req, config)) return reply(404);
      await this.schedule(Infinity);
      if (req.method === "GET" && path === BASE) {
        const rows = this.sql.exec("SELECT id,expires,sent FROM reports WHERE expires>? ORDER BY expires", Date.now()).toArray();
        return reply(200, rows);
      }
      const id = TICKET.exec(path)?.[1];
      if (!id) return reply(404);
      if (req.method === "DELETE") {
        const removed = this.one("DELETE FROM reports WHERE id=? RETURNING id", id);
        return reply(removed ? 204 : 404);
      }
      if (req.method !== "GET") return reply(404);
      const row = this.one("SELECT * FROM reports WHERE id=? AND expires>?", id, Date.now());
      if (!row) return reply(404);
      const data = await open(config.aes, row);
      const digest = await sha256(data);
      if (row.digest !== await tag(config.mac, "report/" + digest)) return reply(503);
      if (!this.one("SELECT id FROM reports WHERE id=? AND expires>?", id, Date.now())) return reply(404);
      return new Response(data, {headers: {...defaults, "content-type": "application/json",
        "content-disposition": 'attachment; filename="' + id + '.json"', "x-report-sha256": digest}});
    } catch (err) { return failure(err); }
  }

  async submit(req, {mac, aes, github}) {
    const client = req.headers.get("x-client");
    const expected = req.headers.get("x-digest");
    const window = hour();
    if (!client || !expected || !/^[a-f0-9]{64}$/.test(client) || !/^[a-f0-9]{64}$/.test(expected) ||
        !await validTag(mac, admission(window, client, expected), req.headers.get("x-admission"))) return reply(404);
    await this.schedule((window + 1) * HOUR);
    if (window !== hour()) return reply(429);
    if (this.window !== window) {
      this.clients.clear();
      this.window = window;
    }
    const clientHits = this.clients.get(client) ?? {attempts: 0, reports: 0};
    if (clientHits.attempts >= 24) return reply(429);
    // Never charge blocked clients or retain new tags once the global bucket is full.
    this.count("attempts", HOUR, 600);
    clientHits.attempts++;
    this.clients.set(client, clientHits);
    const data = await readBody(req.body);
    const hash = await sha256(data);
    if (hash !== expected) return reply(400);
    const digest = await tag(mac, "report/" + hash);
    const lookup = () => this.one("SELECT id,sent FROM reports WHERE digest=? AND expires>?", digest, Date.now());
    const duplicate = row => row.sent ? reply(200, {id: row.id, sha256: hash}) : reply(409);
    const known = lookup();
    if (known) return duplicate(known);
    await validate(data);
    const id = "VF-" + hex(crypto.getRandomValues(new Uint8Array(12)));
    const expires = Date.now() + RETENTION;
    const [iv, body] = await seal(aes, {id, digest, expires}, data);
    const existing = this.storage.transactionSync(() => {
      const prior = lookup();
      if (prior) return prior;
      if (window !== hour() || clientHits.reports >= 5) throw new Rejected(429);
      this.count("reports", DAY, 60);
      clientHits.reports++;
      this.sql.exec("DELETE FROM reports WHERE digest=? AND expires<=?", digest, Date.now());
      this.sql.exec("INSERT INTO reports(id,digest,expires,iv,body) VALUES (?,?,?,?,?)", id, digest, expires, iv, body);
    });
    if (existing) return duplicate(existing);
    // Commit before contacting GitHub. A pending row suppresses concurrent
    // sends and survives a lost response or object restart.
    await this.storage.sync();
    const status = await notify(github, id);
    try {
      if (status === 201) {
        if (!this.one("UPDATE reports SET sent=1 WHERE id=? RETURNING id", id)) return reply(409);
        await this.storage.sync();
        return reply(201, {id, sha256: hash});
      }
      if (status !== 409) this.sql.exec("DELETE FROM reports WHERE id=? AND sent=0", id);
      return reply(status);
    } catch { return reply(409); }
  }
}
