// Run: node --test mttyd/storageinfo.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { headName, firstVersion, gitSummary, isDaemonLog, isNewer, oldPaths } from './storageinfo.js';

test('headName reads the name of every status head', () => {
  assert.equal(headName('## beta...origin/beta [ahead 2]'), 'beta');
  assert.equal(headName('## main'), 'main');
  assert.equal(headName('## No commits yet on trunk'), 'trunk');
  assert.equal(headName('## HEAD (no branch)'), null);
});

test('gitSummary counts changed files and reads the commit time', () => {
  const s = gitSummary('## main...origin/main\n M a.js\n?? b.js\n', '1700000000\n');
  assert.deepEqual(s, { head: 'main', changed: 2, last: 1700000000000 });
  assert.deepEqual(gitSummary('', ''), { head: null, changed: 0, last: 0 });
});

test('oldPaths keeps what a file touched inside the age', () => {
  const now = 10 * 86_400_000;
  const list = [{ path: 'a', newest: now - 2 * 86_400_000 }, { path: 'b', newest: now - 1000 }, { path: 'c', newest: NaN }];
  assert.deepEqual(oldPaths(list, now), ['a']);
});

test('isDaemonLog matches only daemon logs', () => {
  assert.equal(isDaemonLog('daemon-1234.out.log'), true);
  assert.equal(isDaemonLog('daemon-1234.pid'), false);
});

test('firstVersion and isNewer compare tool versions', () => {
  assert.equal(firstVersion('2.1.138 (Claude Code)'), '2.1.138');
  assert.equal(firstVersion('no number'), null);
  assert.equal(isNewer('2.1.139', '2.1.138'), true);
  assert.equal(isNewer('2.1.138', '2.1.138'), false);
  assert.equal(isNewer('0.9.0', '0.10.0'), false);
  assert.equal(isNewer('1.0.0', '1.0.0-beta.1'), true);
});
