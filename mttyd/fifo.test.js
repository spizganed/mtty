import { test } from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { closeSync, constants as FS, mkdtempSync, openSync, readSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { GONE, closePipe, pipeReady, writePipe } from './fifo.js';

function fifo() {
  const d = mkdtempSync(join(tmpdir(), 'mtty-fifo-'));
  const sf = join(d, 'chat.json');
  execFileSync('mkfifo', [`${sf}.in`]);
  return { sf, run: { sf, fd: null } };
}
const reader = sf => openSync(`${sf}.in`, FS.O_RDONLY | FS.O_NONBLOCK);
const read = fd => { const b = Buffer.alloc(256); const n = readSync(fd, b, 0, 256, null); return b.toString('utf8', 0, n); };

test('no reader: the write fails at once, nothing is lost in silence', async () => {
  const { run } = fifo();
  await assert.rejects(writePipe(run, Buffer.from('x\n')), new RegExp(GONE.slice(0, 20)));
  assert.equal(await pipeReady(run, 300), false);
});

test('a reader gets the line', async () => {
  const { sf, run } = fifo();
  const r = reader(sf);
  assert.equal(await pipeReady(run, 300), true);
  await writePipe(run, Buffer.from('hello\n'));
  assert.equal(read(r), 'hello\n');
  closeSync(r); closePipe(run);
});

test('a new FIFO at the same path (window restart): the writer opens the new one', async () => {
  const { sf, run } = fifo();
  const old = reader(sf);
  await writePipe(run, Buffer.from('one\n'));
  assert.equal(read(old), 'one\n');
  rmSync(`${sf}.in`);
  execFileSync('mkfifo', [`${sf}.in`]);
  const fresh = reader(sf);
  await writePipe(run, Buffer.from('two\n'));
  assert.equal(read(fresh), 'two\n');
  closeSync(old); closeSync(fresh); closePipe(run);
});

test('the reader went away: EPIPE gives GONE', async () => {
  const { sf, run } = fifo();
  const r = reader(sf);
  await writePipe(run, Buffer.from('a\n'));
  closeSync(r);
  await assert.rejects(writePipe(run, Buffer.from('b\n')), new RegExp(GONE.slice(0, 20)));
  assert.equal(run.fd, null);
});

// A message with pictures is larger than the pipe buffer (64 KiB). The agent reads its input only after its start.
test('a large message waits for a reader that starts late, and comes in full and in order', async () => {
  const { sf, run } = fifo();
  const r = reader(sf);
  const big = Buffer.alloc(400_000, 'a');
  big[big.length - 1] = 10;
  const sent = Promise.all([writePipe(run, big), writePipe(run, Buffer.from('next\n'))]);
  await new Promise(res => setTimeout(res, 3000));
  const got = [];
  const buf = Buffer.alloc(65536);
  for (let total = 0; total < big.length + 5;) {
    let n = 0;
    try { n = readSync(r, buf, 0, buf.length, null); } catch (e) { if (e.code !== 'EAGAIN') throw e; }
    if (n) { got.push(Buffer.from(buf.subarray(0, n))); total += n; } else await new Promise(res => setTimeout(res, 5));
  }
  await sent;
  assert.ok(Buffer.concat(got).equals(Buffer.concat([big, Buffer.from('next\n')])));
  closeSync(r); closePipe(run);
});
