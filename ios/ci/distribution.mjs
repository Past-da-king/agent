// One-time operation on the owner's trusted machine, never a CI step.
// No private key, certificate or token is printed. The output directory must be new.
import { generateKeyPairSync, randomBytes, sign, X509Certificate } from 'node:crypto'
import { execFileSync } from 'node:child_process'
import { readFileSync, writeFileSync, mkdirSync, existsSync } from 'node:fs'
import { isAbsolute, resolve } from 'node:path'
import { homedir } from 'node:os'
import assert from 'node:assert/strict'

const offline = process.argv[2] === '--self-test'
const env = process.env
const encode = value => Buffer.from(JSON.stringify(value)).toString('base64url')
const jwt = (key, kid, iss) => {
  const iat = Math.floor(Date.now() / 1000)
  const data = encode({ alg: 'ES256', kid, typ: 'JWT' }) + '.' +
    encode({ iss, iat, exp: iat + 600, aud: 'appstoreconnect-v1' })
  return data + '.' + sign('sha256', Buffer.from(data), { key, dsaEncoding: 'ieee-p1363' }).toString('base64url')
}
const run = args => execFileSync('openssl', args, { stdio: ['ignore', 'pipe', 'pipe'] })
if (offline) {
  const { privateKey } = generateKeyPairSync('ec', { namedCurve: 'P-256' })
  const parts = jwt(privateKey, 'example', 'sample').split('.')
  assert.equal(Buffer.from(parts[2], 'base64url').length, 64)
  assert.equal(JSON.parse(Buffer.from(parts[1], 'base64url')).aud, 'appstoreconnect-v1')
  console.log('Offline signing format passed')
} else {
  assert.equal(process.argv[2], '--issue-once', 'Pass --self-test or --issue-once')
  assert.ok(!env.CI, 'Run on a trusted local machine')
  assert.ok(env.ASC_KEY_ID && env.ASC_ISSUER_ID && env.ASC_KEY_PATH && env.APPLE_TEAM_ID)
  assert.ok(isAbsolute(env.ASC_KEY_PATH))
  process.umask(0o077)
  const dir = resolve(homedir(), '.agent-apple-distribution')
  assert.ok(!existsSync(dir), 'Signing directory exists. Reuse it or review the previous attempt.')
  const token = jwt(readFileSync(env.ASC_KEY_PATH), env.ASC_KEY_ID, env.ASC_ISSUER_ID)
  mkdirSync(dir, { mode: 0o700 })
  process.chdir(dir)
  const pass = randomBytes(32).toString('hex')
  writeFileSync('password', pass, { mode: 0o600 })
  const csrContent = run(['req', '-new', '-newkey', 'rsa:2048', '-keyout', 'distribution.key',
    '-passout', 'file:password', '-subj', '/CN=Agent Distribution']).toString()
  const res = await fetch('https://api.appstoreconnect.apple.com/v1/certificates', {
    method: 'POST', redirect: 'error', headers: { authorization: 'Bearer ' + token, 'content-type': 'application/json' },
    body: JSON.stringify({ data: { type: 'certificates', attributes: { certificateType: 'DISTRIBUTION', csrContent } } })
  })
  if (!res.ok) throw Error('Certificate creation returned ' + res.status + '. Inspect the account before retrying.')
  const { data } = await res.json()
  writeFileSync('cert-id', data.id)
  const cert = new X509Certificate(Buffer.from(data.attributes.certificateContent, 'base64'))
  writeFileSync('distribution.pem', cert.toString())
  assert.ok(cert.subject.split('\n').includes('OU=' + env.APPLE_TEAM_ID), 'Team mismatch')
  run(['pkcs12', '-export', '-inkey', 'distribution.key', '-in', 'distribution.pem',
       '-passin', 'file:password', '-passout', 'file:password', '-out', 'distribution.p12'])
  console.log('Distribution material prepared in the private signing directory.')
}
