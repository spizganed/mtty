import { test } from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { entryOf, readOpen, saveOpen, toRestore } from './opensessions.js';

test('an entry names the conversation, a bad id is left out', () => {
  const s = { name: 'mtty', path: '/root/projects/mtty', window: 'claude', headless: true, mode: 'bypassPermissions' };
  assert.deepEqual(entryOf(s, 'abc-123', { model: 'haiku' }), { name: 'mtty', cwd: '/root/projects/mtty', harness: 'claude', headless: true, resume: 'abc-123', mode: 'bypassPermissions', model: 'haiku' });
  assert.equal(entryOf(s, '../x').resume, undefined);
  assert.equal(entryOf({ ...s, window: 'shell', headless: false, mode: null }, null).resume, undefined);
});

test('the file goes and comes back, a bad file gives no sessions', () => {
  const d = mkdtempSync(join(tmpdir(), 'mtty-open-'));
  const f = join(d, 'open.json');
  saveOpen(f, [{ name: 'a', cwd: '/x', harness: 'shell', headless: false }]);
  assert.deepEqual(readOpen(f), [{ name: 'a', cwd: '/x', harness: 'shell', headless: false }]);
  writeFileSync(f, '{"sessions":[{"name":1}]');
  assert.deepEqual(readOpen(f), []);
  assert.deepEqual(readOpen(join(d, 'none.json')), []);
});

test('sessions open again only when none runs', () => {
  const saved = [{ name: 'a', cwd: '/x', harness: 'shell' }];
  assert.deepEqual(toRestore(saved, []), saved);
  assert.deepEqual(toRestore(saved, [{ name: 'a' }]), []);
});
