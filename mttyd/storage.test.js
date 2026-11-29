// Run: node --test mttyd/storage.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, rmSync, utimesSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createStorage } from './storage.js';

const run = (cmd, args) => new Promise((res, rej) => execFile(cmd, args, (e, out) => (e ? rej(e) : res(out))));
const fast = (cmd, args) => [cmd, args];

function setup() {
  const home = mkdtempSync(join(tmpdir(), 'storage-test-'));
  const conf = join(home, '.config', 'mtty');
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

test('storageProjects lists each project at once, then fills in git and size', async () => {
  const { home, storage } = setup();
  const repo = join(home, 'projects', 'app');
  await run('git', ['-C', repo, 'init', '-q']);
  writeFileSync(join(repo, 'a.txt'), 'x');
  const sent = [];
  await storage.storageProjects(m => sent.push(m), () => true, true);
  assert.equal(sent[0].items[0].loading, true);
  const last = sent.at(-1);
  assert.equal(last.done, true);
  const app = last.items.find(i => i.name === 'app');
  assert.equal(app.loading, false);
  assert.ok(app.bytes >= 5000);
  assert.ok(app.changed >= 1);
  assert.ok(app.branch);
  rmSync(home, { recursive: true, force: true });
});

test('storageSafe and storageClean handle the pip cache and old temp folders', async () => {
  const home = mkdtempSync(join(tmpdir(), 'storage-safe-'));
  const tmp = mkdtempSync(join(tmpdir(), 'storage-tmp-'));
  mkdirSync(join(home, '.cache', 'pip'), { recursive: true });
  writeFileSync(join(home, '.cache', 'pip', 'w.whl'), 'x'.repeat(3000));
  for (const id of ['old', 'new']) {
    mkdirSync(join(tmp, 'claude-0', 'proj', id), { recursive: true });
    writeFileSync(join(tmp, 'claude-0', 'proj', id, 'f.txt'), 'hi');
  }
  const day = (Date.now() - 3 * 86_400_000) / 1000;
  utimesSync(join(tmp, 'claude-0', 'proj', 'old', 'f.txt'), day, day);
  utimesSync(join(tmp, 'claude-0', 'proj', 'old'), day, day);
  const storage = createStorage({ home, conf: join(home, 'c'), fast, run, tmp });
  const sent = [];
  await storage.storageSafe(m => sent.push(m), () => true);
  const items = sent.at(-1).items;
  assert.ok(items.find(i => i.id === 'pip').bytes >= 3000);
  assert.equal(items.find(i => i.id === 'claude-tmp').count, 1);
  await storage.storageClean('claude-tmp');
  assert.equal(existsSync(join(tmp, 'claude-0', 'proj', 'old')), false);
  assert.equal(existsSync(join(tmp, 'claude-0', 'proj', 'new')), true);
  await storage.storageClean('pip');
  assert.equal(existsSync(join(home, '.cache', 'pip')), false);
  await assert.rejects(() => storage.storageClean('../etc'), /No such clean/);
  rmSync(home, { recursive: true, force: true });
  rmSync(tmp, { recursive: true, force: true });
});
