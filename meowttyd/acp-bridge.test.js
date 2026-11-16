// The ACP bridge for chat-only Antigravity, against a fake `agy acp` (fixtures/fake-acp.mjs).
import test from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { existsSync, mkdtempSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createInterface } from 'node:readline';
import { toolOf, resultText, toolStep, permissionPick, commandHints, replayLines } from './acp-bridge.mjs';

const here = dirname(fileURLToPath(import.meta.url));

test('toolOf and resultText map ACP tool calls to Claude tools', () => {
  assert.deepEqual(toolOf({ kind: 'execute', rawInput: { CommandLine: 'ls' } }), { name: 'Bash', input: { command: 'ls' } });
  assert.deepEqual(toolOf({ kind: 'edit', locations: [{ path: '/a' }], rawInput: { Content: 'x' } }), { name: 'Edit', input: { file_path: '/a', new_string: 'x' } });
  assert.equal(resultText({ rawOutput: { output: 'Command exited with code 0.\n\nCommand output:\nhi' } }), 'hi');
});

for (const allow of [true, false]) {
  test(`the bridge asks for an action and ${allow ? 'runs' : 'stops'} it`, async () => {
    const dir = mkdtempSync(join(tmpdir(), 'acp-'));
    const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, MEOWTTY_TRANSCRIPT_DIR: dir, MEOWTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs') } });
    const seen = [];
    const done = new Promise(res => createInterface({ input: p.stdout }).on('line', l => {
      const m = JSON.parse(l); seen.push(m);
      if (m.type === 'control_request') p.stdin.write(JSON.stringify({ type: 'control_response', response: { request_id: m.request_id, response: { behavior: allow ? 'allow' : 'deny' } } }) + '\n');
      if (m.type === 'result') res();
    }));
    p.stdin.write(JSON.stringify({ type: 'user', message: { role: 'user', content: [{ type: 'text', text: 'list' }] } }) + '\n');
    await done; p.kill();
    const req = seen.find(m => m.type === 'control_request');
    assert.equal(req.request.tool_name, 'Bash');
    assert.equal(req.request.input.command, 'ls');
    const lines = readFileSync(join(dir, 's1.jsonl'), 'utf8').trim().split('\n').map(JSON.parse);
    // The message of the user comes first: the chat shows it after a reload, and History takes its title from it.
    assert.deepEqual(lines.map(l => (typeof l.message.content === 'string' ? l.message.content : l.message.content[0].type)), ['list', 'thinking', 'tool_use', 'tool_result', 'text']);
    assert.equal(lines.at(-1).message.content[0].text, allow ? 'Done.' : 'Denied.');
    assert.equal(lines[3].message.content[0].is_error, !allow);
    assert.ok(lines.every(l => l.cwd === dir), 'each line carries the folder');
  });
}

test('the bridge resumes a chat: it skips the replay, keeps the transcript and saves the model list', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'acp-'));
  writeFileSync(join(dir, 'old1.jsonl'), '{"type":"user","message":{"role":"user","content":"earlier"}}\n');
  const models = join(dir, 'models.json');
  const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, MEOWTTY_TRANSCRIPT_DIR: dir, MEOWTTY_AGY_RESUME: 'old1', MEOWTTY_AGY_MODELS: models, MEOWTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs') } });
  const init = await new Promise(res => createInterface({ input: p.stdout }).on('line', l => { const m = JSON.parse(l); if (m.subtype === 'init') res(m); }));
  p.kill();
  assert.equal(init.session_id, 'old1');
  assert.equal(readFileSync(join(dir, 'old1.jsonl'), 'utf8').trim().split('\n').length, 1, 'the replay is not written again');
  assert.deepEqual(JSON.parse(readFileSync(models, 'utf8')).map(m => m.id), ['m-low', 'm-high']);
});

test('the bridge resumes a chat with no transcript: it writes the replay; notes only writes nothing', async () => {
  for (const notesOnly of [false, true]) {
    const dir = mkdtempSync(join(tmpdir(), 'acp-'));
    const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, MEOWTTY_TRANSCRIPT_DIR: dir, MEOWTTY_AGY_RESUME: 'old2', MEOWTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs'), ...(notesOnly ? { MEOWTTY_AGY_NOTES_ONLY: '1' } : {}) } });
    await new Promise(res => createInterface({ input: p.stdout }).on('line', l => { if (JSON.parse(l).subtype === 'init') res(); }));
    p.kill();
    if (notesOnly) { assert.equal(existsSync(join(dir, 'old2.jsonl')), false); continue; }
    const lines = readFileSync(join(dir, 'old2.jsonl'), 'utf8').trim().split('\n').map(l => JSON.parse(l));
    assert.deepEqual(lines.map(l => l.message.content[0].text), ['old reply']);
  }
});

test('DeepSeek Harness: the model of configOptions, its tool names and its text results', async () => {
  const { modelOption, toolOf, resultText } = await import('./acp-bridge.mjs');
  const v = '["amd-tokenlab","DeepSeek-V4.1-Flash"]';
  const o = modelOption([{ id: 'model', category: 'model', type: 'select', currentValue: v, options: [{ group: 'amd-tokenlab', name: 'AMD Token Lab', options: [{ value: v, name: 'DeepSeek V4.1 Flash' }] }] }]);
  assert.deepEqual(o, { id: 'model', current: 'amd-tokenlab/DeepSeek-V4.1-Flash', models: [{ modelId: 'amd-tokenlab/DeepSeek-V4.1-Flash', value: v, name: 'AMD Token Lab · DeepSeek V4.1 Flash' }] });
  assert.equal(modelOption([]), null);
  assert.deepEqual(toolOf({ kind: 'other', title: 'bash', rawInput: { command: 'echo hi' } }), { name: 'Bash', input: { command: 'echo hi' } });
  assert.equal(toolOf({ kind: 'other', title: 'read', rawInput: { path: '/a' } }).input.file_path, '/a');
  assert.equal(resultText({ status: 'completed', content: [{ type: 'content', content: { type: 'text', text: 'hi\n' } }] }), 'hi');
});

test('toolStep merges updates and writes a tool_use only when the input changes', () => {
  const a = toolStep(undefined, { toolCallId: 't1', kind: 'execute', status: 'pending' });
  assert.ok(a.use && !a.done);
  const b = toolStep(a.call, { toolCallId: 't1', status: 'in_progress' });
  assert.equal(b.use, null);
  const c = toolStep(b.call, { toolCallId: 't1', rawInput: { command: 'ls' }, status: 'completed' });
  assert.ok(c.use && c.done);
});

test('permissionPick: always picks allow_always, a plain allow picks allow_once', () => {
  const options = [{ kind: 'allow_once', optionId: 'o' }, { kind: 'allow_always', optionId: 'a' }, { kind: 'reject_once', optionId: 'r' }];
  assert.equal(permissionPick(options, { behavior: 'allow', updatedPermissions: [{}] }).optionId, 'a');
  assert.equal(permissionPick(options, { behavior: 'allow' }).optionId, 'o');
  assert.equal(permissionPick(options, { behavior: 'deny' }).optionId, 'r');
});

test('commandHints drops the slash and nameless entries', () => {
  assert.deepEqual(commandHints([{ name: '/help', description: 'x' }, {}]), [{ name: 'help', description: 'x' }]);
});

test('acp bridge: the replay of a resumed chat becomes transcript lines', () => {
  const line = (type, message) => ({ type, message });
  const lines = replayLines([
    { sessionUpdate: 'user_message_chunk', content: { text: 'list ' } }, { sessionUpdate: 'user_message_chunk', content: { text: 'files' } },
    { sessionUpdate: 'agent_thought_chunk', content: { text: 'plan' } },
    { sessionUpdate: 'tool_call', toolCallId: 't1', kind: 'execute', rawInput: { command: 'ls' }, status: 'in_progress' },
    { sessionUpdate: 'tool_call_update', toolCallId: 't1', status: 'completed', rawOutput: { output: 'a.txt' } },
    { sessionUpdate: 'agent_message_chunk', content: { text: 'One file.' } },
    { sessionUpdate: 'session_info_update' },
  ], line);
  assert.deepEqual(lines.map(l => [l.type, typeof l.message.content === 'string' ? l.message.content : l.message.content[0].type]),
    [['user', 'list files'], ['assistant', 'thinking'], ['assistant', 'tool_use'], ['user', 'tool_result'], ['assistant', 'text']]);
  assert.equal(lines[3].message.content[0].content, 'a.txt');
});
