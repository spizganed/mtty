import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, writeFileSync, readFileSync, existsSync, readdirSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { apply, diff, hunkPatch, inRepo, kindOf, parseDiff, parseStatus, status } from './git.js';

function repo() {
  const d = mkdtempSync(join(tmpdir(), 'mtty-git-'));
  const g = (...a) => execFileSync('git', ['-C', d, '-c', 'user.name=t', '-c', 'user.email=t@t', ...a], { encoding: 'utf8' });
  g('init', '-q', '-b', 'main');
  return { d, g };
}

const lines = n => Array.from({ length: n }, (_, i) => `line ${i + 1}`).join('\n') + '\n';

test('parseStatus reads the branch, ahead and behind, renames and untracked files', () => {
  const out = ['## main...origin/main [ahead 2, behind 1]', 'M  a.txt', ' M b.txt', 'R  new.txt', 'old.txt', '?? c.txt', 'UU d.txt', ''].join('\0');
  const s = parseStatus(out);
  assert.equal(s.branch, 'main');
  assert.equal(s.ahead, 2);
  assert.equal(s.behind, 1);
  assert.deepEqual(s.files.map(f => [f.path, f.kind, f.staged, f.unstaged]), [
    ['a.txt', 'modified', true, false], ['b.txt', 'modified', false, true], ['new.txt', 'renamed', true, false],
    ['c.txt', 'untracked', false, true], ['d.txt', 'conflict', true, true],
  ]);
  assert.equal(s.files[2].old, 'old.txt');
  assert.equal(parseStatus('## No commits yet on main\0').branch, 'main');
});

test('kindOf', () => {
  assert.equal(kindOf('A', ' '), 'added');
  assert.equal(kindOf(' ', 'D'), 'deleted');
  assert.equal(kindOf('A', 'A'), 'conflict');
});

test('parseDiff numbers the lines and counts the changes', () => {
  const d = parseDiff(['diff --git a/x b/x', 'index 1..2 100644', '--- a/x', '+++ b/x', '@@ -1,3 +1,3 @@ fun main', ' a', '-b', '+B', ' c', '\\ No newline at end of file', ''].join('\n'));
  assert.equal(d.head.length, 4);
  assert.equal(d.hunks.length, 1);
  assert.equal(d.hunks[0].section, 'fun main');
  assert.deepEqual(d.hunks[0].lines.map(l => [l.k, l.o, l.n]), [[' ', 1, 1], ['-', 2, 0], ['+', 0, 2], [' ', 3, 3]]);
  assert.equal(d.hunks[0].lines[3].noEol, true);
  assert.equal(d.added, 1);
  assert.equal(d.removed, 1);
  assert.match(hunkPatch(d, 0), /\\ No newline at end of file\n$/);
  assert.throws(() => hunkPatch(d, 5), /gone/);
});

test('inRepo refuses a name outside the repo', () => {
  assert.equal(inRepo('/r', 'a/b'), 'a/b');
  assert.throws(() => inRepo('/r', '../x'));
  assert.throws(() => inRepo('/r', '/etc/passwd'));
  assert.throws(() => inRepo('/r', ''));
  assert.equal(inRepo('/r', '..foo'), '..foo'); // a real name that starts with two dots
});

test('status and diff of a real repo, then stage and unstage one hunk', async () => {
  const { d, g } = repo();
  writeFileSync(join(d, 'f.txt'), lines(40));
  g('add', '.'); g('commit', '-q', '-m', 'one');
  const t = readFileSync(join(d, 'f.txt'), 'utf8').replace('line 2\n', 'LINE 2\n').replace('line 35\n', 'LINE 35\n');
  writeFileSync(join(d, 'f.txt'), t);
  writeFileSync(join(d, 'new.txt'), 'hi\n');

  const s = await status(d);
  assert.equal(s.repo, true);
  assert.equal(s.branch, 'main');
  assert.deepEqual(s.files.map(f => [f.path, f.kind]).sort(), [['f.txt', 'modified'], ['new.txt', 'untracked']]);

  const df = await diff(d, 'f.txt');
  assert.equal(df.hunks.length, 2);
  assert.equal(df.added, 2);
  const full = await diff(d, 'f.txt', { full: true });
  assert.equal(full.hunks.length, 1);
  assert.equal(full.hunks[0].lines.length, 42);

  const nw = await diff(d, 'new.txt');
  assert.equal(nw.hunks[0].lines[0].k, '+');

  // Stage the second hunk only.
  await apply(d, 'f.txt', 'stage', { hunk: 1, header: df.hunks[1].header });
  const staged = await diff(d, 'f.txt', { staged: true });
  assert.equal(staged.hunks.length, 1);
  assert.ok(staged.hunks[0].lines.some(l => l.t === 'LINE 35'));
  assert.equal((await diff(d, 'f.txt')).hunks.length, 1);

  // A stale header is refused.
  await assert.rejects(apply(d, 'f.txt', 'stage', { hunk: 0, header: '@@ -9 +9 @@' }), /changed/);

  await apply(d, 'f.txt', 'unstage', { hunk: 0 });
  assert.equal((await diff(d, 'f.txt', { staged: true })).hunks.length, 0);
  assert.equal((await diff(d, 'f.txt')).hunks.length, 2);
});

test('revert a hunk, a file, and a new file to the trash', async () => {
  const { d, g } = repo();
  writeFileSync(join(d, 'f.txt'), lines(40));
  g('add', '.'); g('commit', '-q', '-m', 'one');
  writeFileSync(join(d, 'f.txt'), lines(40).replace('line 2\n', 'X\n').replace('line 35\n', 'Y\n'));
  await apply(d, 'f.txt', 'revert', { hunk: 0 });
  const after = readFileSync(join(d, 'f.txt'), 'utf8');
  assert.ok(after.includes('line 2\n'));
  assert.ok(after.includes('Y\n'));
  await apply(d, 'f.txt', 'revert');
  assert.equal(readFileSync(join(d, 'f.txt'), 'utf8'), lines(40));

  writeFileSync(join(d, 'n.txt'), 'new\n');
  await assert.rejects(apply(d, 'n.txt', 'revert', { hunk: 0 }), /whole file/);
  const trash = join(d, '.trash-test');
  const r = await apply(d, 'n.txt', 'revert', { trash });
  assert.equal(existsSync(join(d, 'n.txt')), false);
  assert.equal(readdirSync(trash).length, 1);
  assert.ok(r.trashed);
});

test('stage and unstage a whole file in a repo with no commits', async () => {
  const { d } = repo();
  writeFileSync(join(d, 'a.txt'), 'a\n');
  await apply(d, 'a.txt', 'stage');
  assert.equal((await status(d)).files[0].kind, 'added');
  await apply(d, 'a.txt', 'unstage');
  assert.equal((await status(d)).files[0].kind, 'untracked');
});

test('outside a repo', async () => {
  const d = mkdtempSync(join(tmpdir(), 'mtty-nogit-'));
  assert.deepEqual(await status(d), { path: d, repo: false });
  await assert.rejects(diff(d, 'x'), /not in a git repo/);
});

test('status does not write the index (no .git/index.lock while the user commits)', async () => {
  const { d, g } = repo();
  writeFileSync(join(d, 'a.txt'), 'a\n');
  g('add', 'a.txt');
  g('commit', '-q', '-m', 'one');
  // A new mtime with the same content: a plain git status refreshes the index and rewrites it.
  execFileSync('touch', ['-d', '2021-01-01', join(d, 'a.txt')]);
  const before = readFileSync(join(d, '.git', 'index'));
  await status(d);
  assert.deepEqual(readFileSync(join(d, '.git', 'index')), before);
});
