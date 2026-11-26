// Run: node --test mttyd/transcript.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { appendFileSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { createTail, mergeByTime, runFailure } from './transcript.js';

const parse = line => (line.trim() ? [line] : []);
const setup = () => {
  const dir = mkdtempSync(join(tmpdir(), 'tail-test-'));
  return { dir, file: join(dir, 'chat.jsonl'), done: () => rmSync(dir, { recursive: true, force: true }) };
};

test('read returns the new whole lines and keeps a part line for the next read', () => {
  const t = setup();
  const tail = createTail();
  writeFileSync(t.file, 'a\nb\npart');
  tail.switchTo(t.file);
  assert.deepEqual(tail.read(parse), ['a', 'b']);
  assert.deepEqual(tail.read(parse), []);
  appendFileSync(t.file, 'ial\nc\n');
  assert.deepEqual(tail.read(parse), ['partial', 'c']);
  t.done();
});

test('a file that got smaller is read again from the start', () => {
  const t = setup();
  const tail = createTail();
  writeFileSync(t.file, 'one\ntwo\nthree\n');
  tail.switchTo(t.file);
  tail.read(parse);
  writeFileSync(t.file, 'x\n');
  assert.deepEqual(tail.read(parse), ['x']);
  t.done();
});

test('with tail, a big file is read from near its end and the part line at the cut is dropped', () => {
  const t = setup();
  const tail = createTail(20);
  writeFileSync(t.file, 'aaaaaaaaaa\nbbbbbbbbbb\ncccccccccc\ndddddddddd\n'); // 44 bytes
  tail.switchTo(t.file);
  const items = tail.read(parse, true);
  assert.deepEqual(items, ['dddddddddd']); // the cut falls inside the c line: that part line is dropped
  t.done();
});

test('without tail, the whole file is read', () => {
  const t = setup();
  const tail = createTail(20);
  writeFileSync(t.file, 'aaaaaaaaaa\nbbbbbbbbbb\ncccccccccc\n');
  tail.switchTo(t.file);
  assert.equal(tail.read(parse).length, 3);
  t.done();
});

test('a missing file gives no items, and switchTo starts another file from its top', () => {
  const t = setup();
  const tail = createTail();
  tail.switchTo(join(t.dir, 'none.jsonl'));
  assert.deepEqual(tail.read(parse), []);
  writeFileSync(t.file, 'k\n');
  tail.switchTo(t.file);
  assert.deepEqual(tail.read(parse), ['k']);
  tail.file = undefined; // a new key: the file is chosen again, the offset stays until switchTo
  assert.equal(tail.file, undefined);
  t.done();
});

test('mergeByTime: notes go between the items by their time', () => {
  const items = [{ id: 'a', ts: 1 }, { id: 'b', ts: 5 }, { id: 'c' }, { id: 'd', ts: 9 }];
  const notes = [{ id: 'n1', ts: 3 }, { id: 'n2', ts: 4 }, { id: 'n3', ts: 12 }];
  assert.deepEqual(mergeByTime(items, notes).map(i => i.id), ['a', 'n1', 'n2', 'b', 'c', 'd', 'n3']);
  assert.equal(mergeByTime(items, []), items);
  assert.deepEqual(mergeByTime([], notes).map(i => i.id), ['n1', 'n2', 'n3']);
});

test('runFailure: a run with only a synthetic error failed; a real reply means it ran', () => {
  const user = JSON.stringify({ type: 'user', message: { role: 'user', content: 'Say hi' } });
  const err = JSON.stringify({ type: 'assistant', error: 'authentication_failed', isApiErrorMessage: true, message: { model: '<synthetic>', content: [{ type: 'text', text: 'Invalid API key · Fix external API key' }] } });
  const real = JSON.stringify({ type: 'assistant', message: { model: 'claude-haiku-5-5', content: [{ type: 'text', text: 'Hi' }] } });
  assert.equal(runFailure([user, err, ''].join('\n')), 'Invalid API key · Fix external API key');
  assert.equal(runFailure([user, err, user, real].join('\n')), null);
  assert.equal(runFailure([user, real].join('\n')), null);
  assert.equal(runFailure(user), null);
});

test('with tail, the read goes further back until it has the wanted items', () => {
  const t = setup();
  const tail = createTail(20, 1000);
  writeFileSync(t.file, 'aaaaaaaaaa\nbbbbbbbbbb\ncccccccccc\ndddddddddd\n'); // 44 bytes
  tail.switchTo(t.file);
  assert.deepEqual(tail.read(parse, true, 3), ['bbbbbbbbbb', 'cccccccccc', 'dddddddddd']); // 20 bytes: 1 item; 40 bytes: 3
  appendFileSync(t.file, 'e\n');
  assert.deepEqual(tail.read(parse), ['e']);
  t.done();
});

test('with tail, the read stops at the byte limit', () => {
  const t = setup();
  const tail = createTail(20, 20);
  writeFileSync(t.file, 'aaaaaaaaaa\nbbbbbbbbbb\ncccccccccc\ndddddddddd\n');
  tail.switchTo(t.file);
  assert.deepEqual(tail.read(parse, true, 400), ['dddddddddd']);
  t.done();
});
