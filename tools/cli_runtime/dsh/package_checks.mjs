// Offline integration checks with real signed npm archives. No remote requests or package execution during extraction.
import assert from 'node:assert/strict'
import fs from 'node:fs'
import net from 'node:net'
import {join, resolve} from 'node:path'
import {spawnSync} from 'node:child_process'
import {fileURLToPath, pathToFileURL} from 'node:url'

const old = resolve(process.argv[2])
const root = fs.mkdtempSync(join(resolve(process.argv[3]), 'deps-'))
const assets = fileURLToPath(new URL('../../../app/src/cliProduct/assets/dsh/', import.meta.url))
const installer = join(assets, 'install.mjs')
const lock = JSON.parse(fs.readFileSync(join(assets, 'lock.json')))
const {ensureSdk} = await import(pathToFileURL(installer))
net.Socket.prototype.connect = () => { throw Error('unexpected socket') }
const cache = new Map()
for (const [path, version, , , hash] of lock.packages) {
  const name = path.split('node_modules/').at(-1)
  const url = 'https://registry.npmjs.org/' + name + '/-/' + name.split('/').at(-1) + '-' + version + '.tgz'
  const h = Buffer.from(hash,'base64').toString('hex')
  cache.set(url,join(old,'npm-cache','_cacache','content-v2','sha512',h.slice(0,2),h.slice(2,4),h.slice(4)))
}
let calls = 0
let mode
const abort = new AbortController()
globalThis.fetch = async (url, opts) => {
  calls++
  assert.equal(opts.redirect,'error')
  assert.equal(opts.credentials,'omit')
  assert(cache.has(url))
  const bytes = fs.readFileSync(cache.get(url))
  if (mode === 'corrupt') bytes[7] ^= 1
  if (mode === 'cancel') abort.abort()
  const response = new Response(bytes, {status:mode === 'redirect' ? 302 : 200})
  Object.defineProperty(response,'url',{value:mode === 'foreign' ? 'https://example.invalid/' : url})
  return response
}
function run(...args) {
  const result = spawnSync(process.execPath,['--no-addons',...args],{
    encoding:'utf8',timeout:60000,env:{SystemRoot:process.env.SystemRoot,HOME:root,USERPROFILE:root},
  })
  assert(!result.error)
  return result
}

try {
  const missing = run(installer,'verify',root)
  assert.equal(missing.status,1)
  assert.equal(missing.stdout,'')
  assert.equal(missing.stderr.trim(),'DSH_SDK_MISSING')
  await assert.rejects(ensureSdk(root),/DSH_SDK_MISSING/)
  assert.equal(calls,0)
  for (const test of ['corrupt','redirect','foreign','cancel']) {
    mode = test
    await assert.rejects(ensureSdk(root,true,abort.signal), {message:{
      corrupt:'DSH_SDK_INVALID',redirect:'DSH_SDK_DOWNLOAD',foreign:'DSH_SDK_DOWNLOAD',cancel:'DSH_SDK_CANCELLED'
    }[mode]})
    assert.deepEqual(fs.readdirSync(root),[])
  }
  console.log('PASS missing / no download, corrupt, redirect, foreign response, cancellation and staging cleanup')
  mode = 'ok'
  calls = 0
  const before = performance.now()
  const dir = await ensureSdk(root,true)
  assert.equal(calls,151)
  console.log('PASS cached install',Math.round(performance.now()-before),'ms')
  const start = performance.now()
  assert.equal(await ensureSdk(root),dir)
  console.log('PASS full offline recheck',Math.round(performance.now()-start),'ms')
  assert.equal(await ensureSdk(root,true),dir)
  assert.equal(calls,151)
  const verify = run(installer,'verify',root)
  assert.equal(verify.status,0,verify.stderr)
  assert.equal(verify.stdout.trim(),dir)
  assert.equal(verify.stderr,'')
  const noNetwork = 'data:text/javascript,'+encodeURIComponent('globalThis.fetch=()=>process.exit(31)')
  const repeat = run('--import',noNetwork,installer,'install',root)
  assert.equal(repeat.status,0,repeat.stderr)
  assert.equal(repeat.stdout.trim(),dir)
  assert.equal(repeat.stderr,'')
  const bad = fs.mkdtempSync(join(root,'bad-lock-'))
  fs.copyFileSync(installer,join(bad,'install.mjs'))
  fs.writeFileSync(join(bad,'lock.json'),'{}')
  const tampered = run('--import',noNetwork,join(bad,'install.mjs'),'install',root)
  assert.equal(tampered.status,1)
  assert.equal(tampered.stderr.trim(),'DSH_SDK_INVALID')
  assert.equal(tampered.stdout,'')
  console.log('PASS CLI install cache hit offline, modified lock rejected')
  const boot = pathToFileURL(join(dir,'node_modules/@deepseek-ai/dsh-app-boot/lib/index.js')).href
  const module = run('--permission','--allow-fs-read='+dir,'--input-type=module','-e',
    'const m=await import('+JSON.stringify(boot)+'); if(typeof m.boot!=="function")process.exit(2)')
  assert.equal(module.status,0,module.stderr)
  console.log('PASS verified SDK reuse, CLI, scoped module import and no native addons')
  const licence = join(dir,'node_modules/@deepseek-ai/dsh-app-boot/LICENSE')
  const original = fs.readFileSync(licence)
  fs.writeFileSync(licence,Buffer.alloc(original.length))
  await assert.rejects(ensureSdk(root,true),/DSH_SDK_INVALID/)
  assert.equal(calls,151)
  fs.writeFileSync(licence,original)
  const extra = join(dir,'node_modules/.cache')
  fs.mkdirSync(extra)
  await assert.rejects(ensureSdk(root),/DSH_SDK_INVALID/)
  fs.rmdirSync(extra)
  fs.linkSync(licence,extra)
  await assert.rejects(ensureSdk(root),/DSH_SDK_INVALID/)
  fs.unlinkSync(extra)
  fs.symlinkSync(dir,extra,process.platform==='win32'?'junction':'dir')
  await assert.rejects(ensureSdk(extra+'/'),/DSH_SDK_INVALID/)
  await assert.rejects(ensureSdk(root),/DSH_SDK_INVALID/)
  fs.unlinkSync(extra)
  assert.equal(await ensureSdk(root),dir)
  console.log('PASS modified license, unexpected directory, hardlink and symlink rejected without replacing files')
} finally {
  fs.rmSync(root,{recursive:true,force:true})
}
