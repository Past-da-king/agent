import assert from 'node:assert/strict'
import test from 'node:test'
import { installPush } from './push.mjs'

test('only the intended paired screen receives opaque events and expired tokens retire', async () => {
  let register, binding, sent, status = 200
  const notify = installPush({
    host: { addRpc(name, handler) { assert.equal(name, 'push.register'); register = handler } },
    resolveTarget: (id, event) => id === 'screen' && (!event || event.audience === id),
    store: { bindExclusive: (_, value) => binding = value, get: () => binding,
      forgetIfCurrent: (_, value) => { if (binding === value) binding = undefined } },
    send: (_, body) => { sent = body; return status }
  })
  const token = 'aa'.repeat(32)
  await assert.rejects(register('other', [token]))
  await assert.rejects(register('screen', ['']))
  await register('screen', [token])
  const wake = { kind: 'wake', audience: 'screen', text: 'private' }
  assert.equal(await notify('other', wake), false)
  assert.equal(await notify('screen', wake), true)
  assert.equal(sent.aps['interruption-level'], 'time-sensitive')
  assert.doesNotMatch(JSON.stringify(sent), /private|screen/)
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
