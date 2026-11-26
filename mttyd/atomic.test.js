import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, lstatSync, mkdtempSync, readFileSync, readdirSync, statSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { writeAtomic } from './atomic.js';

const dir = () => mkdtempSync(join(tmpdir(), 'mtty-atomic-'));

test('a new file gets the data and no temporary file stays', () => {
  const d = dir();
  writeAtomic(join(d, 'a.json'), '{"x":1}');
  assert.equal(readFileSync(join(d, 'a.json'), 'utf8'), '{"x":1}');
  assert.deepEqual(readdirSync(d), ['a.json']);
});

test('a link stays a link and the file that it names changes', () => {
  const d = dir();
  writeFileSync(join(d, 'real.json'), 'old');
  symlinkSync(join(d, 'real.json'), join(d, 'link.json'));
  writeAtomic(join(d, 'link.json'), 'new');
  assert.ok(lstatSync(join(d, 'link.json')).isSymbolicLink());
  assert.equal(readFileSync(join(d, 'real.json'), 'utf8'), 'new');
});

test('the mode of an old file stays', () => {
  const d = dir();
  writeFileSync(join(d, 's.json'), 'x', { mode: 0o600 });
  writeAtomic(join(d, 's.json'), 'y');
  assert.equal(statSync(join(d, 's.json')).mode & 0o777, 0o600);
  assert.ok(existsSync(join(d, 's.json')));
});
