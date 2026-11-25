import test from 'node:test';
import assert from 'node:assert/strict';
import { cleanSchedule, isDue, nextRun } from './schedules.js';

const base = { cwd: '/root/projects/x', harness: 'claude', prompt: 'Check the build' };
const at = (y, mo, d, h, mi) => new Date(y, mo - 1, d, h, mi).getTime();

test('cleanSchedule: keeps a good schedule, refuses a bad one', () => {
  const s = cleanSchedule({ ...base, repeat: 'daily', at: '07:30' });
  assert.equal(s.on, true);
  assert.equal(s.name, 'Check the build');
  assert.equal(cleanSchedule({ ...base, repeat: 'daily', at: '7:30' }), null);
  assert.equal(cleanSchedule({ ...base, repeat: 'hours', every: 0 }), null);
  assert.equal(cleanSchedule({ ...base, cwd: 'rel', repeat: 'daily', at: '07:30' }), null);
  assert.equal(cleanSchedule({ ...base, repeat: 'yearly', at: '07:30' }), null);
});

test('nextRun: daily, weekdays (skips the weekend), every n hours, once', () => {
  const daily = cleanSchedule({ ...base, repeat: 'daily', at: '07:30' });
  assert.equal(nextRun(daily, at(2026, 11, 21, 6, 0)), at(2026, 11, 21, 7, 30));
  assert.equal(nextRun(daily, at(2026, 11, 21, 8, 0)), at(2026, 11, 22, 7, 30));
  const work = cleanSchedule({ ...base, repeat: 'weekdays', at: '07:30' });
  assert.equal(nextRun(work, at(2026, 11, 21, 8, 0)), at(2026, 11, 23, 7, 30)); // Saturday: on to Monday
  const hours = cleanSchedule({ ...base, repeat: 'hours', every: 3 });
  assert.equal(nextRun({ ...hours, last: at(2026, 11, 21, 6, 0) }, at(2026, 11, 21, 7, 0)), at(2026, 11, 21, 9, 0));
  const once = cleanSchedule({ ...base, repeat: 'once', at: '2026-11-22T10:00' });
  assert.equal(nextRun(once, at(2026, 11, 21, 0, 0)), Date.parse('2026-11-22T10:00'));
  assert.equal(nextRun({ ...once, last: 1 }, at(2026, 11, 21, 0, 0)), null);
  assert.equal(nextRun({ ...daily, on: false }, 0), null);
});

test('isDue: a missed daily run catches up once; a new schedule waits for its time', () => {
  const daily = cleanSchedule({ ...base, repeat: 'daily', at: '07:30' });
  const start = at(2026, 11, 21, 9, 0);
  assert.equal(isDue(daily, start, start), false); // new: the next 07:30 is tomorrow
  assert.equal(isDue({ ...daily, last: at(2026, 11, 20, 7, 30) }, start, start), true); // the run of today was missed
  assert.equal(isDue({ ...daily, last: at(2026, 11, 21, 9, 0) }, start, start), false);
});

test('an alarm wake makes a never-run schedule due that mttyd started after', () => {
  const at = new Date(2026, 10, 25, 8, 0).getTime();
  const s = { id: 'a', on: true, repeat: 'daily', at: '08:00', last: 0 };
  const start = at + 20_000; // mttyd started 20 s after the alarm time
  assert.equal(isDue(s, start + 5_000, start), false); // the 30 s tick alone misses it
  assert.equal(isDue(s, start + 5_000, Math.min(start, at - 60_000)), true);
});
