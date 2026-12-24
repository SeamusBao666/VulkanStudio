import test from 'node:test'
import assert from 'node:assert/strict'
import { DatabaseSync } from 'node:sqlite'
import { mkdtempSync, rmSync } from 'node:fs'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { serve, retention } from './server.mjs'

test('published policy, private receipt, limits and expiry after restart', async t => {
  const dir = mkdtempSync(join(tmpdir(), 'studio-play-'))
  const dbPath = join(dir, 'private.db')
  let time = Date.now()
  const start = () => serve('qa@example.invalid', dbPath, () => time)
  let service = start()
  const db = new DatabaseSync(dbPath)
  t.after(async () => {
    db.close()
    await new Promise(resolve=>service.close(resolve))
    rmSync(dir, {recursive:true})
  })
  await new Promise(resolve => service.listen(0, '127.0.0.1', resolve))
  const base = 'http://127.0.0.1:' + service.address().port
  const post = data => fetch(base+'/reports', {
    method:'POST', headers:{'Content-Type':'application/json'}, body:JSON.stringify(data)
  })
  for (const lang of ['en', 'zh']) {
    const policy = await fetch(base+'/privacy/'+lang)
    const text = await policy.text()
    assert.equal(policy.status,200)
    assert.ok(text.includes('qa@example.invalid') && !text.includes('{{CONTACT}}'))
  }
  const input = {reason:'privacy',details:'用户确认的文字 ✅'}
  const reply = await post(input)
  assert.equal(reply.status,201)
  const id = reply.headers.get('x-studio-report')
  assert.match(id,/^[a-f0-9]{32}$/)
  assert.equal(db.prepare('SELECT details FROM reports WHERE id=?').get(id).details,input.details)
  assert.equal((await fetch(base+'/reports')).status,404)
  assert.equal((await fetch(base+'/reports/'+id)).status,404)
  for (const item of [{...input,account:'private'}, {...input,reason:'unknown'}, {...input,details:'a'.repeat(1001)}, null]) {
    assert.equal((await post(item)).status,400)
  }
  assert.equal((await post({...input,details:'x'.repeat(9000)})).status,413)
  for (let n=1;n<60;n++)assert.equal((await post({reason:'harm',details:''})).status,201)
  assert.equal((await post(input)).status,429)
  await new Promise(resolve=>service.close(resolve))
  time+=retention+1
  service=start()
  await new Promise(resolve => service.listen(0, '127.0.0.1', resolve))
  assert.equal(db.prepare('SELECT count(*) AS n FROM reports').get().n,0)
})
