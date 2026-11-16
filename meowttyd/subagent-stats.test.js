import test from 'node:test';
import assert from 'node:assert/strict';
import { subagentStats } from './subagent-stats.js';

const line = (id, ts, usage, content = []) => JSON.stringify({ type: 'assistant', timestamp: ts, uuid: `u${ts}`, message: { id, model: 'claude-sonnet-5-5', usage, content } });

test('subagentStats counts a reply once and reads the last reply for the context', () => {
  const text = [
    line('m1', '2026-11-15T06:00:00.000Z', { input_tokens: 2, output_tokens: 10, cache_creation_input_tokens: 100, cache_read_input_tokens: 0 }, [{ type: 'tool_use' }]),
    line('m1', '2026-11-15T06:00:01.000Z', { input_tokens: 2, output_tokens: 10, cache_creation_input_tokens: 100, cache_read_input_tokens: 0 }, [{ type: 'tool_use' }]),
    line('m2', '2026-11-15T06:01:00.000Z', { input_tokens: 3, output_tokens: 20, cache_creation_input_tokens: 5, cache_read_input_tokens: 100 }),
    'not json',
  ].join('\n');
  const s = subagentStats(text, () => 200000);
  assert.equal(s.turns, 2);
  assert.equal(s.toolCalls, 2);
  assert.equal(s.output, 30);
  assert.equal(s.contextUsed, 108);
  assert.equal(s.contextWindow, 200000);
  assert.equal(s.cacheTtl, '5m');
  assert.equal(s.cacheAt, Date.parse('2026-11-15T06:01:00.000Z'));
  assert.equal(s.endedAt - s.startedAt, 60000);
});

test('subagentStats of an empty transcript has no model or context', () => {
  const s = subagentStats('');
  assert.equal(s.turns, 0);
  assert.equal(s.model, undefined);
  assert.equal(s.contextUsed, undefined);
});
