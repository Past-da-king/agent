import assert from 'node:assert/strict'
import test from 'node:test'
import { apnsFromEnv, installPush, payload } from './push.mjs'

test('only the intended paired screen receives opaque events and expired tokens retire', async () => {
  const rpcs = new Map()
  let binding, sent, status = 200
  const notify = installPush({
    host: { addRpc(name, handler) { rpcs.set(name, handler) } },
    resolveTarget: (id, event) => id === 'screen' && (!event || event.audience === id),
    store: { bindExclusive: (_, value) => binding = value, get: () => binding,
      forgetIfCurrent: (_, value) => { if (binding === value) binding = undefined } },
    send: (_, body) => { sent = body; return status }
  })
  const register = rpcs.get('push.register')
  const pushStatus = rpcs.get('push.status')
  assert.ok(register && pushStatus)
  const token = 'aa'.repeat(32)
  await assert.rejects(register('other', [token]))
  await assert.rejects(register('screen', ['']))
  assert.deepEqual(await pushStatus('screen'), { configured: true, registered: false })
  await register('screen', [token])
  assert.deepEqual(await pushStatus('screen'), { configured: true, registered: true })

  const wake = { kind: 'wake', audience: 'screen', text: 'private' }
  assert.equal(await notify('other', wake), false)
  assert.equal(await notify('screen', wake), true)
  assert.equal(sent.aps['interruption-level'], 'time-sensitive')
  assert.doesNotMatch(JSON.stringify(sent), /private|screen/)

  const approval = { kind: 'approval', audience: 'screen', text: 'secret invoice' }
  assert.equal(await notify('screen', approval), true)
  assert.equal(sent.aps.alert.title, 'Approval needed')
  assert.equal(sent.aps['interruption-level'], 'time-sensitive')
  assert.doesNotMatch(JSON.stringify(sent), /secret invoice/)

  const silent = payload('silent')
  assert.equal(silent.aps['content-available'], 1)
  assert.equal(silent.kind, 'silent')
  assert.equal(apnsFromEnv({}), null)

  status = 410
  await assert.rejects(notify('screen', wake))
  assert.equal(binding, undefined)
})

test('SQLite bindings survive rotation and remove revoked phones', async t => {
  const { DatabaseSync } = await import('node:sqlite').catch(() => ({}))
  if (!DatabaseSync) return t.skip('requires Node 22.13 or later')
  const { sqliteBindings } = await import('./push.mjs')
  const db = new DatabaseSync(':memory:')
  try {
    const store = sqliteBindings(db)
    store.bindExclusive('first', 'old')
    store.bindExclusive('second', 'old')
    assert.equal(store.get('first'), undefined)
    store.bindExclusive('second', 'new')
    store.forgetIfCurrent('second', 'old')
    assert.equal(store.get('second'), 'new')
    store.revoke('second')
    assert.equal(store.get('second'), undefined)
  } finally { db.close() }
})
