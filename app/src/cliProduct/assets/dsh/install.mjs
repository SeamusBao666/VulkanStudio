// Optional local installation only. Never invoke npm, project code, package hooks or an external extractor.
import fs from 'node:fs'
import { createHash } from 'node:crypto'
import { isAbsolute, join, dirname, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { gunzipSync } from 'node:zlib'

const LOCK = '6ecfa6506aaf5a9b21906546f2eb552de201252b870dbeb7cbb25ce27bde1b2b'
const PI_LOCK = 'c186736428f4bb0695edb706ef92382ae11b0c798e9a03a8eae2dd051edc4f14'
const MIB = 1024 * 1024
const scope = '{"private":true,"type":"module"}'
const digest = data => createHash('sha256').update(data).digest()
const fail = code => { throw new Error('DSH_SDK_' + code) }
const check = ok => { if (!ok) fail('INVALID') }
const unix = process.platform !== 'win32'

function directory(dir) {
  const s = fs.lstatSync(dir)
  check(s.isDirectory() && (!unix || (s.uid === process.getuid() && !(s.mode & 0o077))))
}

function read(file, max) {
  const info = fs.lstatSync(file)
  check(info.isFile() && info.nlink === 1 && info.size <= max)
  check(!unix || (info.uid === process.getuid() && !(info.mode & 0o022)))
  const fd = fs.openSync(file, fs.constants.O_RDONLY | (fs.constants.O_NOFOLLOW ?? 0))
  try {
    const stat = fs.fstatSync(fd)
    check(stat.isFile() && stat.nlink === 1 && stat.size === info.size &&
      stat.dev === info.dev && stat.ino === info.ino)
    return fs.readFileSync(fd)
  } finally {
    fs.closeSync(fd)
  }
}

// Optional private staging copy. Never execute it before both trees verify.
function verify(dir, lock, copy) {
  directory(dir)
  check(fs.readdirSync(dir).sort().join('\n') === 'node_modules\npackage.json')
  check(read(join(dir, 'package.json'), 128).toString() === scope)
  const files = new Map()
  let bytes = 0
  function visit(path, level) {
    check(level <= (lock.pi ? 10 : 8))
    const base = join(dir, path)
    directory(base)
    if (copy) fs.mkdirSync(join(copy, path), { mode: 0o700 })
    const names = fs.readdirSync(base)
    check(names.length && names.length <= lock.files)
    for (const name of names) {
      check(/^[a-zA-Z0-9_.$@+-]+$/.test(name))
      const full = join(base, name)
      const relative = path + '/' + name
      if (fs.lstatSync(full).isDirectory()) {
        visit(relative, level + 1)
      } else {
        const data = read(full, lock.pi ? 2*MIB : MIB)
        bytes += data.length
        check(bytes <= lock.bytes && files.size < lock.files)
        files.set(relative, digest(data))
        if (copy) fs.writeFileSync(join(copy, relative), data, { flag: 'wx', mode: 0o600 })
      }
    }
  }
  visit('node_modules', 1)
  check(files.size === lock.files && bytes === lock.bytes)
  const hash = createHash('sha256')
  for (const path of [...files.keys()].sort()) hash.update(path + '\0').update(files.get(path))
  check(hash.digest('hex') === lock.tree)
  return dir
}

// Only parse SHA512-authenticated tarballs from the pinned lock. No links,
// custom paths from PAX metadata, special files, hooks or metadata restoration.
function unpack(gz, base, pkg, pi) {
  const tar = gunzipSync(gz, { maxOutputLength: (pi ? 28 : 8) * MIB })
  const root = pkg === '@types/node' ? 'node' : pkg === '@types/retry' ? 'retry' : 'package'
  let at = 0, pax, repeated
  while (at + 512 <= tar.length && tar[at]) {
    const h = tar.subarray(at, at + 512)
    at += 512
    check(h.toString('latin1', 257, 265) === 'ustar\0' + '00')
    const prefix = h.toString('latin1',345,500).split('\0')[0]
    check(pi || !h.subarray(345, 500).some(Boolean))
    const name = (prefix ? prefix+'/' : '') + h.toString('latin1',0,100).split('\0')[0].replace(/\/$/, '')
    const size = parseInt(h.toString('ascii',124,136),8)
    const type = String.fromCharCode(h[156])
    check(size >= 0 && size <= (pi ? 2*MIB : MIB) && at+size <= tar.length)
    const data = tar.subarray(at,at+size)
    at += Math.ceil(size / 512) * 512
    // Seven records in this exact archived version repeat the subsequent
    // regular-file path and size. Inspect those two fields but never apply them.
    if (type === 'x') {
      check(pi && pkg === 'buffer-equal-constant-time' && !pax && size <= 1024)
      const text = data.toString('latin1')
      const path = text.match(/^\d+ path=([^\n]+)$/m)?.[1]
      const length = text.match(/^\d+ size=(\d+)$/m)?.[1]
      check(path && length && name === 'PaxHeader/'+path)
      pax = {path, size:Number(length)}
      continue
    }
    if (pax) {
      check(type === '0' && pax.path === name && pax.size === size)
      pax = undefined
    }
    // Two reviewed archives put package/./dist/index.js immediately before
    // the canonical path. Only keep the canonical record if its bytes match.
    if (repeated) {
      check(type === '0' && name === 'package/dist/index.js' && repeated.equals(data))
      repeated = undefined
    } else if (pi && type === '0' && name === 'package/./dist/index.js' &&
        /^gaxios\/node_modules\/(agent-base|https-proxy-agent)$/.test(pkg)) {
      repeated = data
      continue
    }
    const [folder,...parts] = name.split('/')
    check(folder === root && parts.every(s => /^[a-zA-Z0-9_.$@+-]+$/.test(s) && s !== '.' && s !== '..'))
    if (type === '5' && size === 0) continue
    check(type === '0' && parts.length > 0)
    const file = join(base, ...parts)
    fs.mkdirSync(dirname(file), { recursive: true, mode: 0o700 })
    fs.writeFileSync(file, data, { flag: 'wx', mode: 0o600 })
  }
  check(!repeated && !pax && at + 1024 <= tar.length && !tar.subarray(at).some(Boolean))
}

async function archive(item, abort) {
  const [path, version, , size, sha512] = item
  const name = path.split('node_modules/').at(-1)
  const url = 'https://registry.npmjs.org/' + name + '/-/' + name.split('/').at(-1) + '-' + version + '.tgz'
  const bytes = Buffer.alloc(size)
  let used = 0
  try {
    const signal = AbortSignal.any([abort, AbortSignal.timeout(60000)])
    const res = await fetch(url, { signal, redirect: 'error', credentials: 'omit', headers: { 'accept-encoding': 'identity' } })
    if (res.status !== 200 || res.url !== url || res.redirected || !res.body) fail('DOWNLOAD')
    for await (const chunk of res.body) {
      if (chunk.length > size - used) fail('DOWNLOAD')
      bytes.set(chunk, used)
      used += chunk.length
    }
  } catch {
    fail('DOWNLOAD')
  }
  check(used === size && createHash('sha512').update(bytes).digest('base64') === sha512)
  return bytes
}

async function stage(dir, lock, packages, signal) {
  const stop = new AbortController()
  const abort = AbortSignal.any([stop.signal, AbortSignal.timeout(300000), ...(signal ? [signal] : [])])
  const items = packages.values()
  const work = Array.from({ length: 4 }, async () => {
    for (const item of items) {
      abort.throwIfAborted()
      const gz = await archive(item, abort)
      abort.throwIfAborted()
      unpack(gz, join(dir, 'node_modules', item[0]), item[0], lock.pi)
    }
  })
  try {
    await Promise.all(work)
    fs.writeFileSync(join(dir, 'package.json'), scope, { flag: 'wx', mode: 0o600, flush: true })
    verify(dir, lock)
  } finally {
    stop.abort()
    await Promise.allSettled(work)
  }
}

function readLock(name, sha) {
  const data = read(fileURLToPath(new URL(name, import.meta.url)), 32768)
  check(digest(data).toString('hex') === sha)
  return JSON.parse(data)
}
function location(root, lock) {
  return join(root, 'sdk-' + lock.version + '-' + lock.tree.slice(0, 12))
}
async function ensure(root, install, signal, pi) {
  const [major, minor] = process.versions.node.split('.').map(Number)
  if (major < 24 || (major === 24 && minor < 24) || process.env.NODE_TLS_REJECT_UNAUTHORIZED === '0') fail('RUNTIME')
  check(isAbsolute(root))
  root = resolve(root)
  directory(root)
  root = fs.realpathSync.native(root)
  const base = readLock('./lock.json', LOCK)
  const lock = pi ? { ...readLock('./pi-lock.json', PI_LOCK), pi: true } : base
  const target = location(root, lock)
  if (fs.lstatSync(target, { throwIfNoEntry: false })) {
    try { return verify(target, lock) } catch { fail('INVALID') }
  }
  if (install !== true) fail('MISSING')
  const tmp = fs.mkdtempSync(join(root, '.sdk-stage-'))
  const own = fs.lstatSync(tmp)
  try {
    let packages = lock.packages
    if (pi) {
      const previous = location(root, base)
      if (fs.lstatSync(previous, { throwIfNoEntry: false })) {
        verify(previous, base, tmp)
      } else {
        packages = [...base.packages, ...packages]
      }
    }
    await stage(tmp, lock, packages, signal)
    signal?.throwIfAborted()
    // Publish a complete tree, or re-verify the winning install on a concurrent rename.
    if (!fs.lstatSync(target, { throwIfNoEntry: false })) {
      try { fs.renameSync(tmp, target); return target }
      catch (e) { if (!['EEXIST', 'ENOTEMPTY', 'EPERM'].includes(e.code)) throw e }
    }
    return verify(target, lock)
  } finally {
    const current = fs.lstatSync(tmp, { throwIfNoEntry: false })
    if (current?.isDirectory() && current.dev === own.dev && current.ino === own.ino)
      fs.rmSync(tmp, { recursive: true, force: true })
  }
}

export async function ensureSdk(root, install = false, signal, pi = false) {
  try {
    signal?.throwIfAborted()
    return await ensure(root, install, signal, pi)
  } catch (error) {
    if (signal?.aborted) fail('CANCELLED')
    if (/^DSH_SDK_[A-Z]+$/.test(error?.message)) throw error
    fail('IO')
  }
}

if (import.meta.main) {
  try {
    const [, , action, root] = process.argv
    check(process.argv.length === 4 && ['install', 'verify', 'install-pi', 'verify-pi'].includes(action))
    const stop = new AbortController()
    for (const signal of ['SIGINT', 'SIGTERM', 'SIGHUP']) process.once(signal, () => stop.abort())
    console.log(await ensureSdk(root, action.startsWith('install'), stop.signal, action.endsWith('-pi')))
  } catch (error) {
    console.error(error.message)
    process.exitCode = 1
  }
}
