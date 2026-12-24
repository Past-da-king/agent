// Source checks (they read the Swift, they do not run it).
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

test('the codes widget reads the lock from the store the switch writes', () => {
  const body = between(read('HomeWriter.swift'), 'func writeCodes()', '// MARK: Places');
  assert.match(body, /Look\.store\.bool\(forKey: AuthenticatorStore\.lockKey\)/);
  assert.doesNotMatch(body, /UserDefaults\.standard/);
});

test('turning the lock on clears the codes the widget holds', () => {
  const body = between(read('AuthenticatorSheets.swift'), 'private func setLock', '\n    }\n');
  assert.match(body, /CodesStore\.clear\(\)/);
});

test('a walk needs a saved place with that exact id', () => {
  const body = between(read('HomeWriter.swift'), 'func startWalk', '\n    }\n');
  assert.doesNotMatch(body, /places\.first(?!\()/);
});

test('a link cannot save a place by itself', () => {
  assert.doesNotMatch(read('ChatModel.swift'), /case "place":/);
});
