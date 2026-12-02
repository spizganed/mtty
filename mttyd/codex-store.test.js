// Run: node --test mttyd/codex-store.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { codexItems, codexUsage } from './codex-store.js';

const line = (o) => JSON.stringify(o);
const codex = (payload, type = 'response_item') => line({ timestamp: '2026-01-01T00:00:00Z', type, payload });

test('codexItems: messages, reasoning, a command and its output', () => {
  assert.deepEqual(codexItems(codex({ type: 'message', role: 'user', content: [{ type: 'input_text', text: 'hello' }] })).map(i => [i.kind, i.text]), [['user', 'hello']]);
  // The instructions of the environment are not a chat message.
  assert.deepEqual(codexItems(codex({ type: 'message', role: 'user', content: [{ type: 'input_text', text: '<environment_context>phone</environment_context>' }] })), []);
  assert.deepEqual(codexItems(codex({ type: 'message', role: 'assistant', content: [{ type: 'output_text', text: 'hi' }] })).map(i => [i.kind, i.text]), [['text', 'hi']]);
  assert.deepEqual(codexItems(codex({ type: 'reasoning', summary: [{ type: 'summary_text', text: 'think' }] })).map(i => [i.kind, i.text]), [['thinking', 'think']]);
  assert.deepEqual(codexItems(codex({ type: 'function_call', name: 'exec_command', arguments: line({ cmd: ['bash', '-lc', 'ls -l'] }), call_id: 'c1' })).map(i => [i.kind, i.name, i.input.command]), [['tool', 'Bash', 'ls -l']]);
  const out = codexItems(codex({ type: 'function_call_output', call_id: 'c1', output: 'Script completed\nWall time 0.1 seconds\nOutput:\nfile.txt' }));
  assert.deepEqual(out.map(i => [i.kind, i.text, i.error]), [['result', 'file.txt', false]]);
  const bad = codexItems(codex({ type: 'function_call_output', call_id: 'c2', output: 'error: no such file' }));
  assert.equal(bad[0].error, true);
  const json = codexItems(codex({ type: 'function_call_output', call_id: 'c3', output: line({ output: 'bye' }) }));
  assert.equal(json[0].text, 'bye');
});

test('codexItems: an apply_patch becomes one Edit', () => {
  const patch = '*** Begin Patch\n*** Update File: a.txt\n-old\n+new\n*** End Patch';
  const items = codexItems(codex({ type: 'custom_tool_call', name: 'apply_patch', input: patch, call_id: 'p1' }));
  assert.equal(items[0].kind, 'tool');
  assert.equal(items[0].name, 'Edit');
  assert.equal(items[0].input.file_path, 'a.txt');
  assert.equal(items[0].input.old_string, 'old');
  assert.equal(items[0].input.new_string, 'new');
});

test('codexItems: an error event and a broken line', () => {
  assert.deepEqual(codexItems(codex({ type: 'error', message: 'stream error' }, 'event_msg')).map(i => [i.kind, i.text]), [['error', 'stream error']]);
  assert.deepEqual(codexItems('{not json'), []);
});

test('codexUsage: the model, the context and the limits by window', () => {
  const dir = mkdtempSync(join(tmpdir(), 'mtty-parsers-'));
  try {
    const file = join(dir, 'rollout-x.jsonl');
    writeFileSync(file, [
      line({ type: 'turn_context', payload: { model: 'gpt-5-codex', effort: 'medium' } }),
      line({ type: 'event_msg', payload: {
        type: 'token_count',
        info: { model_context_window: 200000, last_token_usage: { total_tokens: 50000 } },
        rate_limits: {
          primary: { used_percent: 12.5, window_minutes: 300, resets_at: 100 },
          secondary: { used_percent: 40, window_minutes: 10080, resets_at: 200 },
        },
      } }),
    ].join('\n'));
    const u = codexUsage(file);
    assert.equal(u.model, 'gpt-5-codex');
    assert.equal(u.modelId, 'gpt-5-codex');
    assert.equal(u.effort, 'medium');
    assert.equal(u.context.used_percentage, 25);
    assert.deepEqual(u.fiveHour, { used_percentage: 12.5, resets_at: 100 });
    assert.deepEqual(u.sevenDay, { used_percentage: 40, resets_at: 200 });
    assert.deepEqual(u.windows, []);

    // A plan with another window (30 days on the free plan) gets its own row.
    writeFileSync(file, line({ type: 'turn_context', payload: { model: 'm' } }) + '\n' + line({ type: 'event_msg', payload: {
      type: 'token_count', info: { model_context_window: 100, last_token_usage: { total_tokens: 10 } },
      rate_limits: { primary: { used_percent: 5, window_minutes: 43200, resets_at: 300 } },
    } }));
    assert.deepEqual(codexUsage(file).windows, [{ label: '30 days', used_percentage: 5, resets_at: 300 }]);

    assert.equal(codexUsage(join(dir, 'missing.jsonl')), null);
  } finally { rmSync(dir, { recursive: true, force: true }); }
});

test('codexItems: an attached image is an image item, not tag text', () => {
  const line = JSON.stringify({ timestamp: '2026-10-31T12:52:26.017Z', type: 'response_item', payload: { type: 'message', id: 'm1', role: 'user', content: [
    { type: 'input_text', text: '<image name=[Image #1] path="/root/projects/cat.png">' },
    { type: 'input_image', image_url: 'data:image/png;base64,AAAA' },
    { type: 'input_text', text: '</image>' },
    { type: 'input_text', text: '[Image #1] What animal is this?' },
  ] } });
  const items = codexItems(line);
  assert.deepEqual(items.map(i => [i.kind, i.src || i.text]), [['image', '/root/projects/cat.png'], ['user', '[Image #1] What animal is this?']]);
});

test('Codex subagents: spawn_agent is a Task card; its output names the child thread; codexDone reads the last turn', async () => {
  const { codexItems, codexSpawnId, codexDone } = await import('./codex-store.js');
  const L = o => JSON.stringify(o);
  const call = L({ type: 'response_item', payload: { type: 'function_call', name: 'multi_agent_v1.spawn_agent', call_id: 'call_s', arguments: '{"message":"Count the files","agent_type":"explorer"}' } });
  assert.deepEqual(codexItems(call)[0], { id: 'call_s', kind: 'tool', name: 'Task', input: { description: 'explorer', prompt: 'Count the files' }, ts: undefined });
  const out = L({ type: 'response_item', payload: { type: 'function_call_output', call_id: 'call_s', output: '{"agent_id":"0199-child","nickname":"Ada"}' } });
  assert.deepEqual(codexSpawnId(['junk', call, out], 'call_s'), { id: '0199-child', nickname: 'Ada' });
  assert.equal(codexSpawnId([call], 'call_s'), null, 'no output yet');
  assert.equal(codexSpawnId([L({ type: 'response_item', payload: { type: 'function_call_output', call_id: 'call_s', output: '{"agent_id":"../x"}' } })], 'call_s'), null, 'a bad id');
  const ev = t => L({ type: 'event_msg', payload: { type: t } });
  assert.equal(codexDone([ev('task_started'), ev('task_complete')]), true);
  assert.equal(codexDone([ev('task_started'), ev('task_complete'), ev('task_started')]), false);
  assert.equal(codexDone([ev('task_started'), ev('turn_aborted')]), true);
  assert.equal(codexDone([]), false);
});

test('codexItems: update_plan is a TodoWrite checklist', () => {
  const line = JSON.stringify({ type: 'response_item', timestamp: '2026-11-24T00:00:00Z', payload: { type: 'function_call', name: 'update_plan', call_id: 'c1', arguments: JSON.stringify({ explanation: 'x', plan: [{ step: 'Read', status: 'completed' }, { step: 'Write', status: 'in_progress' }] }) } });
  const [item] = codexItems(line);
  assert.equal(item.name, 'TodoWrite');
  assert.deepEqual(item.input.todos, [{ content: 'Read', status: 'completed' }, { content: 'Write', status: 'in_progress' }]);
});

test('codexItems: a line that is not an object gives no items', () => {
  for (const line of ['null', '7', '"x"', 'true']) assert.deepEqual(codexItems(line), []);
});
