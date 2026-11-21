import test from 'node:test';
import assert from 'node:assert/strict';
import { addUsage, dayOf, lastDays, mergeDays, usageReader } from './usagehistory.js';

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
