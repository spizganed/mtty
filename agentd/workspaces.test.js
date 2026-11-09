import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { addWorkspace, branchInfo, findRepos, loadWorkspaces, removeWorkspace, useBranch } from './workspaces.js';

const sh = (cwd, ...a) => execFileSync('git', ['-C', cwd, '-c', 'user.name=t', '-c', 'user.email=t@t', ...a], { encoding: 'utf8' });
const repo = () => {
  const d = mkdtempSync(join(tmpdir(), 'ws-'));
  sh(d, 'init', '-q', '-b', 'main');
  writeFileSync(join(d, 'a'), '1');
  sh(d, 'add', '.'); sh(d, 'commit', '-qm', 'one');
  sh(d, 'branch', 'dev');
  return d;
};

test('the saved list adds, dedupes, removes and drops a folder that is gone', () => {
  const d = repo();
  const file = join(mkdtempSync(join(tmpdir(), 'wl-')), 'workspaces.json');
  addWorkspace(file, d); addWorkspace(file, d);
  assert.deepEqual(loadWorkspaces(file), [d]);
  assert.throws(() => addWorkspace(file, join(d, 'nope')));
  assert.deepEqual(removeWorkspace(file, d), []);
  assert.deepEqual(loadWorkspaces(join(d, 'missing.json')), []);
});

test('branchInfo shows the branch, the list and a dirty tree', async () => {
  const d = repo();
  let i = await branchInfo(d);
  assert.equal(i.current, 'main'); assert.deepEqual(i.list.sort(), ['dev', 'main']); assert.equal(i.dirty, false);
  writeFileSync(join(d, 'a'), '2');
  assert.equal((await branchInfo(d)).dirty, true);
});

test('useBranch checks out, and makes a worktree on a new branch', async () => {
  const d = repo();
  assert.equal(await useBranch(d, 'dev', 'checkout', ''), d);
  assert.equal((await branchInfo(d)).current, 'dev');
  const root = mkdtempSync(join(tmpdir(), 'wt-'));
  const wt = await useBranch(d, 'dev', 'worktree', root);
  assert.ok(existsSync(join(wt, 'a')));
  assert.match((await branchInfo(wt)).current, /^dev-wt/);
  const wt2 = await useBranch(d, 'dev', 'worktree', root);
  assert.notEqual(wt, wt2);
  await assert.rejects(useBranch(d, 'nope', 'checkout', ''));
});

test('findRepos lists repos that are not known', async () => {
  const d = repo();
  const home = join(d, '..');
  const found = await findRepos(home, []);
  assert.ok(found.includes(d));
  assert.ok(!(await findRepos(home, [d])).includes(d));
});

test('branchInfo works in a repo with no commit', async () => {
  const { mkdtempSync } = await import('node:fs'); const { execFileSync } = await import('node:child_process');
  const { tmpdir } = await import('node:os'); const { join } = await import('node:path');
  const dir = mkdtempSync(join(tmpdir(), 'wsempty-')); execFileSync('git', ['init', '-q', '-b', 'main', dir]);
  const { branchInfo } = await import('./workspaces.js');
  assert.deepEqual(await branchInfo(dir), { current: 'main', list: [], dirty: false });
});
