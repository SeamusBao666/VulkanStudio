// Run on Node 24 behind an HTTPS proxy. No public read or admin routes.
import { createServer } from 'node:http'
import { DatabaseSync } from 'node:sqlite'
import { randomUUID } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { pathToFileURL } from 'node:url'

export const retention = 30 * 24 * 60 * 60 * 1000
const reasons = new Set(['code', 'privacy', 'deception', 'harm', 'other'])

function page(lang, contact) {
  const source = readFileSync(new URL('./privacy-' + lang + '.txt', import.meta.url), 'utf8')
  const text = source.replace('{{CONTACT}}', contact)
    .replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;')
  const [heading, ...blocks] = text.trim().split(/\r?\n\r?\n/)
  const [title, date] = heading.split(/\r?\n/)
  const sections = blocks.map((block, index) => {
    const [label, ...lines] = block.split(/\r?\n/)
    return index === 0 ? '<p>' + block + '</p>' :
      '<h2>' + label + '</h2><p>' + lines.join('\n') + '</p>'
  })
  return `<!doctype html><html lang="${lang}"><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>${title}</title><style>
body{font:17px/1.7 system-ui,sans-serif;max-width:46rem;margin:3rem auto;padding:0 1.25rem;color:#17273d}
nav{display:flex;gap:1em}a{color:#006557}h1,h2{line-height:1.25}h2{margin-top:2rem;font-size:1.25rem}
p{white-space:pre-line;overflow-wrap:anywhere}small{color:#526579}</style>
<nav><a href="/privacy/en">English</a><a href="/privacy/zh">简体中文</a></nav>
<h1>${title}</h1><small>${date}</small>${sections.join('\n')}</html>`
}

export function serve(contact, path, now = Date.now) {
  if (!/^[a-zA-Z0-9._+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}$/.test(contact || '') || !path)
    throw Error('Set PLAY_CONTACT and PLAY_DB outside the web root.')
  const pages = new Map(['en','zh'].map(lang => ['/privacy/' + lang, page(lang, contact)]))
  const db = new DatabaseSync(path)
  db.exec('PRAGMA secure_delete=ON; CREATE TABLE IF NOT EXISTS reports (id TEXT PRIMARY KEY, created INTEGER NOT NULL, reason TEXT NOT NULL, details TEXT NOT NULL); CREATE INDEX IF NOT EXISTS age ON reports(created)')
  const prune = db.prepare('DELETE FROM reports WHERE created <= ?')
  const insert = db.prepare('INSERT INTO reports VALUES (?, ?, ?, ?)')
  const recent = db.prepare('SELECT COUNT(*) AS n FROM reports WHERE created > ?')
  const expire = () => prune.run(now() - retention)
  expire()
  const timer = setInterval(expire, 60000)
  const server = createServer({requestTimeout: 15000, headersTimeout: 10000}, async (req, res) => {
    res.setHeader('X-Content-Type-Options','nosniff')
    res.setHeader('Content-Security-Policy',"default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'")
    res.setHeader('Cache-Control','no-store')
    const end = (status, body) => { res.writeHead(status); res.end(body) }
    if (pages.has(req.url) && (req.method === 'GET' || req.method === 'HEAD')) {
      res.setHeader('Content-Type','text/html; charset=utf-8')
      return end(200, pages.get(req.url))
    }
    if (req.url !== '/reports' || req.method !== 'POST') return end(404)
    if (req.headers['content-type']?.split(';')[0].trim() !== 'application/json') return end(415)
    if (!req.headers['content-length'] || Number(req.headers['content-length']) > 8192) return end(413)
    let report
    try {
      const chunks = []
      for await (const chunk of req) chunks.push(chunk)
      report = JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(Buffer.concat(chunks)))
    } catch { return end(400) }
    if (!report || !reasons.has(report.reason) || typeof report.details !== 'string' ||
        report.details.length > 1000 || !report.details.isWellFormed() ||
        Object.keys(report).length !== 2) return end(400)
    try {
      const t = now()
      if (recent.get(t - 60000).n >= 60 || recent.get(t - 86400000).n >= 2000) return end(429)
      const id = randomUUID().replaceAll('-', '')
      insert.run(id, t, report.reason, report.details)
      res.setHeader('X-Studio-Report', id)
      return end(201)
    } catch { return end(503) }
  })
  server.once('close', () => { clearInterval(timer); db.close() })
  return server
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  process.umask(0o077)
  serve(process.env.PLAY_CONTACT, process.env.PLAY_DB).listen(8787, '127.0.0.1')
}
