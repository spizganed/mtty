// Run: node --test meowttyd/storage.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createStorage } from './storage.js';

const run = (cmd, args) => new Promise((res, rej) => execFile(cmd, args, (e, out) => (e ? rej(e) : res(out))));
const fast = (cmd, args) => [cmd, args];

function setup() {
  const home = mkdtempSync(join(tmpdir(), 'storage-test-'));
  const conf = join(home, '.config', 'meowtty');
  mkdirSync(conf, { recursive: true });
  mkdirSync(join(home, 'projects', 'app', 'node_modules'), { recursive: true });
  writeFileSync(join(home, 'projects', 'app', 'node_modules', 'x.bin'), 'x'.repeat(5000));
  writeFileSync(join(home, 'a.txt'), 'hello');
  return { home, conf, storage: createStorage({ home, conf, fast, run }) };
}

test('storageScan lists files and folders with sizes and ends with done', async () => {
  const { home, storage } = setup();
  const sent = [];
  await storage.storageScan(home, m => sent.push(m), () => true, true);
  const last = sent.at(-1);
  assert.equal(last.done, true);
  assert.ok(last.entries.some(e => e.name === 'a.txt' && e.bytes === 5 && !e.dir));
  assert.ok(last.entries.some(e => e.name === 'projects' && e.dir && e.bytes >= 5000));
  rmSync(home, { recursive: true, force: true });
});

test('storageScan stops when the app leaves the folder', async () => {
  const { home, storage } = setup();
  const sent = [];
  await storage.storageScan(home, m => sent.push(m), () => false, true);
  assert.equal(sent.some(m => m.done === true), false);
  rmSync(home, { recursive: true, force: true });
});

test('storageCaches finds a node_modules of a project', async () => {
  const { home, storage } = setup();
  const sent = [];
  await storage.storageCaches(m => sent.push(m), () => true, true);
  const items = sent.at(-1).items;
  assert.ok(items.some(i => i.label === 'node_modules' && i.project === 'app'));
  rmSync(home, { recursive: true, force: true });
});

test('storageDelete removes a cache and refuses a protected folder', async () => {
  const { home, conf, storage } = setup();
  const target = join(home, 'projects', 'app', 'node_modules');
  storage.storageDelete(target);
  assert.equal(existsSync(target), false);
  assert.throws(() => storage.storageDelete(home), /does not delete/);
  assert.throws(() => storage.storageDelete(conf), /does not delete/);
  assert.throws(() => storage.storageDelete('/etc'), /does not delete/);
  rmSync(home, { recursive: true, force: true });
});
