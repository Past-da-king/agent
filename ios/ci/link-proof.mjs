// The real app on a booted Simulator against a server that can accept a connection and then never answer.
// Usage: node ci/link-proof.mjs SIMULATOR_ID   (after `ci/simulator.sh build`)
import { execFileSync } from 'node:child_process';
import { createHash, X509Certificate } from 'node:crypto';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import http from 'node:http';
import https from 'node:https';
import net from 'node:net';
import { tmpdir } from 'node:os';
import path from 'node:path';

const APP = 'com.past9.agent.ios';
const BUNDLE = 'DerivedData/Build/Products/Debug-iphonesimulator/Agent.app';
const TEXT = 'Written while the server was silent';
const started = Date.now();
const sleep = ms => new Promise(done => setTimeout(done, ms));
const say = text => console.log(`[${((Date.now() - started) / 1000).toFixed(1)}s] ${text}`);
async function until(check, ms) {
  const end = Date.now() + ms;
  while (Date.now() < end) { const got = check(); if (got) return got; await sleep(50); }
  return check();
}

// ---- a node, as far as the app needs one ----
function frame(op, body) {
  const head = body.length < 126 ? Buffer.from([0x80 | op, body.length])
    : body.length < 65536 ? Buffer.from([0x80 | op, 126, body.length >> 8, body.length & 255])
      : (() => { const h = Buffer.alloc(10); h[0] = 0x80 | op; h[1] = 127; h.writeBigUInt64BE(BigInt(body.length), 2); return h; })();
  return Buffer.concat([head, body]);
}

function reader(onMessage, onControl) {
  let held = Buffer.alloc(0);
  let parts = [];
  return chunk => {
    held = Buffer.concat([held, chunk]);
    for (;;) {
      if (held.length < 2) return;
      let size = held[1] & 127, at = 2;
      if (size === 126) { if (held.length < 4) return; size = held.readUInt16BE(2); at = 4; }
      else if (size === 127) { if (held.length < 10) return; size = Number(held.readBigUInt64BE(2)); at = 10; }
      const masked = held[1] & 128;
      const total = at + (masked ? 4 : 0) + size;
      if (held.length < total) return;
      const body = Buffer.from(held.subarray(total - size, total));
      if (masked) for (let i = 0; i < size; i++) body[i] ^= held[at + (i & 3)];
      const op = held[0] & 15, last = held[0] & 128;
      held = held.subarray(total);
      if (op >= 8) { onControl(op, body); continue; }
      parts.push(body);
      if (last) { const whole = Buffer.concat(parts); parts = []; onMessage(whole.toString()); }
    }
  };
}

export async function startNode() {
  const dir = mkdtempSync(path.join(tmpdir(), 'link-proof-'));
  const key = path.join(dir, 'key.pem'), cert = path.join(dir, 'cert.pem');
  execFileSync('openssl', ['req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-days', '2', '-keyout', key, '-out', cert,
    '-subj', '/CN=127.0.0.1', '-addext', 'subjectAltName=IP:127.0.0.1'], { stdio: 'ignore' });
  const node = { links: [], sends: [], rows: [], results: new Map(), silent: false, held: [], opened: 0 };
  const server = https.createServer({ key: readFileSync(key), cert: readFileSync(cert) }, (request, response) => {
    response.writeHead(request.url === '/v1/health' ? 200 : 404, { 'content-type': 'application/json' });
    response.end('{"ok":true}');
  });
  node.fingerprint = createHash('sha256').update(new X509Certificate(readFileSync(cert)).raw).digest('base64url');
  rmSync(dir, { recursive: true, force: true });

  server.on('upgrade', (request, socket) => {
    const accept = createHash('sha1').update(request.headers['sec-websocket-key'] + '258EAFA5-E914-47DA-95CA-C5AB0DC85B11').digest('base64');
    socket.write(`HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: ${accept}\r\n\r\n`);
    const link = { at: Date.now(), signedInAt: 0, closedAt: 0, send: value => socket.write(frame(1, Buffer.from(JSON.stringify(value)))) };
    node.links.push(link);
    const gone = () => { link.closedAt ||= Date.now(); };
    socket.on('close', gone).on('error', gone);
    socket.on('data', reader(text => {
      const message = JSON.parse(text);
      if (message.type !== 'call') return;
      const [first] = message.args ?? [];
      let value = null, ok = true;
      switch (message.method) {
        case 'chat.state': value = { running: false }; link.signedInAt ||= Date.now(); break;
        case 'data.list': value = first === 'chat_item' ? node.rows : []; break;
        case 'helpers.cards': value = { seq: 1, cards: [] }; break;
        case 'device.result': node.results.set(first, message.args[2]); break;
        case 'chat.sendOnce':
          if (!node.sends.includes(first.sendId)) {
            node.rows.push({ id: 'row-' + first.sendId, kind: 'user', text: first.text, createdAt: Date.now(), meta: JSON.stringify({ sendId: first.sendId }) });
          }
          node.sends.push(first.sendId);
          value = { accepted: true };
          break;
        default: ok = false;
      }
      link.send(ok ? { type: 'result', id: message.id, ok, value } : { type: 'result', id: message.id, ok, error: 'not available' });
    }, (op, body) => { if (op === 9) socket.write(frame(10, body)); if (op === 8) { gone(); socket.end(frame(8, body)); } }));
  });
  await new Promise(done => server.listen(0, '127.0.0.1', done));

  // The door in front of it: it always accepts. While `silent`, it says nothing and passes nothing on.
  const door = net.createServer(socket => {
    node.opened++;
    socket.on('error', () => {});
    if (node.silent) {
      const held = { at: Date.now(), closedAt: 0, bytes: 0 };
      node.held.push(held);
      socket.on('data', bytes => { held.bytes += bytes.length; }).on('close', () => { held.closedAt = Date.now(); });
      return;
    }
    const inner = net.connect(server.address().port, '127.0.0.1');
    inner.on('error', () => socket.destroy()).on('close', () => socket.destroy());
    socket.on('close', () => inner.destroy());
    node.pipes = [...(node.pipes ?? []), socket];
    socket.pipe(inner).pipe(socket);
  });
  await new Promise(done => door.listen(0, '127.0.0.1', done));
  node.port = door.address().port;

  // The app says here when it left the screen and when it came back.
  node.marks = [];
  const marks = http.createServer((request, response) => { node.marks.push({ name: request.url.slice(1), at: Date.now() }); response.end(); });
  await new Promise(done => marks.listen(0, '127.0.0.1', done));
  node.markPort = marks.address().port;
  node.cut = () => { for (const socket of node.pipes ?? []) socket.destroy(); node.pipes = []; };
  node.waiting = () => node.held.filter(held => !held.closedAt);
  node.live = () => node.links.filter(link => link.signedInAt && !link.closedAt);
  node.close = () => { node.cut(); server.close(); door.close(); marks.close(); };
  return node;
}

async function main(simulator) {
  const node = await startNode();
  const failed = [];
  const check = (ok, text) => { say(`${ok ? 'ok  ' : 'FAIL'} ${text}`); if (!ok) failed.push(text); };
  const simctl = (args, env = {}) => execFileSync('xcrun', ['simctl', ...args], { encoding: 'utf8', env: { ...process.env, ...env } });
  const change = async (app, name) => {
    const asked = Date.now();
    simctl(['launch', simulator, app]);
    const mark = await until(() => node.marks.find(item => item.name === name && item.at >= asked), 40000);
    if (!mark) throw new Error(`the app never became ${name}`);
    return mark.at;
  };
  const background = () => change('com.apple.Preferences', 'background');
  const foreground = () => change(APP, 'active');
  // Counted from the moment the app itself is on screen again, not from the tool that put it there.
  const signedInAfter = async (from, ms) => {
    const link = await until(() => node.links.find(item => item.signedInAt >= from), ms);
    return link ? (link.signedInAt - from) / 1000 : null;
  };
  const words = seconds => seconds === null ? 'never (25 s)' : seconds.toFixed(1) + ' s';
  const LIMIT = 3;

  simctl(['install', simulator, BUNDLE]);
  simctl(['launch', simulator, 'com.apple.Preferences']); // its first start is slow and would be counted below
  await sleep(5000);
  node.silent = true;
  const nodes = JSON.stringify([{ id: 'proof', address: `https://127.0.0.1:${node.port}`, fingerprint: node.fingerprint, pass: 'proof', name: 'Proof node' }]);
  const pid = Number(simctl(['launch', '--terminate-running-process', simulator, APP],
    { SIMCTL_CHILD_LINK_PROOF: nodes, SIMCTL_CHILD_LINK_PROOF_TEXT: TEXT, SIMCTL_CHILD_LINK_PROOF_MARK: `http://127.0.0.1:${node.markPort}/` }).trim().split(' ').pop());
  try {
    say('the app is open, the server accepts and says nothing');
    check(await until(() => node.held.length > 0, 30000), 'the app reached the silent server');
    await sleep(14000);
    const mark = Date.now();
    await until(() => node.waiting().some(held => held.at >= mark), 15000);
    check(node.waiting().length > 0, `an attempt is hanging (${node.held.length} so far)`);

    await background();
    // The worst moment to come back: an attempt has only just begun. An app that begins none off screen has none.
    await until(() => node.waiting().some(held => Date.now() - held.at < 1000), 12000);
    node.silent = false;
    let from = await foreground();
    let took = await signedInAfter(from - 200, 25000);
    check(took !== null && took <= LIMIT, `1. off screen and back, server healthy again: signed in after ${words(took)} (at most ${LIMIT} s)`);
    await until(() => node.sends.length > 0, 8000);
    await sleep(4000);
    check(new Set(node.sends).size === 1 && node.rows.length === 1, `2. the waiting message arrived once (${node.sends.length} sends, ${node.rows.length} in the chat)`);

    const link = node.live()[0];
    const opened = node.opened;
    await sleep(24000);
    await background();
    await sleep(3000);
    await foreground();
    await sleep(6000);
    check(link && !link.closedAt && node.opened === opened, `3. a signed-in link held 24 s and through a short time off screen (${node.opened - opened} new connections)`);

    node.silent = true;
    node.cut();
    const before = node.held.length;
    await until(() => node.held.length > before, 15000);
    await background();
    await sleep(3000);
    const left = node.waiting().length;
    check(left === 0, `4. off screen for 3 s: ${left} half-open connections left`);
    process.kill(pid, 'SIGSTOP');
    await sleep(6000);
    node.silent = false;
    process.kill(pid, 'SIGCONT');
    from = await foreground();
    took = await signedInAfter(from - 200, 25000);
    check(took !== null && took <= LIMIT, `5. frozen 6 s off screen, then opened: signed in after ${words(took)} (at most ${LIMIT} s)`);
    await sleep(3000);
    check(new Set(node.sends).size === 1 && node.rows.length === 1, '6. the message was still sent only once');

    node.live().at(-1)?.send({ type: 'event', name: 'device.command', payload: { kind: 'tool', tool: 'phone_logs', id: 'log', args: { lines: 200 } } });
    const log = await until(() => node.results.get('log'), 8000);
    console.log('--- phone_logs ---\n' + (typeof log === 'string' ? log : JSON.stringify(log, null, 1)));
    // The log has to say what happened, and must not hold the pass.
    const text = JSON.stringify(log ?? '');
    check(/no answer/.test(text) && /signed in/.test(text), '7. phone_logs says how the connections went');
    check(!text.includes(node.fingerprint), '8. phone_logs holds no fingerprint');
  } finally {
    try { process.kill(pid, 'SIGCONT'); } catch {}
    try { simctl(['terminate', simulator, APP]); } catch {}
    try { simctl(['uninstall', simulator, APP]); } catch {}
    node.close();
  }
  if (failed.length) { console.error(`\n${failed.length} failed:\n` + failed.map(text => ' - ' + text).join('\n')); process.exit(1); }
  say('all passed');
  process.exit(0);
}

if (process.argv[2]) await main(process.argv[2]);
