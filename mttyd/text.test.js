// Run: node --test mttyd/text.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { plainTitle } from './text.js';

test('outputLog: a progress bar that redraws with \\r stays one line; \\r\\n is a line end', async () => {
  const { outputLog } = await import('./text.js');
  const o = outputLog(5);
  assert.deepEqual(o.push('Downloading\n#### 10%'), ['Downloading']);
  o.push('\r######## 50%');
  o.push('\r'); o.push('############ 90%');
  assert.deepEqual(o.lines(), ['Downloading', '############ 90%']);
  assert.deepEqual(o.push('\r\nDone\r\n'), ['############ 90%', 'Done']);
  assert.deepEqual(o.lines(), ['Downloading', '############ 90%', 'Done']);
  assert.equal(o.last(), 'Done');
});

test('plainTitle: no spinner glyph, no "OC | " of OpenCode', () => {
  assert.equal(plainTitle('✳ Fix the bug'), 'Fix the bug');
  assert.equal(plainTitle('OC | Pear reply'), 'Pear reply');
  assert.equal(plainTitle('~/p/x'), '~/p/x');
  assert.equal(plainTitle(undefined), '');
});
