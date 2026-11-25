import test from 'node:test';
import assert from 'node:assert/strict';
import { addUsage, dayOf, lastDays, mergeDays, sumFacets, usageReader } from './usagehistory.js';

const claudeLine = (id, at, out) => JSON.stringify({ type: 'assistant', timestamp: at, message: { id, model: 'claude-opus-5-5', usage: { input_tokens: 2, output_tokens: out, cache_read_input_tokens: 100, cache_creation_input_tokens: 10 } } });

test('usageReader claude: one record for each reply, also when the reply has several lines and the file grows', () => {
  const r = usageReader('claude');
  const at = '2026-11-21T10:00:00Z';
  const a = r.feed(claudeLine('m1', at, 5)), b = r.feed(claudeLine('m1', at, 5));
  assert.equal(a.output, 5);
  assert.equal(a.day, dayOf(Date.parse(at)));
  assert.equal(b, null);
  const again = usageReader('claude', r.state); // a later read of the same file
  assert.equal(again.feed(claudeLine('m1', at, 5)), null);
  assert.equal(again.feed(claudeLine('m2', at, 7)).output, 7);
  assert.equal(r.feed('{"type":"user"}'), null);
});

test('usageReader codex: the turn model, cached input apart, a repeated total counts once', () => {
  const r = usageReader('codex');
  r.feed(JSON.stringify({ type: 'turn_context', payload: { model: 'gpt-5.5' } }));
  const tc = total => JSON.stringify({ timestamp: '2026-11-05T15:22:51Z', type: 'event_msg', payload: { type: 'token_count', info: { total_token_usage: { total_tokens: total }, last_token_usage: { input_tokens: 100, cached_input_tokens: 60, output_tokens: 10 } } } });
  const x = r.feed(tc(110));
  assert.deepEqual([x.model, x.input, x.cacheRead, x.output], ['gpt-5.5', 40, 60, 10]);
  assert.equal(r.feed(tc(110)), null);
});

test('usageReader pi: usage and cost of an assistant message', () => {
  const r = usageReader('pi');
  const x = r.feed(JSON.stringify({ type: 'message', timestamp: '2026-11-20T08:00:00Z', message: { role: 'assistant', model: 'm', usage: { input: 3, output: 4, cacheRead: 5, cacheWrite: 6, cost: { total: 0.25 } } } }));
  assert.deepEqual([x.input, x.output, x.cacheRead, x.cacheWrite, x.cost], [3, 4, 5, 6, 0.25]);
});

test('addUsage, mergeDays and lastDays: totals by day and agent, empty days kept', () => {
  const a = {}, b = {};
  addUsage(a, 'claude', { day: '2026-11-20', input: 1, output: 2, cacheRead: 3, cacheWrite: 4, cost: 0 });
  addUsage(b, 'claude', { day: '2026-11-20', input: 1, output: 1, cacheRead: 0, cacheWrite: 0, cost: 0 });
  addUsage(b, 'pi', { day: '2026-11-21', input: 1, output: 1, cacheRead: 0, cacheWrite: 0, cost: 0.5 });
  const m = mergeDays(a, b);
  assert.equal(m['2026-11-20'].claude.output, 3);
  assert.equal(m['2026-11-20'].claude.turns, 2);
  const l = lastDays(m, 3, '2026-11-21');
  assert.deepEqual(l.map(d => d.day), ['2026-11-19', '2026-11-20', '2026-11-21']);
  assert.deepEqual(l[0].agents, {});
  assert.equal(l[2].agents.pi.cost, 0.5);
});

test('facets: model, folder and hour of each record, summed from a first day on', () => {
  const r = usageReader('codex');
  r.feed(JSON.stringify({ timestamp: '2026-11-20T09:00:00Z', type: 'turn_context', payload: { model: 'gpt-x', cwd: '/root/projects/a' } }));
  const rec = r.feed(JSON.stringify({ timestamp: '2026-11-20T09:01:00Z', type: 'event_msg', payload: { type: 'token_count', info: { last_token_usage: { input_tokens: 10, cached_input_tokens: 4, output_tokens: 2 }, total_token_usage: { total_tokens: 12 } } } }));
  assert.equal(rec.project, '/root/projects/a');
  assert.equal(rec.hour, new Date('2026-11-20T09:01:00Z').getHours());
  const days = {}, facets = {};
  addUsage(days, 'codex', rec, facets);
  addUsage(days, 'codex', { ...rec, day: '2026-11-10' }, facets);
  const s = sumFacets([facets], '2026-11-15');
  assert.equal(s.models['gpt-x'].input, 6);
  assert.equal(s.models['gpt-x'].turns, 1);
  assert.equal(s.projects['/root/projects/a'].cacheRead, 4);
  assert.equal(Object.keys(s.hours).length, 1);
  const pi = usageReader('pi');
  pi.feed(JSON.stringify({ type: 'session', cwd: '/root/x', timestamp: '2026-11-20T09:00:00Z' }));
  assert.equal(pi.feed(JSON.stringify({ type: 'message', timestamp: '2026-11-20T09:00:01Z', message: { role: 'assistant', model: 'm', usage: { input: 1, output: 1 } } })).project, '/root/x');
});

test('usageReader agy: a PLANNER_RESPONSE line of Antigravity', () => {
  const r = usageReader('agy', { cwd: '/root/p' });
  const rec = r.feed(JSON.stringify({ step_index: 3, source: 'MODEL', type: 'PLANNER_RESPONSE', status: 'DONE', created_at: '2026-11-20T20:50:36Z', model: 'gemini-3.8-flash-low', input_tokens: 2173, cache_read_tokens: 8185, output_tokens: 6 }));
  assert.deepEqual([rec.model, rec.input, rec.output, rec.cacheRead, rec.project], ['gemini-3.8-flash-low', 2173, 6, 8185, '/root/p']);
  assert.equal(r.feed(JSON.stringify({ type: 'USER_INPUT', created_at: '2026-11-20T20:50:36Z' })), null);
});
