// Source checks (they read the Swift, they do not run it) for the parts of the link the Simulator cannot be put
// through: iOS's own background refresh and a real change of network. The rest is run by ci/link-proof.mjs.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';

const read = name => readFileSync(new URL(`../App/${name}`, import.meta.url), 'utf8');
const between = (text, from, to) => {
  const start = text.indexOf(from);
  assert.ok(start >= 0, `missing ${from}`);
  const end = text.indexOf(to, start + from.length);
  assert.ok(end >= 0, `missing ${to}`);
  return text.slice(start, end);
};
const inOrder = (text, ...parts) => {
  let at = -1;
  for (const part of parts) {
    const next = text.indexOf(part, at + 1);
    assert.ok(next > at, `${part} is missing or out of order`);
    at = next;
  }
};

test('a background refresh is over and closed before iOS is told it is done', () => {
  const refresh = read('BackgroundRefresh.swift');
  inOrder(between(refresh, 'func handle(', '\n    }\n'), 'limited(Self.limit)', 'expirationHandler', 'dropNode(', 'await work.value', 'dropNode(', 'setTaskCompleted');
  const limit = Number(refresh.match(/static let limit = ([\d.]+)/)[1]);
  assert.ok(limit <= 25, 'iOS allows about 30 seconds');
  assert.match(between(refresh, 'func fetchAndNotify()', '\n    }\n'), /await node\.shut\(\)/);
  assert.match(between(refresh, 'private func dropNode', '\n    }\n'), /node\.abort\(\)/);
});

test('opening the app ends what a refresh or an old attempt left, before it connects', () => {
  assert.match(read('AgentApp.swift'), /value == \.active[\s\S]{0,200}model\.becameActive\(\)/);
  inOrder(between(read('ChatModel.swift'), 'func becameActive()', '\n    }\n'), 'cancelUnfinished()', 'attempts.leftOver(', 'giveUpAttempt(', 'resume(');
});

test('a changed network makes one new attempt, after the changes have settled', () => {
  inOrder(between(read('ChatModel.swift'), 'private func watchNetwork()', 'pathMonitor.start'),
    'networkChange?.cancel()', 'Task.sleep', 'attempts.onOldNetwork(', 'giveUpAttempt(', 'resume(');
});

test('the heartbeat never ends a link that spoke in the last 20 seconds', () => {
  inOrder(between(read('ChatModel.swift'), 'private func monitor(', '\n    }\n'), 'heardWithin(LinkAttempts.alive)', 'node.close()');
});

test('the connection log never sees the pass or the certificate', () => {
  assert.doesNotMatch(between(read('PhoneFileTools.swift'), 'static func link(', '\n    }\n'), /\.pass|fingerprint/);
});
