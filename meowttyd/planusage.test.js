import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { MAX_MS, parsePlanUsage, pollStep, pickLimits, overlayUsage, fetchPlanUsage, statusSampleAt, POLL_MS, SLOW_MS } from './planusage.js';

const api = { five_hour: { utilization: 76, resets_at: '2026-11-17T14:29:59.899272+00:00' }, seven_day: { utilization: 77.5, resets_at: '2026-11-21T02:59:59+00:00' }, seven_day_opus: null, seven_day_sonnet: { utilization: 12, resets_at: '2026-11-21T02:59:59+00:00' } };

test('parse: windows in the status line shape', () => {
  const p = parsePlanUsage(api);
  assert.equal(p.fiveHour.used_percentage, 76);
  assert.equal(p.fiveHour.resets_at, Date.parse('2026-11-17T14:29:59.899272+00:00') / 1000 | 0);
  assert.equal(p.sevenDay.used_percentage, 77.5);
  assert.deepEqual(p.windows.map(w => w.label), ['Sonnet (7 days)']);
});
test('parse: no window gives null', () => {
  assert.equal(parsePlanUsage({ five_hour: null, seven_day: null }), null);
  assert.equal(parsePlanUsage(null), null);
  assert.equal(parsePlanUsage({ five_hour: { utilization: 0, resets_at: null } }).fiveHour.used_percentage, 0);
});
test('pollStep: 200, 429, 401', () => {
  const d = parsePlanUsage(api);
  const a = pollStep(null, 200, d, 1000);
  assert.deepEqual([a.stale, a.at, a.next], [false, 1000, 1000 + POLL_MS]);
  const b = pollStep(a, 429, null, 5000);
  assert.deepEqual([b.stale, b.data === d, b.next], [false, true, 5000 + SLOW_MS]);
  const c = pollStep(a, 401, null, 5000);
  assert.deepEqual([c.stale, c.data === d, c.next], [true, true, 5000 + SLOW_MS]);
  assert.equal(pollStep(b, 429, null, 9000).next, 9000 + 2 * SLOW_MS); // 429 in a row: the wait doubles
  let x = b; for (let i = 0; i < 6; i++) x = pollStep(x, 429, null, 0);
  assert.equal(x.next, MAX_MS);
  assert.equal(pollStep(b, 0, null, 9000).fails, 0);
  assert.equal(pollStep(b, 200, d, 9000).next, 9000 + SLOW_MS); // after a 429 the interval stays 60 s
  assert.equal(pollStep(c, 0, null, 9000).stale, true); // no network does not clear a stale mark
  assert.equal(pollStep(c, 200, d, 9000).stale, false);
});
test('pickLimits: newest wins, stale loses', () => {
  const base = { fiveHour: { used_percentage: 10 }, sevenDay: null };
  const poll = { data: parsePlanUsage(api), at: 2000, stale: false };
  assert.equal(pickLimits(base, 1000, poll).fiveHour.used_percentage, 76);
  assert.equal(pickLimits(base, 3000, poll), base);
  assert.equal(pickLimits(base, 1000, { ...poll, stale: true }), base);
  assert.equal(pickLimits(base, 1000, null), base);
  const half = { data: { fiveHour: { used_percentage: 5 }, sevenDay: null, windows: [] }, at: 2000, stale: false };
  assert.deepEqual(pickLimits({ fiveHour: null, sevenDay: { used_percentage: 9 } }, 1000, half), { fiveHour: { used_percentage: 5 }, sevenDay: { used_percentage: 9 } });
});
test('statusSampleAt: the time of the last request, not of the file', () => {
  assert.equal(statusSampleAt({ prompt_cache: { ttl: '1h', expires_at: 5000 } }), 1400 * 1000);
  assert.equal(statusSampleAt({ prompt_cache: { ttl: '5m', expires_at: 5000 } }), 4700 * 1000);
  assert.equal(statusSampleAt({ prompt_cache: { ttl: '2h', expires_at: 5000 } }), 0);
  assert.equal(statusSampleAt({ rate_limits: {} }), 0);
  assert.equal(statusSampleAt(null), 0);
  // An old status line written again after a poll keeps its old time, so the poll still wins.
  const poll = { data: parsePlanUsage(api), at: 5000 * 1000, stale: false };
  const old = { fiveHour: { used_percentage: 75 }, sevenDay: null };
  assert.equal(pickLimits(old, statusSampleAt({ prompt_cache: { ttl: '1h', expires_at: 7000 } }), poll).fiveHour.used_percentage, 76);
});
test('overlayUsage: limits and windows, same object when nothing changes', () => {
  const poll = { data: parsePlanUsage(api), at: 2000, stale: false };
  const u = { model: 'Haiku', fiveHour: null, sevenDay: null, windows: [{ label: 'Fable (7 days)' }] };
  const o = overlayUsage(u, 1000, poll);
  assert.equal(o.fiveHour.used_percentage, 76);
  assert.deepEqual(o.windows.map(w => w.label), ['Fable (7 days)', 'Sonnet (7 days)']);
  assert.equal(overlayUsage(u, 3000, poll), u);
  assert.equal(overlayUsage(null, 0, poll), null);
  assert.equal(overlayUsage(o, 1000, poll), o);
});
test('fetchPlanUsage: sends the token, handles each status', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'pu-'));
  assert.deepEqual(await fetchPlanUsage(dir), { status: 0, data: null }); // no login file
  writeFileSync(join(dir, '.credentials.json'), JSON.stringify({ claudeAiOauth: { accessToken: 'tok' } }));
  let seen;
  const ok = async (url, o) => { seen = { url, o }; return { status: 200, json: async () => api }; };
  const r = await fetchPlanUsage(dir, ok);
  assert.equal(r.status, 200);
  assert.equal(seen.o.headers.Authorization, 'Bearer tok');
  assert.equal(seen.o.headers['anthropic-beta'], 'oauth-2025-04-20');
  assert.equal(seen.url, 'https://api.anthropic.com/api/oauth/usage');
  assert.deepEqual(await fetchPlanUsage(dir, async () => ({ status: 401 })), { status: 401, data: null });
  assert.deepEqual(await fetchPlanUsage(dir, async () => { throw new Error('net'); }), { status: 0, data: null });
});
