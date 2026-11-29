import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, rmSync, readdirSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { accumulate, createRecorder, groupOf, newMinute, sampleOf, series, summary } from './metrics.js';

const P = (pid, ticks, writes, extra = {}) => ({ pid, start: 1, ticks, writes, rss: 1000, name: `p${pid}`, kind: 'other', comm: 'x', owner: null, ...extra });

test('groupOf: mttyd, sync, chat, service, build, other', () => {
  assert.equal(groupOf({ kind: 'mtty', comm: 'mtty-sync' }), 'sync');
  assert.equal(groupOf({ kind: 'mtty', comm: 'node' }), 'mttyd');
  assert.equal(groupOf({ kind: 'chat' }), 'chat');
  assert.equal(groupOf({ kind: 'other' }), 'other');
});

test('accumulate and sampleOf: deltas by group and by process, a share of a core and bytes a minute', () => {
  let acc = newMinute();
  accumulate(acc, [P(1, 100, 0, { kind: 'chat', owner: 'session:a', name: 'claude' }), P(2, 50, 1000, { kind: 'mtty', comm: 'mtty-sync', name: 'mtty-sync' })]);
  accumulate(acc, [P(1, 700, 0, { kind: 'chat', owner: 'session:a', name: 'claude' }), P(2, 80, 61000, { kind: 'mtty', comm: 'mtty-sync', name: 'mtty-sync' })]);
  const s = sampleOf(acc, 60, { load: 1 }, 5);
  assert.equal(s.cpu.chat, 0.1); // 600 ticks in 60 s = 6 s of CPU = 10 % of a core
  assert.equal(s.writes.sync, 60000);
  assert.equal(s.topCpu[0][0], 'claude (a)');
  assert.equal(s.topWrites[0][0], 'mtty-sync');
  assert.equal(s.load, 1);
  const next = newMinute(acc.last);
  accumulate(next, [P(1, 700, 0, { kind: 'chat', owner: 'session:a', name: 'claude' })]);
  assert.equal(next.groups.chat.cpu, 0);
});

test('recorder: a flush writes one file a day, read gives files and buffer, old days go', () => {
  const dir = mkdtempSync(join(tmpdir(), 'metrics-'));
  try {
    writeFileSync(join(dir, 'metrics-2000-01-01.jsonl'), '{"t":1}\n');
    const r = createRecorder(dir), now = Date.now();
    r.add({ t: now - 1000, a: 1 });
    r.flush(now);
    r.add({ t: now, a: 2 });
    assert.deepEqual(r.read(now - 60_000).map(s => s.a), [1, 2]);
    assert.equal(readdirSync(dir).some(f => f.includes('2000')), false);
  } finally { rmSync(dir, { recursive: true, force: true }); }
});

test('series and summary: means in steps, and a number that grew', () => {
  const samples = Array.from({ length: 40 }, (_, i) => ({ t: i * 60_000, cpu: { sync: i < 20 ? 0.01 : 0.2 }, writes: { sync: 1000 } }));
  const ser = series(samples, 0, 40 * 60_000, 4, s => s.cpu);
  assert.equal(ser.length, 4);
  assert.equal(ser[0].sync, 0.01);
  assert.equal(ser[3].sync, 0.2);
  const sum = summary(samples);
  assert.equal(sum.samples, 40);
  assert.deepEqual(sum.grew.map(g => g.what), ['CPU sync']);
  assert.equal(sum.cpu.sync.max, 0.2);
});
