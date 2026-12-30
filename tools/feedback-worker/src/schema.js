export const MAX_BYTES = 768 * 1024;
const MAX_PNG = 384 * 1024;
const aliases = new Set(["main.cpp", ...["cpp", "h", "hpp", "c", "cc", "cxx", "glsl",
  "vert", "frag", "comp", "txt", "md", "json"].map(ext => "project." + ext)]);

export class Rejected extends Error {
  constructor(status = 400) { super(); this.status = status; }
}

function requireValue(valid) {
  if (!valid) throw new Rejected();
}

export async function readBody(stream) {
  requireValue(stream);
  const reader = stream.getReader();
  let bytes = new Uint8Array(4096);
  let length = 0;
  for (;;) {
    const {value, done} = await reader.read();
    if (done) break;
    length += value.byteLength;
    if (length > MAX_BYTES) {
      await reader.cancel().catch(() => {});
      throw new Rejected(413);
    }
    if (length > bytes.length) {
      const next = new Uint8Array(Math.min(MAX_BYTES, Math.max(bytes.length * 2, length)));
      next.set(bytes);
      bytes = next;
    }
    bytes.set(value, length - value.byteLength);
  }
  return bytes.subarray(0, length);
}

function fields(value, required, optional = []) {
  requireValue(value && typeof value === "object" && !Array.isArray(value));
  const keys = Object.keys(value);
  requireValue(required.every(k => Object.hasOwn(value, k)) &&
    keys.every(k => required.includes(k) || optional.includes(k)));
  return keys.length;
}

function text(value, max, required = true) {
  requireValue(typeof value === "string" && value.length <= max && (!required || value.trim().length > 0));
  requireValue(!/[\x00-\x08\x0b\x0c\x0e-\x1f\x7f-\x9f\p{Cf}\uD800-\uDFFF]/u.test(value));
}

// JSON.parse keeps only the last duplicate. The only admitted nested objects
// are state and source. Every unquoted colon must correspond to one retained key.
function countKeys(raw) {
  let count = 0, quoted = false;
  for (let i = 0; i < raw.length; i++) {
    if (quoted && raw[i] === "\\") i++;
    else if (raw[i] === '"') quoted = !quoted;
    else if (!quoted && raw[i] === ":") count++;
  }
  return count;
}

export async function validate(bytes) {
  let raw, report;
  try {
    raw = new TextDecoder("utf-8", {fatal: true, ignoreBOM: true}).decode(bytes);
    report = JSON.parse(raw);
  } catch { throw new Rejected(); }
  let keys = fields(report, ["v", "nonce", "kind", "description", "steps"], ["state", "source", "context", "frame"]);
  requireValue(report.v === 1 && ["feedback", "bug", "idea"].includes(report.kind));
  requireValue(typeof report.nonce === "string" && /^[0-9a-f]{32}$/.test(report.nonce));
  text(report.description, 3000);
  text(report.steps, 3000, false);
  if ("state" in report) {
    const s = report.state;
    keys += fields(s, ["version", "api", "abi", "driver", "model", "code", "busy"]);
    requireValue(typeof s.version === "string" && /^\d{1,5}\.\d{1,5}\.\d{1,5}$/.test(s.version));
    requireValue(Number.isInteger(s.api) && s.api > 0 && s.api <= 999);
    requireValue(["arm64-v8a", "x86_64", "unknown"].includes(s.abi));
    requireValue(["ADK", "CODEX", "KOOG", "CHAT", "UNKNOWN"].includes(s.driver));
    requireValue(typeof s.model === "string" && (!s.model || /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(s.model)));
    requireValue(typeof s.code === "string" && (!s.code || /^CX-[A-Z]{2,12}-[0-9]{3}$/.test(s.code)));
    requireValue(typeof s.busy === "boolean");
  }
  if ("source" in report) {
    keys += fields(report.source, ["file", "text"]);
    requireValue(aliases.has(report.source.file));
    text(report.source.text, 24000);
  }
  if ("context" in report) text(report.context, 4000);
  requireValue(countKeys(raw) === keys);
  if ("frame" in report) await png(report.frame);
}

const crcTable = Uint32Array.from({length: 256}, (_, i) => {
  let n = i;
  for (let j = 0; j < 8; j++) n = (n >>> 1) ^ ((n & 1) ? 0xedb88320 : 0);
  return n;
});

// Bound both compressed bytes and inflated scanlines, including Adam7 passes.
async function png(value) {
  requireValue(typeof value === "string" && value.length > 0 && value.length <= MAX_PNG * 4 / 3);
  let binary;
  try { binary = atob(value); } catch { throw new Rejected(); }
  requireValue(binary.length <= MAX_PNG && btoa(binary) === value);
  requireValue(binary.startsWith("\x89PNG\r\n\x1a\n"));
  const data = new Uint8Array(binary.length);
  for (let i = 0; i < data.length; i++) data[i] = binary.charCodeAt(i);
  const view = new DataView(data.buffer), chunks = [];
  const filters = [];
  let sizeLimit = 0, palette, ended = false;
  for (let p = 8; p < data.length;) {
    requireValue(p + 12 <= data.length && !ended);
    const size = view.getUint32(p), name = binary.slice(p + 4, p + 8), end = p + 8 + size;
    requireValue(end + 4 <= data.length && (p !== 8 || name === "IHDR"));
    let crc = -1;
    for (let j = p + 4; j < end; j++) crc = crcTable[(crc ^ data[j]) & 255] ^ (crc >>> 8);
    requireValue(((crc ^ -1) >>> 0) === view.getUint32(end));
    if (name === "IHDR") {
      requireValue(p === 8 && size === 13);
      const width = view.getUint32(16), depth = data[24], type = data[25];
      const height = view.getUint32(20);
      requireValue(width && height && width <= 1024 && height <= 1024);
      const channels = [1, 0, 3, 1, 2, 0, 4][type];
      requireValue(channels && (depth === 8 || (depth === 16 && type !== 3) ||
        ([1, 2, 4].includes(depth) && [0, 3].includes(type))));
      requireValue(data[26] === 0 && data[27] === 0 && data[28] <= 1);
      const passes = data[28] === 0 ? [[0,0,1,1]] :
        [[0,0,8,8], [4,0,8,8], [0,4,4,8], [2,0,4,4], [0,2,2,4], [1,0,2,2], [0,1,1,2]];
      for (const [x, y, dx, dy] of passes) {
        if (width <= x) continue;
        const pixels = Math.ceil((width - x) / dx);
        for (let line = y; line < height; line += dy) {
          filters.push(sizeLimit);
          sizeLimit += 1 + Math.ceil(pixels * depth * channels / 8);
        }
      }
    } else if (name === "PLTE") {
      requireValue(!palette && !chunks.length && size > 0 && size <= 768 && size % 3 === 0);
      palette = true;
    } else if (name === "IDAT") {
      requireValue(data[25] !== 3 || palette);
      chunks.push(data.subarray(p + 8, end));
    } else if (name === "IEND") {
      requireValue(size === 0 && chunks.length > 0);
      ended = true;
    } else {
      requireValue(["sBIT", "sRGB", "gAMA", "cHRM", "pHYs", "tRNS", "iCCP", "bKGD"].includes(name) && !chunks.length);
    }
    p = end + 4;
  }
  requireValue(ended);
  let n = 0, next = 0;
  try {
    const reader = new Blob(chunks).stream().pipeThrough(new DecompressionStream("deflate")).getReader();
    for (;;) {
      const {value: block, done} = await reader.read();
      if (done) break;
      if (n + block.length > sizeLimit) {
        await reader.cancel().catch(() => {});
        throw new Rejected();
      }
      while (filters[next] < n + block.length) requireValue(block[filters[next++] - n] < 5);
      n += block.length;
    }
  } catch { throw new Rejected(); }
  requireValue(n === sizeLimit);
}
