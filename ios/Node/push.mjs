import { connect } from 'node:http2'
import { randomUUID, sign } from 'node:crypto'

export function payload(kind, id = randomUUID()) {
  if (kind === 'silent') {
    return { aps: { 'content-available': 1 }, event: id, kind: 'silent' }
  }
  const titles = {
    approval: { title: 'Approval needed', body: 'Open Agent to review a pending approval.' },
    question: { title: 'Agent has a question', body: 'Open Agent to answer.' },
    reply: { title: 'Agent', body: 'You have a new reply.' },
    wake: { title: 'Agent', body: 'Open Agent for an update.' }
  }
  const alert = titles[kind] ?? titles.wake
  const aps = { alert, sound: 'default', 'mutable-content': 1 }
  if (kind === 'wake' || kind === 'approval') aps['interruption-level'] = 'time-sensitive'
  return { aps, event: id, kind: kind ?? 'wake' }
}

// host.addRpc supplies the authenticated peer ID. The store is private to this node.
// resolveTarget must check the current screen role, account, event audience and revocation.
export function installPush({ host, store, resolveTarget, send, configured = () => Boolean(send) }) {
  host.addRpc('push.register', async (peer, [token]) => {
    if (!await resolveTarget(peer, null) || typeof token !== 'string' || !/^(?:[a-f0-9]{2}){16,256}$/.test(token))
      throw Error('Invalid registration')
    await store.bindExclusive(peer, token)
    return true
  })
  host.addRpc('push.status', async peer => {
    if (!await resolveTarget(peer, null)) throw Error('Unauthorized')
    const token = await store.get(peer)
    return { configured: Boolean(configured()), registered: Boolean(token) }
  })
  return async (peer, event) => {
    const token = await store.get(peer)
    if (!token || !event || !await resolveTarget(peer, event)) return false
    const body = payload(event.kind)
    const response = await send(token, body)
    if (response === 410) await store.forgetIfCurrent(peer, token)
    if (response !== 200) throw Error('APNs status ' + response)
    return true
  }
}

export function apnsFromEnv(env = process.env) {
  const key = (env.APNS_KEY ?? '').trim()
  const keyId = (env.APNS_KEY_ID ?? '').trim()
  const teamId = (env.APNS_TEAM_ID ?? '').trim()
  const topic = (env.APNS_TOPIC ?? 'com.past9.agent.ios').trim()
  const sandbox = env.APNS_SANDBOX === '1' || env.APNS_SANDBOX === 'true'
  if (!key || !keyId || !teamId || !topic) return null
  return apns({ key, keyId, teamId, topic, sandbox })
}

export function apns({ key, keyId, teamId, topic, sandbox = false }) {
  const endpoint = sandbox ? 'https://api.sandbox.push.apple.com' : 'https://api.push.apple.com'
  const encode = obj => Buffer.from(JSON.stringify(obj)).toString('base64url')
  let expires = 0, bearer
  return (token, body) => new Promise((resolve, reject) => {
    const now = Math.floor(Date.now() / 1000)
    if (now >= expires) {
      const raw = encode({ alg: 'ES256', kid: keyId }) + '.' + encode({ iss: teamId, iat: now })
      bearer = raw + '.' + sign('sha256', Buffer.from(raw), { key, dsaEncoding: 'ieee-p1363' }).toString('base64url')
      expires = now + 2400
    }
    const isSilent = body?.kind === 'silent' || body?.aps?.['content-available'] === 1
    const session = connect(endpoint)
    const fail = err => { session.destroy(); reject(err) }
    session.on('error', fail)
    session.setTimeout(15000, () => fail(Error('APNs timeout')))
    const stream = session.request({
      ':method': 'POST',
      ':path': '/3/device/' + token,
      authorization: 'bearer ' + bearer,
      'apns-topic': topic,
      'apns-push-type': isSilent ? 'background' : 'alert',
      'apns-priority': isSilent ? '5' : '10',
      'apns-expiration': '0',
      'apns-id': body.event
    })
    stream.on('error', fail)
    stream.on('response', headers => { resolve(headers[':status']); session.close() })
    stream.resume()
    stream.end(JSON.stringify(body))
  })
}

// Pass a node-owned SQLite connection (node:sqlite DatabaseSync or better-sqlite3).
// Registration binds one installation to at most one peer. Revoke on device removal.
export function sqliteBindings(db) {
  db.exec('CREATE TABLE IF NOT EXISTS ios_push (peer TEXT PRIMARY KEY, token TEXT UNIQUE NOT NULL)')
  const bind = db.prepare('INSERT OR REPLACE INTO ios_push(peer,token) VALUES (?,?)')
  const find = db.prepare('SELECT token FROM ios_push WHERE peer=?')
  const retire = db.prepare('DELETE FROM ios_push WHERE peer=? AND token=?')
  const revoke = db.prepare('DELETE FROM ios_push WHERE peer=?')
  return {
    bindExclusive(peer, token) { bind.run(peer, token) },
    get(peer) { return find.get(peer)?.token },
    forgetIfCurrent(peer, token) { retire.run(peer, token) },
    revoke(peer) { revoke.run(peer) }
  }
}
