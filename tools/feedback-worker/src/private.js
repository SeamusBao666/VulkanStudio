const encoder = new TextEncoder();
const bytes = s => encoder.encode(s);
const raw = s => Uint8Array.from(atob(s), c => c.charCodeAt(0));
export const hex = buffer => Array.from(new Uint8Array(buffer), b => b.toString(16).padStart(2, "0")).join("");
export const sha256 = async data => hex(await crypto.subtle.digest("SHA-256", data));
const cache = new WeakMap();

const githubId = value => typeof value === "string" && /^[1-9][0-9]{0,19}$/.test(value);

async function load(env) {
  const {GITHUB_APP_ID: app, GITHUB_INSTALLATION_ID: installation, GITHUB_REPOSITORY: repository} = env;
  if (!githubId(app) || !githubId(installation) || typeof repository !== "string" ||
      !/^[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?\/[A-Za-z0-9._-]{1,100}$/.test(repository) ||
      /\/\.{1,2}$/.test(repository)) throw new Error();
  const seed = raw(env.REPORT_KEY);
  const key = env.GITHUB_APP_PRIVATE_KEY?.trim().match(
    /^-----BEGIN PRIVATE KEY-----\s+([a-zA-Z0-9+/=\r\n]+)\s+-----END PRIVATE KEY-----$/);
  if (!env.REPORTS?.idFromName || !env.REPORTS?.get || !key ||
      seed.length !== 32 || new Set(seed).size < 12 ||
      typeof env.ADMIN_BEARER !== "string" || !/^[a-f0-9]{64}$/.test(env.ADMIN_BEARER) ||
      new Set(env.ADMIN_BEARER).size < 8 || hex(seed) === env.ADMIN_BEARER) throw new Error();
  const root = await crypto.subtle.importKey("raw", seed, "HKDF", false, ["deriveKey"]);
  const derive = (context, algorithm, usage) => crypto.subtle.deriveKey({
    name: "HKDF", hash: "SHA-256", salt: bytes("VicoFun/feedback/v1"), info: bytes(context),
  }, root, algorithm, false, usage);
  const [aes, mac, rsa] = await Promise.all([
    derive("body", {name: "AES-GCM", length: 256}, ["encrypt", "decrypt"]),
    derive("tags", {name: "HMAC", hash: "SHA-256", length: 256}, ["sign", "verify"]),
    crypto.subtle.importKey("pkcs8", raw(key[1].replace(/\s/g, "")),
      {name: "RSASSA-PKCS1-v1_5", hash: "SHA-256"}, false, ["sign"]),
  ]);
  if (rsa.algorithm.modulusLength < 2048) throw new Error();
  const admin = await crypto.subtle.sign("HMAC", mac, bytes("admin/" + env.ADMIN_BEARER));
  return {aes, mac, admin, github: {rsa, app, installation, repository}};
}

export async function keys(env) {
  if (!cache.has(env)) cache.set(env, await load(env));
  return cache.get(env);
}

export async function authorized(req, {mac, admin}) {
  const match = req.headers.get("Authorization")?.match(/^Bearer ([0-9a-f]{64})$/);
  return Boolean(match) && crypto.subtle.verify("HMAC", mac, admin, bytes("admin/" + match[1]));
}

export async function tag(mac, text) {
  return hex(await crypto.subtle.sign("HMAC", mac, bytes(text)));
}

export function validTag(mac, text, signature) {
  if (!signature || !/^[a-f0-9]{64}$/.test(signature)) return false;
  const decoded = Uint8Array.from(signature.match(/../g), b => parseInt(b, 16));
  return crypto.subtle.verify("HMAC", mac, decoded, bytes(text));
}

function aad({id, digest, expires}) {
  return bytes(JSON.stringify([1, id, digest, expires]));
}

export async function seal(aes, info, data) {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const ciphertext = await crypto.subtle.encrypt({name: "AES-GCM", iv, additionalData: aad(info)}, aes, data);
  return [iv.buffer, ciphertext];
}

export async function open(aes, row) {
  return crypto.subtle.decrypt({name: "AES-GCM", iv: row.iv, additionalData: aad(row)}, aes, row.body);
}

const url64 = data => btoa(data).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");

async function jwt(key, app) {
  const now = Math.floor(Date.now() / 1000);
  const payload = url64(JSON.stringify({alg: "RS256", typ: "JWT"})) + "." +
    url64(JSON.stringify({iat: now - 60, exp: now + 480, iss: app}));
  const signature = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, bytes(payload));
  return payload + "." + url64(String.fromCharCode(...new Uint8Array(signature)));
}

function api(signal, path, token, body) {
  return fetch("https://api.github.com" + path, {
    method: body ? "POST" : "GET", redirect: "error", signal,
    headers: {
      Accept: "application/vnd.github+json", "User-Agent": "VicoFun-Worker",
      Authorization: "Bearer " + token, "X-GitHub-Api-Version": "2026-03-10",
      "Content-Type": "application/json",
    },
    body: body && JSON.stringify(body),
  });
}

// This boundary receives only the random ticket, never the submitted fields.
// A lost response after POST is ambiguous and must not trigger another issue.
export async function notify({rsa, app, installation, repository}, id) {
  let dispatched = false;
  try {
    // Share a single deadline within the Android client's read timeout.
    const signal = AbortSignal.timeout(8500);
    const auth = await api(signal, "/app/installations/" + installation + "/access_tokens", await jwt(rsa, app), {
      repositories: [repository.split("/")[1]], permissions: {issues: "write"},
    });
    if (auth.status !== 201) return auth.status === 429 ? 429 : 503;
    const {token} = await auth.json();
    if (typeof token !== "string" || !token) return 503;
    const path = "/repos/" + repository;
    const meta = await api(signal, path, token);
    if (meta.status !== 200) return meta.status === 429 ? 429 : 503;
    const repo = await meta.json();
    if (repo.full_name !== repository || repo.private !== true || repo.visibility !== "private" ||
        repo.has_issues !== true) return 503;
    const title = "VicoFun feedback " + id;
    dispatched = true;
    const res = await api(signal, path + "/issues", token, {title});
    if (res.status === 429) return 429;
    if ([400, 401, 403, 404, 410, 422].includes(res.status)) return 503;
    if (res.status !== 201) return 409;
    const ticket = await res.json();
    return ticket.title === title && Number.isSafeInteger(ticket.number) && ticket.number > 0 ? 201 : 409;
  } catch { return dispatched ? 409 : 503; }
}
