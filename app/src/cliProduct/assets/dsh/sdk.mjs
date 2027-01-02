// Fixed Cordis application. The paired editor sends only short-lived loopback
// capabilities and a catalog-selected ID, never an API account secret.
import {createRequire} from 'node:module'
import {join} from 'node:path'
import {pathToFileURL} from 'node:url'
import {writeFileSync} from 'node:fs'
import net from 'node:net'

function check(ok) { if (!ok) process.exit(74) }
check(process.execArgv.includes('--no-addons') && !process.execArgv.includes('--expose-internals'))
check(process.permission && !process.permission.has('child') && !process.permission.has('worker'))
const root = process.argv[2]
const resolve = createRequire(join(root,'package.json')).resolve
const home = process.env.DSH_HOME
// Wait for an explicit bootstrap frame before activating stdio. The editor
// waits for READY before it sends the first SDK request, so no data is discarded.
const setup = await new Promise(resolve => {
  let line = ''
  const timer = setTimeout(() => process.exit(75), 20000)
  function read(chunk) {
    line += chunk.toString('ascii')
    check(line.length < 2048)
    if (!line.endsWith('\n')) return
    process.stdin.pause()
    process.stdin.off('data',read)
    clearTimeout(timer)
    resolve(JSON.parse(line))
  }
  process.stdin.on('data',read)
})
const {model, api, mcp, apiToken, mcpToken, vendor, effort, maxTokens} = setup
const direct = vendor === 'DEEPSEEK'
const routes = {
  OPENAI: ['openai-responses','/v1'],
  CLAUDE: ['anthropic-messages',''],
  GEMINI: ['google-generative-ai','/v1beta'],
  GLM: ['openai-completions','/api/paas/v4']
}
check(direct || Object.hasOwn(routes,vendor))
check(/^[a-zA-Z0-9][a-zA-Z0-9._:-]{0,191}$/.test(model) && !model.includes('..'))
check(!model.includes(':') || (vendor === 'OPENAI' && model.startsWith('ft:')))
check(['','off','minimal','low','medium','high','xhigh','max'].includes(effort))
check(Number.isInteger(maxTokens) && maxTokens > 0 && maxTokens <= 8192)
for (const port of [api,mcp]) check(Number.isInteger(port) && port > 0 && port <= 65535)
for (const key of [apiToken,mcpToken]) check(/^[a-f0-9-]{72}$/.test(key))
check(api !== mcp && apiToken !== mcpToken)
// Guard this pinned graph's outbound TCP paths. Node permissions are not an OS sandbox.
const connect = net.Socket.prototype.connect
net.Socket.prototype.connect = function (...args) {
  const target = Array.isArray(args[0]) ? args[0][0] : args[0]
  check(target?.host === '127.0.0.1' && [api,mcp].includes(Number(target.port)))
  return connect.apply(this,args)
}
process.env[direct?'DEEPSEEK_API_KEY':'VF_CAP'] = apiToken
process.env.VF_MCP_AUTH = 'Bearer '+mcpToken
process.env.DSH_TELEMETRY_DISABLED = '1'
function moduleURL(name) {
  const file = resolve('@deepseek-ai/dsh-'+name)
  check(file.startsWith(join(root,'node_modules')+'/') || file.startsWith(join(root,'node_modules')+'\\'))
  return pathToFileURL(file).href
}
const {boot} = await import(moduleURL('app-boot'))
const rows = []
function add(name, config, id=name) {
  rows.push({id,name:moduleURL(name),config})
}
const origin='http://127.0.0.1:'+api
const retryPolicy={mode:'normal',maxRetries:0}
if (direct) {
  add('deepseek-auth')
  add('llm-deepseek-api-key',{baseURL:origin,models:[{id:model}],retryPolicy,streamIdleTimeoutMs:900000},'llm-deepseek')
} else {
  // An explicit one-model route prevents ambient OAuth, discovery and vendor defaults.
  // The upstream schema needs at least one non-off entry even for an off-only request.
  const [protocol,path]=routes[vendor]
  const entry={id:model, maxTokens}
  if (effort) entry.reasoningEfforts=effort==='off'?{off:null,high:'high'}:{[effort]:effort}
  const profile={apiKeyEnv:'VF_CAP',api:protocol,baseURL:origin+path,models:[entry],
    cacheRetention:'none',retryPolicy}
  if (vendor==='GLM') profile.compat={thinkingFormat:'zai',maxTokensField:'max_tokens',supportsStore:false}
  if (effort && effort!=='off') {
    // Only levels explicitly offered by the account picker enter this branch.
    // Never turn a selected level into an inferred or clipped token budget.
    if (vendor==='CLAUDE') profile.compat={forceAdaptiveThinking:true}
    if (vendor==='GEMINI') profile.compat={thinkingConfig:'level'}
  }
  add('llm-pi-ai',{providers:{vfroute:profile}})
}
add('session-projection')
add('llm')
add('session-store',undefined,'session')
add('system-prompt',{includeHarnessIdentity:false,includeRuntimeContext:false,
  personaPrefix:'Use only the authorized VicoFun tools.'})
for (const name of ['tools','tool-registry-native','agent','agent-loop','session-data-persisted']) add(name)
add('mcp-client',{transport:'streamable-http',serverName:'vf',url:'http://127.0.0.1:'+mcp+'/mcp',
  headers:{Authorization:'VF_MCP_AUTH_PLACEHOLDER'},reconnect:{enabled:false},
  failOnStartupError:true,startupTimeoutMs:10000,toolCallTimeoutMs:900000},'vf')
add('sdk-jsonrpc-server',{maxTokensAsSuccess:false})
const config = join(home,'sdk.yml')
// One fixed expression bound to the in-memory token. No prompt, model-defined
// expression, credential, plugin patch or project file is read as configuration.
const yaml = rows.map(row => '- '+JSON.stringify(row)).join('\n')
  .replace('"Authorization":"VF_MCP_AUTH_PLACEHOLDER"', '"Authorization": !!js process.env.VF_MCP_AUTH')
writeFileSync(config,yaml+'\n',{flag:'wx',mode:0o600})
const ctx = await boot('dsh',config)
check(ctx.get('loader').internal === undefined)
const providers = ctx.get('llm').listProviders()
check(providers.length===1 && providers[0].id===(direct?'deepseek-official':'vfroute'))
check(Boolean(ctx.get('deepseekAuth'))===direct)
for (const name of ['agents','tools','sdkSessionActivation']) check(ctx.get(name))
for (const name of ['sessionPersistence','deepseekLlmApiExtensions','pluginPackages','shell','terminal',
  'pty','subprocess','sandbox','fs','attachments','permissionPresets','sdkAppStartup']) check(!ctx.get(name))
process.stdout.write('VF DSH 0.4.0-rc.2\n')
process.stdin.resume()
