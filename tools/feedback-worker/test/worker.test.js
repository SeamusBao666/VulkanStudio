import test from "node:test";
import assert from "node:assert/strict";
import {DatabaseSync} from "node:sqlite";
import {readFileSync} from "node:fs";
import {createHash, generateKeyPairSync, randomBytes, verify} from "node:crypto";
import {deflateSync, crc32} from "node:zlib";
import worker, {ORIGIN, ReportVault} from "../src/worker.js";
import {admin as cli} from "../admin.mjs";

const pair = generateKeyPairSync("rsa", {modulusLength: 2048});
const secrets = {
  GITHUB_APP_ID: "101",
  GITHUB_INSTALLATION_ID: "202",
  GITHUB_REPOSITORY: "test-org/synthetic-inbox",
  REPORT_KEY: randomBytes(32).toString("base64"),
  ADMIN_BEARER: randomBytes(32).toString("hex"),
  GITHUB_APP_PRIVATE_KEY: pair.privateKey.export({format: "pem", type: "pkcs8"}),
};
const hash = data => createHash("sha256").update(data).digest("hex");
const valid = {v: 1, nonce: randomBytes(16).toString("hex"), kind: "bug", description: '私人内容 "x": 😀', steps: "一\n二"};
const report = {...valid,
  state: {version: "0.19.0", api: 36, abi: "x86_64", driver: "ADK", model: "model-1", code: "CX-TEST-001", busy: false},
  source: {file: "main.cpp", text: "int main() { return 0; }"}, context: "synthetic", frame: png(),
};
const repo = secrets.GITHUB_REPOSITORY;
const topic = /^VicoFun feedback VF-[0-9a-f]{24}$/;
const root = "/v1/reports";
const health = "/v1/health";

// Offline by construction. No passthrough to native fetch, filesystem secrets or accounts.
globalThis.fetch = () => { throw new Error("unexpected network request"); };

function png(width = 1, height = 1, inflated = 4, options = {}) {
  function u32(n) { const buf = Buffer.alloc(4); buf.writeUInt32BE(n); return buf; }
  function chunk(name, buf) {
    const block = Buffer.concat([Buffer.from(name), buf]);
    return Buffer.concat([u32(buf.length), block, u32(crc32(block))]);
  }
  return Buffer.concat([Buffer.from("89504e470d0a1a0a", "hex"),
    chunk("IHDR", Buffer.concat([u32(width), u32(height), Buffer.from([8, 2, 0, 0, options.interlace ?? 0])])),
    chunk("IDAT", deflateSync(Buffer.alloc(inflated, options.filter ?? 0), {level: options.level})),
    chunk("IEND", Buffer.alloc(0))]).toString("base64");
}

// Real SQLite, same SQL, crypto, transport and handlers as the deployed module.
// Only the DO binding, transaction/alarm interface and GitHub edge are simulated.
function fixture(t, overrides = {}) {
  const db = new DatabaseSync(":memory:");
  const mock = {issues: [], mode: "", errors: [], outbound: 0};
  const storage = {
    sql: {exec(query, ...args) {
      const rows = db.prepare(query).all(...args.map(x => x instanceof ArrayBuffer ? new Uint8Array(x) : x));
      return {toArray: () => rows};
    }},
    transactionSync(fn) {
      db.exec("BEGIN");
      try { const result = fn(); db.exec("COMMIT"); return result; }
      catch (err) { db.exec("ROLLBACK"); throw err; }
    },
    async sync() {},
    async setAlarm(ms) { mock.alarm = ms; },
    async getAlarm() { return mock.alarm ?? null; },
  };
  let vault;
  const env = {...secrets, REPORTS: {idFromName: n => n, get: () => vault}, ...overrides};
  const restart = () => { vault = new ReportVault({storage}, env); };
  restart();
  t.mock.method(globalThis, "fetch", async (url, opts) => {
    mock.outbound++;
    try {
      assert.equal(opts.redirect, "error");
      const base = "https://api.github.com";
      const auth = opts.headers.Authorization;
      if (url === base + "/app/installations/" + secrets.GITHUB_INSTALLATION_ID + "/access_tokens") {
        assert.equal(opts.method, "POST");
        const [header, payload, sig] = auth.slice(7).split(".");
        assert.equal(JSON.parse(Buffer.from(payload, "base64url")).iss, secrets.GITHUB_APP_ID);
        assert.ok(verify("RSA-SHA256", Buffer.from(header + "." + payload), pair.publicKey, Buffer.from(sig, "base64url")));
        assert.deepEqual(JSON.parse(opts.body), {repositories: ["synthetic-inbox"], permissions: {issues: "write"}});
        if (mock.mode === "unauthorized") return new Response("upstream secret", {status: 401});
        return Response.json({token: "fake-token"}, {status: 201});
      }
      assert.equal(auth, "Bearer fake-token");
      if (url === base + "/repos/" + repo) {
        assert.equal(opts.method, "GET");
        return Response.json({full_name: mock.mode === "moved" ? "other/repo" : repo,
          private: mock.mode !== "public", visibility: "private", has_issues: mock.mode !== "disabled"});
      }
      assert.equal(url, base + "/repos/" + repo + "/issues");
      assert.equal(opts.method, "POST");
      const ticket = JSON.parse(opts.body);
      assert.deepEqual(Object.keys(ticket), ["title"]);
      assert.match(ticket.title, topic);
      if (mock.mode === "limited") return new Response("upstream secret", {status: 429});
      if (mock.mode === "rejected") return new Response("upstream secret", {status: 422});
      mock.issues.push(ticket.title);
      if (mock.gate) await mock.gate;
      if (mock.mode === "timeout") throw new Error("upstream secret");
      if (mock.mode === "malformed") return Response.json({number: 55}, {status: 201});
      if (mock.mode === "gateway") return new Response("upstream secret", {status: 502});
      return Response.json({...ticket, number: 1}, {status: 201});
    } catch (err) {
      if (err.message !== "upstream secret") mock.errors.push(err);
      throw err;
    }
  });
  t.after(() => { db.close(); if (mock.errors.length) throw mock.errors[0]; });
  const request = (path, options) => worker.fetch(new Request(ORIGIN + path, options), env);
  const admin = (suffix = "", method = "GET", token = secrets.ADMIN_BEARER) =>
    request(root + suffix, {method, headers: {Authorization: "Bearer " + token}});
  const submit = (body, headers) => {
    const data = Buffer.isBuffer(body) ? body : Buffer.from(JSON.stringify(body));
    return request(root, {method: "POST", body: data, headers: {
      "CF-Connecting-IP": "192.0.2.1", "Content-Type": "application/json; charset=utf-8",
      "X-Report-SHA256": hash(data), ...headers,
    }});
  };
  return {mock, request, submit, db, admin, restart, alarm: () => vault.alarm(),
    direct: req => vault.fetch(req)};
}

async function roundtrip(t, bytes) {
  const {request, admin, submit, mock, db, restart, direct} = fixture(t);
  const check = await request(health);
  assert.equal(check.status, 200);
  assert.deepEqual(await check.json(), {ready: true});
  assert.equal(mock.outbound, 0);
  const first = await submit(bytes);
  assert.equal(first.status, 201);
  assert.equal(first.headers.get("content-type"), "application/json");
  const receipt = await first.json();
  assert.match(receipt.id, /^VF-[0-9a-f]{24}$/);
  assert.deepEqual(receipt, {id: receipt.id, sha256: hash(bytes)});
  assert.deepEqual(mock.issues, ["VicoFun feedback " + receipt.id]);
  const row = db.prepare("SELECT * FROM reports").get();
  assert.equal(row.body.length, bytes.length + 16);
  assert.ok(!Buffer.from(row.body).includes(bytes));
  assert.notEqual(row.digest, hash(bytes));
  assert.ok(mock.alarm > 0);
  restart();
  const again = await submit(bytes);
  assert.equal(again.status, 200);
  assert.deepEqual(await again.json(), receipt);
  assert.equal(mock.outbound, 3);
  const path = "/" + receipt.id;
  assert.equal((await request(root + path)).status, 404);
  assert.equal((await direct(new Request("https://vault.invalid" + root + path))).status, 404);
  assert.equal((await direct(new Request("https://vault.invalid" + root + path, {method: "DELETE"}))).status, 404);
  assert.equal((await admin(path, "DELETE", "0".repeat(64))).status, 404);
  assert.equal((await admin(path + "?token=bad")).status, 404);
  const result = await admin(path);
  assert.equal(result.headers.get("x-report-sha256"), hash(bytes));
  assert.equal(result.headers.get("cache-control"), "private, no-store");
  assert.deepEqual(Buffer.from(await result.arrayBuffer()), bytes);
  assert.equal((await admin(path, "DELETE")).status, 204);
  assert.equal((await admin(path)).status, 404);
  assert.deepEqual(await (await admin()).json(), []);
}

test("actual worker + SQLite, encrypted exact bytes, private receipt, restart, auth and delete",
  t => roundtrip(t, Buffer.from(JSON.stringify(report, null, 2) + "\n")));

test("general feedback with optional attachments survives restart without exposing its contents",
  t => roundtrip(t, Buffer.from(JSON.stringify({...report, kind: "feedback", steps: ""}))));

test("v1 feedback, bug and idea retain their kind and deduplicate only exact submissions", async t => {
  const {submit, admin, mock} = fixture(t);
  const ids = new Set();
  for (const kind of ["feedback", "bug", "idea"]) {
    const body = {...valid, kind, steps: ""};
    const first = await submit(body);
    assert.equal(first.status, 201);
    const receipt = await first.json();
    ids.add(receipt.id);
    assert.equal(receipt.sha256, hash(JSON.stringify(body)));
    assert.deepEqual(await (await admin("/" + receipt.id)).json(), body);
    const repeat = await submit(body);
    assert.equal(repeat.status, 200);
    assert.deepEqual(await repeat.json(), receipt);
  }
  assert.equal(ids.size, 3);
  assert.deepEqual(mock.issues, [...ids].map(id => "VicoFun feedback " + id));
});

test("general feedback rejects ambiguous kind, empty description and undeclared fields", async t => {
  const {submit, mock, db} = fixture(t);
  const body = {...valid, kind: "feedback", steps: ""};
  for (const bad of [
    {...body, kind: "Feedback"}, {...body, kind: ["feedback"]}, {...body, description: " "},
    {...body, email: "hidden"}, Buffer.from('{"kind":"bug",' + JSON.stringify(body).slice(1)),
  ]) assert.equal((await submit(bad)).status, 400);
  assert.equal(mock.outbound, 0);
  assert.equal(db.prepare("SELECT count(*) n FROM reports").get().n, 0);
});

if (process.env.FEEDBACK_FIXTURE) {
  test("Android synthetic payload round trip", t => roundtrip(t, readFileSync(process.env.FEEDBACK_FIXTURE)));
}

for (const [name, overrides] of Object.entries({
  "invalid key": {GITHUB_APP_PRIVATE_KEY: "placeholder"},
  "missing app": {GITHUB_APP_ID: undefined},
  "missing installation": {GITHUB_INSTALLATION_ID: undefined},
  "missing repository": {GITHUB_REPOSITORY: undefined},
  "invalid app": {GITHUB_APP_ID: "0"},
  "invalid installation": {GITHUB_INSTALLATION_ID: "202?query"},
  "invalid repository": {GITHUB_REPOSITORY: "test-org/.."},
  "repository with extra path": {GITHUB_REPOSITORY: "test-org/inbox/issues"},
})) {
  test(name + " fails closed before storage or notification", async t => {
    const {request, submit, mock, db} = fixture(t, overrides);
    for (const res of [await request(health), await submit(valid)]) {
      assert.equal(res.status, 503);
      assert.equal(await res.text(), "");
    }
    assert.equal(db.prepare("SELECT count(*) n FROM reports").get().n, 0);
    assert.equal(mock.outbound, 0);
  });
}

test("edge and vault reject anonymous, malformed and incorrect list, read and delete requests", async t => {
  const {request, direct, submit, admin, mock} = fixture(t);
  const {id} = await (await submit(valid)).json();
  for (const [method, path] of [["GET", root], ["GET", root + "/" + id], ["DELETE", root + "/" + id]]) {
    for (const authorization of [undefined, "Basic fixture", "Bearer bad", "Bearer " + "0".repeat(64)]) {
      const options = {method, headers: authorization ? {Authorization: authorization} : {}};
      for (const res of [await request(path, options), await direct(new Request(ORIGIN + path, options))]) {
        assert.equal(res.status, 404);
        assert.equal(res.headers.get("cache-control"), "private, no-store");
        assert.equal(res.headers.has("x-report-sha256"), false);
        assert.equal(await res.text(), "");
      }
    }
  }
  assert.deepEqual(await (await admin("/" + id)).json(), valid);
  assert.equal(mock.issues.length, 1);
});

test("a new form nonce prevents unrelated identical submissions from coalescing", async t => {
  const {submit, mock} = fixture(t);
  for (const nonce of [undefined, 123, "A".repeat(32), "0".repeat(31), "f".repeat(33)])
    assert.equal((await submit({...valid, nonce})).status, 400);
  const other = {...valid, nonce: randomBytes(16).toString("hex")};
  const first = await (await submit(valid)).json();
  const second = await (await submit(other)).json();
  assert.notEqual(first.id, second.id);
  assert.notEqual(first.sha256, second.sha256);
  assert.deepEqual(await (await submit(other)).json(), second);
  assert.equal(mock.issues.length, 2);
});

test("reject wrong digest, type, body, controls, malformed PNG and duplicate keys", async t => {
  const {submit, mock} = fixture(t);
  assert.equal((await submit(valid, {"Content-Type": "text/plain"})).status, 415);
  assert.equal((await submit(valid, {"X-Report-SHA256": "0".repeat(64)})).status, 400);
  assert.equal((await submit(Buffer.alloc(768 * 1024 + 1))).status, 413);
  for (const bad of [
    {...valid, kind: "unknown"}, {...valid, email: "hidden"}, {...valid, steps: "\u0000"},
    {...valid, description: "😀".repeat(1501)}, {...valid, steps: "\udfff"}, {...valid, steps: "\u202e"},
    {...report, source: {file: "../main.cpp", text: "x"}}, {...report, context: "x".repeat(4001)},
    {...report, state: {...report.state, driver: "other"}}, {...report, state: {...report.state, key: "secret"}},
    {...report, frame: png(1025)}, {...report, frame: png(1, 1, 10000)}, {...report, frame: png(1, 1, 4, {filter: 5})},
    {...report, frame: report.frame.slice(0, -5) + "AAAAA"}, {...report, frame: "data:image/png;base64," + report.frame},
    {...report, frame: "A".repeat(524292)}, Buffer.from('{"\\u0076":1,' + JSON.stringify(valid).slice(1)),
    Buffer.from([255]), Buffer.from([239,187,191,...Buffer.from(JSON.stringify(valid))]),
  ]) {
    const res = await submit(bad);
    assert.equal(res.status, 400);
    assert.equal(await res.text(), "");
  }
  assert.equal(mock.outbound, 0);
});

test("bounded large frame, full-size scanlines, and Adam7 filters", async t => {
  const {submit} = fixture(t);
  const frame = png(512, 255, 255 * (512 * 3 + 1), {level: 0});
  assert.ok(frame.length > 520000);
  const big = {...report, source: {file: "project.cpp", text: "测".repeat(24000)}, frame};
  assert.equal((await submit(big)).status, 201);
  assert.equal((await submit({...report, frame: png(1024, 1024, 1024 * (1024 * 3 + 1))})).status, 201);
  assert.equal((await submit({...report, frame: png(1, 1, 4, {interlace: 1})})).status, 201);
});

test("direct DO submission requires an edge proof, address tags stay out of SQLite", async t => {
  const {direct, mock, db, submit, alarm} = fixture(t);
  const data = JSON.stringify(valid);
  const forged = new Request("https://vault.invalid" + root, {
    method: "POST", body: data, headers: {"x-client": "a".repeat(64), "x-digest": hash(data),
      "x-admission": "b".repeat(64)},
  });
  assert.equal((await direct(forged)).status, 404);
  assert.equal(mock.outbound, 0);
  assert.equal((await submit(valid, {"x-client": "impersonation", "x-admission": "fake"})).status, 201);
  const counters = db.prepare("SELECT bucket FROM limits").all();
  assert.equal(counters.length, 2);
  for (const row of counters) assert.match(row.bucket, /^(attempts|reports)\/[0-9]+$/);
  const first = mock.alarm;
  assert.ok(first > Date.now() && first <= Date.now() + 3600000);
  t.mock.method(Date, "now", () => first + 1);
  mock.alarm = null;
  await alarm();
  assert.ok(mock.alarm > first);
  assert.equal(db.prepare("SELECT count(*) n FROM reports").get().n, 1);
});

test("preflight rejects non-private repo, respects upstream quota and no ambiguous retry", async t => {
  const {submit, mock, admin, restart} = fixture(t);
  mock.mode = "public";
  assert.equal((await submit(valid)).status, 503);
  mock.mode = "limited";
  assert.equal((await submit(valid)).status, 429);
  assert.deepEqual(await (await admin()).json(), []);
  mock.mode = "timeout";
  assert.equal((await submit(valid)).status, 409);
  restart();
  assert.equal((await submit(valid)).status, 409);
  assert.equal(mock.issues.length, 1);
  assert.equal((await (await admin()).json())[0].sent, 0);
});

test("failed authorization, wrong target, disabled issues and explicit rejection leave no report", async t => {
  const {submit, mock, admin} = fixture(t);
  for (const mode of ["unauthorized", "moved", "disabled", "rejected"]) {
    mock.mode = mode;
    const res = await submit(valid);
    assert.equal(res.status, 503);
    assert.equal(await res.text(), "");
    assert.deepEqual(await (await admin()).json(), []);
  }
  assert.equal(mock.issues.length, 0);
});

test("unconfirmed issue response is never a receipt and never silently retried", async t => {
  const {submit, mock, admin, restart} = fixture(t);
  for (const mode of ["malformed", "gateway"]) {
    mock.mode = mode;
    const data = {...valid, nonce: randomBytes(16).toString("hex")};
    const res = await submit(data);
    assert.equal(res.status, 409);
    assert.equal(await res.text(), "");
    restart();
    assert.equal((await submit(data)).status, 409);
  }
  assert.equal(mock.issues.length, 2);
  const rows = await (await admin()).json();
  assert.deepEqual(rows.map(r => r.sent), [0, 0]);
});

test("in-flight duplicate returns 409 and creates only one notification", {timeout: 5000}, async t => {
  const {mock, submit} = fixture(t);
  let unlock;
  mock.gate = new Promise(resolve => { unlock = resolve; });
  const first = submit(valid);
  for (let i = 0; i < 100 && !mock.issues.length; i++) await new Promise(resolve => setTimeout(resolve, 5));
  assert.equal(mock.issues.length, 1);
  assert.equal((await submit(valid)).status, 409);
  unlock();
  assert.equal((await first).status, 201);
  assert.equal(mock.issues.length, 1);
});

test("admin CLI only targets pinned origin, verifies bytes, requires exact delete confirmation", async t => {
  const {submit, request} = fixture(t);
  const {id} = await (await submit(valid)).json();
  let saved;
  const run = args => cli(args, secrets.ADMIN_BEARER, (url, opts) => {
    assert.equal(new URL(url).origin, ORIGIN);
    assert.equal(opts.redirect, "error");
    return request(new URL(url).pathname, opts);
  }, (name, data) => { saved = {name, data}; });
  assert.ok((await run(["list"])).startsWith(id + " sent "));
  await assert.rejects(run(["get", "../" + id]));
  await run(["get", id]);
  assert.equal(saved.name, id + ".json");
  assert.equal(Buffer.from(saved.data).toString(), JSON.stringify(valid));
  await assert.rejects(run(["delete", id]));
  await assert.rejects(run(["delete", id, "other"]));
  await run(["delete", id, id]);
  assert.equal(await run(["list"]), "");
});

test("quota cannot be bypassed with forwarded headers", async t => {
  const {submit, mock} = fixture(t);
  for (let i = 0; i < 6; i++) {
    const res = await submit({...valid, steps: String(i)}, {"X-Forwarded-For": "192.0.2." + i});
    assert.equal(res.status, i === 5 ? 429 : 201);
  }
  assert.equal(mock.issues.length, 5);
});

test("over-limit attempts do not consume the global budget of other addresses", async t => {
  const now = Date.now();
  t.mock.method(Date, "now", () => now);
  const {submit, db, mock} = fixture(t);
  const bad = {"X-Report-SHA256": "0".repeat(64)};
  for (let i = 0; i < 24; i++) assert.equal((await submit(valid, bad)).status, 400);
  const attempts = db.prepare("SELECT hits FROM limits WHERE bucket LIKE 'attempts/%'");
  assert.equal(attempts.get().hits, 24);
  db.exec("UPDATE limits SET hits=599 WHERE bucket LIKE 'attempts/%'");
  assert.equal((await submit(valid)).status, 429);
  assert.equal(attempts.get().hits, 599);
  assert.equal((await submit(valid, {"CF-Connecting-IP": "192.0.2.2"})).status, 201);
  assert.equal(attempts.get().hits, 600);
  assert.equal((await submit(valid, {"CF-Connecting-IP": "192.0.2.3"})).status, 429);
  assert.equal(mock.issues.length, 1);
});

test("tamper protection, expiration before alarm and permanent removal from live tables", async t => {
  const {submit, admin, db, alarm} = fixture(t);
  const {id} = await (await submit(valid)).json();
  db.exec("UPDATE reports SET expires=expires+1000");
  assert.equal((await admin("/" + id)).status, 503);
  const later = Date.now() + 8 * 86400000;
  t.mock.method(Date, "now", () => later);
  assert.equal((await admin("/" + id)).status, 404);
  await alarm();
  assert.equal(db.prepare("SELECT count(*) n FROM reports").get().n, 0);
  assert.equal(db.prepare("SELECT count(*) n FROM limits").get().n, 0);
});
