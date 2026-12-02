// The ACP bridge for chat-only Antigravity, against a fake `agy acp` (fixtures/fake-acp.mjs).
import test from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createInterface } from 'node:readline';
import { toolOf, resultText, toolStep, permissionPick, commandHints, replayLines, keepTail, tailBuffer, acpMcpServers, isPlanToggle, acpErrorText, agentSpawn, OPENER_SCRIPT, planOptionOf, rowMode, modesOf } from './acp-bridge.mjs';
import { execFileSync } from 'node:child_process';

const here = dirname(fileURLToPath(import.meta.url));
// Tests run inside mtty Antigravity sessions too: drop inherited MTTY_AGY_* overrides so each test controls bridge mode/args.
for (const k of Object.keys(process.env)) if (k.startsWith('MTTY_AGY_') || k.startsWith('MTTY_ACP_')) delete process.env[k];

test('toolOf and resultText map ACP tool calls to Claude tools', () => {
  assert.deepEqual(toolOf({ kind: 'execute', rawInput: { CommandLine: 'ls' } }), { name: 'Bash', input: { command: 'ls' } });
  assert.deepEqual(toolOf({ kind: 'edit', locations: [{ path: '/a' }], rawInput: { Content: 'x' } }), { name: 'Write', input: { file_path: '/a', content: 'x' } });
  // The first event of an Antigravity edit has only the path: no empty Write before the diff arrives.
  assert.deepEqual(toolOf({ kind: 'edit', locations: [{ path: '/a' }], rawInput: {} }), { name: 'Edit', input: { file_path: '/a' } });
  assert.equal(resultText({ rawOutput: { output: 'Command exited with code 0.\n\nCommand output:\nhi' } }), 'hi');
});

test('toolOf: edit calls of each agent become Edit, Write or MultiEdit with old and new text', () => {
  // Codex / OpenCode: a diff content block.
  assert.deepEqual(toolOf({ kind: 'edit', locations: [{ path: '/a' }], content: [{ type: 'diff', path: '/a', oldText: 'a\nb', newText: 'a\nc' }] }),
    { name: 'Edit', input: { file_path: '/a', old_string: 'a\nb', new_string: 'a\nc' } });
  // A new file: oldText null.
  assert.deepEqual(toolOf({ kind: 'edit', content: [{ type: 'diff', path: '/n', oldText: null, newText: 'hi' }] }),
    { name: 'Write', input: { file_path: '/n', content: 'hi' } });
  // Antigravity replace_file_content: raw TargetContent and ReplacementContent, no diff block.
  assert.deepEqual(toolOf({ kind: 'edit', rawInput: { AbsolutePath: '/g', TargetContent: 'foo', ReplacementContent: 'bar' } }),
    { name: 'Edit', input: { file_path: '/g', old_string: 'foo', new_string: 'bar' } });
  // Claude-style and OpenCode raw names.
  assert.deepEqual(toolOf({ kind: 'edit', rawInput: { filePath: 'x', path: '/o', oldString: 'p', newString: 'q' } }),
    { name: 'Edit', input: { file_path: '/o', old_string: 'p', new_string: 'q' } });
  assert.deepEqual(toolOf({ kind: 'edit', rawInput: { path: '/c', old_string: 'p', new_string: 'q' } }),
    { name: 'Edit', input: { file_path: '/c', old_string: 'p', new_string: 'q' } });
  // Several diff blocks: MultiEdit.
  assert.deepEqual(toolOf({ kind: 'edit', content: [{ type: 'diff', path: '/m', oldText: 'a', newText: 'b' }, { type: 'diff', path: '/m', oldText: 'c', newText: 'd' }] }),
    { name: 'MultiEdit', input: { file_path: '/m', edits: [{ old_string: 'a', new_string: 'b' }, { old_string: 'c', new_string: 'd' }] } });
  // A diff block on a call with another kind still gives an edit.
  assert.equal(toolOf({ kind: 'other', content: [{ type: 'diff', path: '/z', oldText: 'a', newText: 'b' }] }).name, 'Edit');
});

for (const allow of [true, false]) {
  test(`the bridge asks for an action and ${allow ? 'runs' : 'stops'} it`, async () => {
    const dir = mkdtempSync(join(tmpdir(), 'acp-'));
    const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, MTTY_TRANSCRIPT_DIR: dir, MTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs') } });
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
    // The stream names the tool call that runs (the transcript has the call): mttyd shows no silence line while it runs.
    const marks = seen.filter(m => m.type === 'system' && /^tool_(started|ended)$/.test(m.subtype)).map(m => `${m.subtype}:${m.tool_use_id}`);
    assert.deepEqual(marks, ['tool_started:t1', 'tool_ended:t1']);
  });
}

test('acpErrorText adds the reason in data to a bare Internal error', () => {
  assert.equal(acpErrorText({ code: -32603, message: 'Internal error', data: { details: 'unknown_execution: send /discard x' } }), 'Internal error: unknown_execution: send /discard x');
  assert.equal(acpErrorText({ message: 'Bad', data: 'why' }), 'Bad: why');
  assert.equal(acpErrorText({ message: 'Authentication required' }), 'Authentication required');
  assert.equal(acpErrorText({ message: 'no key: x', data: { message: 'no key: x' } }), 'no key: x');
});

test('a prompt that the agent refuses shows the reason of the agent, not only Internal error (Hermes lost turn)', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'acp-'));
  const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, MTTY_TRANSCRIPT_DIR: dir, MTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs') } });
  const result = new Promise(res => createInterface({ input: p.stdout }).on('line', l => { const m = JSON.parse(l); if (m.type === 'result') res(m); }));
  p.stdin.write(JSON.stringify({ type: 'user', message: { role: 'user', content: [{ type: 'text', text: 'lost turn' }] } }) + '\n');
  const r = await result; p.kill();
  assert.equal(r.is_error, true);
  assert.match(r.result, /^Internal error: unknown_execution: .*\/discard abc/);
});

test('the bridge resumes a chat: it skips the replay, keeps the transcript and saves the model list', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'acp-'));
  writeFileSync(join(dir, 'old1.jsonl'), '{"type":"user","message":{"role":"user","content":"earlier"}}\n');
  const models = join(dir, 'models.json');
  const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, MTTY_TRANSCRIPT_DIR: dir, MTTY_AGY_RESUME: 'old1', MTTY_AGY_MODELS: models, MTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs') } });
  const init = await new Promise(res => createInterface({ input: p.stdout }).on('line', l => { const m = JSON.parse(l); if (m.subtype === 'init') res(m); }));
  p.kill();
  assert.equal(init.session_id, 'old1');
  assert.equal(readFileSync(join(dir, 'old1.jsonl'), 'utf8').trim().split('\n').length, 1, 'the replay is not written again');
  assert.deepEqual(JSON.parse(readFileSync(models, 'utf8')).map(m => m.id), ['m-low', 'm-high']);
});

test('the bridge resumes a chat with no transcript: it writes the replay; notes only writes nothing', async () => {
  for (const notesOnly of [false, true]) {
    const dir = mkdtempSync(join(tmpdir(), 'acp-'));
    const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, MTTY_TRANSCRIPT_DIR: dir, MTTY_AGY_RESUME: 'old2', MTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs'), ...(notesOnly ? { MTTY_AGY_NOTES_ONLY: '1' } : {}) } });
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

test('an Antigravity subagent: a running Task tab until agy writes the idle message, then a notice', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'acp-'));
  const home = mkdtempSync(join(tmpdir(), 'acp-home-'));
  const gen = id => join(home, '.gemini', 'antigravity-cli', 'brain', id, '.system_generated');
  const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, HOME: home, MTTY_TRANSCRIPT_DIR: dir, MTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs') } });
  const ended = new Promise(res => createInterface({ input: p.stdout }).on('line', l => { if (JSON.parse(l).type === 'result') res(); }));
  p.stdin.write(JSON.stringify({ type: 'user', message: { role: 'user', content: [{ type: 'text', text: 'use a subagent' }] } }) + '\n');
  await ended;
  const file = join(dir, 's1.jsonl');
  const lines = () => readFileSync(file, 'utf8').trim().split('\n').map(JSON.parse);
  const use = lines().find(l => l.message.content?.[0]?.type === 'tool_use').message.content[0];
  assert.deepEqual([use.name, use.input.description], ['Task', 'Counter']);
  assert.equal(lines().find(l => l.message.content?.[0]?.type === 'tool_result').message.content[0].content, 'Async agent launched: Counter');
  // agy writes the subagent and, when it ends, the idle message to the parent.
  mkdirSync(join(gen('s1'), 'subagents'), { recursive: true }); mkdirSync(join(gen('s1'), 'messages'), { recursive: true }); mkdirSync(join(gen('sub1'), 'messages'), { recursive: true });
  writeFileSync(join(gen('s1'), 'subagents', 'sub1.json'), JSON.stringify({ conversationId: 'sub1', subagentDescriptor: { role: 'Counter' }, state: 'SUBAGENT_STATE_ALIVE' }));
  writeFileSync(join(gen('sub1'), 'messages', 'm1.json'), JSON.stringify({ sender: 's1', sourceMetadata: { tool: { toolCall: { id: 'call_9' } } } }));
  writeFileSync(join(gen('s1'), 'messages', 'm2.json'), JSON.stringify({ sender: 'system', content: "Subagent sub1 has gone idle. This was the subagent's most recent response: 42 files" }));
  let notice;
  for (let i = 0; i < 50 && !notice; i++) { await new Promise(r => setTimeout(r, 100)); notice = lines().find(l => typeof l.message.content === 'string' && l.message.content.startsWith('<task-notification>')); }
  p.kill();
  assert.ok(lines().some(l => l.message.content?.[0]?.text === 'Sub done.'), 'the text between turns is in the transcript');
  assert.equal(notice?.message.content, '<task-notification><tool-use-id>call_9</tool-use-id><summary>Counter ended: 42 files</summary></task-notification>');
});

test('modes and thinking levels: pure maps', async () => {
  const { modesOf, acpMode, appMode, effortOption, effortValue } = await import('./acp-bridge.mjs');
  const m = modesOf({ modes: { currentModeId: 'default', availableModes: [{ id: 'default' }, { id: 'accept-edits' }, { id: 'plan' }] } });
  assert.deepEqual(m, { config: null, current: 'default', ids: ['default', 'accept-edits', 'plan'] });
  assert.equal(acpMode('acceptEdits', m), 'accept-edits');
  assert.equal(acpMode('manual', m), 'default');
  assert.equal(acpMode('auto', m), null, 'a mode the agent has not');
  assert.equal(acpMode('plan', null), null);
  assert.equal(appMode('accept-edits'), 'acceptEdits');
  assert.equal(appMode('something'), 'default');
  const c = modesOf({ configOptions: [{ id: 'mode', category: 'mode', type: 'select', currentValue: 'ask', options: [{ value: 'ask' }, { value: 'plan' }] }] });
  assert.deepEqual(c, { config: 'mode', current: 'ask', ids: ['ask', 'plan'] });
  assert.equal(modesOf({}), null);
  const e = effortOption([{ id: 'thought_level', category: 'thought_level', type: 'select', currentValue: 'high', options: [{ value: 'low' }, { value: 'medium' }, { value: 'high' }] }]);
  assert.deepEqual(e, { id: 'thought_level', current: 'high', values: ['low', 'medium', 'high'] });
  assert.equal(effortValue('medium', e), 'medium');
  assert.equal(effortValue('max', e), 'high');
  assert.equal(effortValue('minimal', e), 'low');
  assert.equal(effortValue('weird', e), null);
  assert.equal(effortValue('low', null), null);
  assert.equal(effortOption([]), null);
});

test('the bridge sets the mode and the thinking level of the agent, and follows a mode change of the agent', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'acp-'));
  const models = join(dir, 'models.json');
  const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, FAKE_ACP_MODES: '1', MTTY_TRANSCRIPT_DIR: dir, MTTY_AGY_MODELS: models, MTTY_AGY_MODE: 'plan', MTTY_AGY_EFFORT: 'low', MTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs') } });
  let err = '';
  p.stderr.on('data', d => { err += d; });
  const seen = [];
  const waitFor = f => new Promise(res => { const t = setInterval(() => { const m = seen.find(f); if (m) { clearInterval(t); res(m); } }, 20); });
  createInterface({ input: p.stdout }).on('line', l => seen.push(JSON.parse(l)));
  const init = await waitFor(m => m.subtype === 'init');
  // The start mode and level are set before the init: the init says them.
  assert.equal(init.permissionMode, 'plan');
  assert.equal(init.effort, 'low');
  assert.deepEqual(JSON.parse(readFileSync(models, 'utf8'))[0].efforts, ['low', 'medium', 'high']);
  const ctl = (subtype, extra) => p.stdin.write(JSON.stringify({ type: 'control_request', request_id: subtype, request: { subtype, ...extra } }) + '\n');
  ctl('set_permission_mode', { mode: 'acceptEdits' });
  const s1 = await waitFor(m => m.subtype === 'status' && m.permissionMode === 'acceptEdits');
  assert.equal(s1.effort, 'low');
  ctl('set_effort', { effort: 'max' });
  await waitFor(m => m.subtype === 'status' && m.effort === 'high');
  // Bypass is the bridge's own: the agent mode stays.
  ctl('set_permission_mode', { mode: 'bypassPermissions' });
  await waitFor(m => m.subtype === 'status' && m.permissionMode === 'bypassPermissions');
  ctl('set_permission_mode', { mode: 'manual' });
  await waitFor(m => m.subtype === 'status' && m.permissionMode === 'default' && seen.indexOf(m) > seen.findIndex(x => x.permissionMode === 'bypassPermissions'));
  // The agent leaves plan mode itself.
  ctl('set_permission_mode', { mode: 'plan' });
  await waitFor(m => m.subtype === 'status' && m.permissionMode === 'plan' && seen.indexOf(m) > 2);
  p.stdin.write(JSON.stringify({ type: 'user', message: { role: 'user', content: [{ type: 'text', text: 'leave plan' }] } }) + '\n');
  await waitFor(m => m.type === 'result');
  const last = seen.filter(m => m.subtype === 'status').at(-1);
  p.kill();
  assert.equal(last.permissionMode, 'default');
  const sets = err.split('\n').filter(l => l.startsWith('SET ')).map(l => JSON.parse(l.slice(4)));
  assert.deepEqual(sets.map(s => s.modeId ?? s.value), ['plan', 'low', 'accept-edits', 'high', 'default', 'plan']);
});

test('agyQuestions and answerText: the question form of ask_question', async () => {
  const { agyQuestions, answerText, toolOf } = await import('./acp-bridge.mjs');
  const call = { name: 'ask_question', title: 'Run ask_question', kind: 'other', rawInput: { questions: [{ is_multi_select: true, options: ['A', { label: 'B' }, '', 3], question: ' Pick? ' }, { question: '' }] } };
  const qs = agyQuestions(call);
  assert.deepEqual(qs, [{ question: 'Pick?', header: '', multiSelect: true, options: [{ label: 'A', description: '' }, { label: 'B', description: '' }] }]);
  assert.deepEqual(toolOf(call), { name: 'AskUserQuestion', input: { questions: qs } });
  assert.equal(agyQuestions({ name: 'ask_question', rawInput: {} }), null);
  assert.equal(agyQuestions({ name: 'run_command', rawInput: { questions: [{ question: 'x' }] } }), null);
  assert.equal(answerText(qs, { 'Pick?': ['A', 'B'] }), 'Pick? A, B');
  assert.equal(answerText(qs, {}), 'Pick? (no answer)');
});

for (const how of ['form', 'typed']) {
  test(`an Antigravity question opens the form after the turn, and a ${how} answer closes its card`, async () => {
    const dir = mkdtempSync(join(tmpdir(), 'acp-'));
    const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, MTTY_TRANSCRIPT_DIR: dir, MTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs') } });
    let err = '';
    p.stderr.on('data', d => { err += d; });
    const seen = [];
    createInterface({ input: p.stdout }).on('line', l => seen.push(JSON.parse(l)));
    const waitFor = f => new Promise(res => { const t = setInterval(() => { const m = seen.find(f); if (m) { clearInterval(t); res(m); } }, 20); });
    const user = text => p.stdin.write(JSON.stringify({ type: 'user', message: { role: 'user', content: [{ type: 'text', text }] } }) + '\n');
    user('ask me');
    const req = await waitFor(m => m.type === 'control_request');
    // The form comes after the result: a result clears the open cards of mttyd.
    assert.ok(seen.indexOf(req) > seen.findIndex(m => m.type === 'result'));
    assert.equal(req.request.tool_name, 'AskUserQuestion');
    assert.equal(req.request_id, 'ask-call_q');
    assert.deepEqual(req.request.input.questions[0].options.map(o => o.label), ['(Recommended) Red', 'Green']);
    if (how === 'form') {
      p.stdin.write(JSON.stringify({ type: 'control_response', response: { request_id: req.request_id, response: { behavior: 'allow', updatedInput: { questions: req.request.input.questions, answers: { 'Which color?': 'Green' } } } } }) + '\n');
    } else user('Which color? Blue, I type it');
    await waitFor(m => m.type === 'result' && seen.indexOf(m) > seen.indexOf(req));
    await new Promise(r => setTimeout(r, 100));
    p.kill();
    if (how === 'typed') assert.ok(seen.some(m => m.type === 'control_cancel_request' && m.request_id === 'ask-call_q'), 'the form closes');
    assert.match(err, how === 'form' ? /ANSWER .*Which color\? Green/ : /ANSWER .*I type it/);
    const lines = readFileSync(join(dir, 's1.jsonl'), 'utf8').trim().split('\n').map(JSON.parse);
    const use = lines.find(l => l.message.content?.[0]?.type === 'tool_use');
    assert.equal(use.message.content[0].name, 'AskUserQuestion');
    assert.equal(lines.filter(l => l.message.content?.[0]?.type === 'tool_use').length, 1, 'the late done update writes nothing');
    assert.equal(lines.filter(l => l.message.content?.[0]?.type === 'tool_result').length, 1);
    const res = lines.find(l => l.message.content?.[0]?.type === 'tool_result');
    assert.equal(res.message.content[0].tool_use_id, 'call_q', 'the card ends');
    assert.equal(res.message.content[0].content, how === 'form' ? 'Which color? Green' : 'Answered in the chat');
  });
}

test('an Antigravity plan in plan mode opens the plan card; Yes leaves plan mode and goes on', async () => {
  const { agyPlan } = await import('./acp-bridge.mjs');
  assert.equal(agyPlan({ rawInput: { ArtifactMetadata: { RequestFeedback: true }, Content: '# P' } }), '# P');
  assert.equal(agyPlan({ rawInput: { ArtifactMetadata: { RequestFeedback: false }, Content: '# P' } }), null);
  assert.equal(agyPlan({ rawInput: { Content: '# P' } }), null);
  for (const mode of ['plan', 'manual']) {
    const dir = mkdtempSync(join(tmpdir(), 'acp-'));
    const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, FAKE_ACP_MODES: '1', MTTY_AGY_MODE: mode, MTTY_TRANSCRIPT_DIR: dir, MTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs') } });
    let err = '';
    p.stderr.on('data', d => { err += d; });
    const seen = [];
    createInterface({ input: p.stdout }).on('line', l => seen.push(JSON.parse(l)));
    const waitFor = f => new Promise(res => { const t = setInterval(() => { const m = seen.find(f); if (m) { clearInterval(t); res(m); } }, 20); });
    await waitFor(m => m.subtype === 'init');
    p.stdin.write(JSON.stringify({ type: 'user', message: { role: 'user', content: [{ type: 'text', text: 'make a plan' }] } }) + '\n');
    await waitFor(m => m.type === 'result');
    await new Promise(r => setTimeout(r, 150));
    const req = seen.find(m => m.type === 'control_request');
    if (mode !== 'plan') { p.kill(); assert.equal(req, undefined, 'no plan card outside plan mode'); continue; }
    assert.equal(req.request.tool_name, 'ExitPlanMode');
    assert.equal(req.request.input.plan, '# Plan\n\nCreate hello.txt.');
    p.stdin.write(JSON.stringify({ type: 'control_response', response: { request_id: req.request_id, response: { behavior: 'allow', updatedInput: req.request.input } } }) + '\n');
    await waitFor(m => m.type === 'result' && seen.indexOf(m) > seen.indexOf(req));
    p.kill();
    assert.match(err, /SET .*"modeId":"default"/);
    assert.match(err, /APPROVED .*I approve the plan/);
    assert.equal(seen.filter(m => m.subtype === 'status').at(-1).permissionMode, 'default');
  }
});

test('windowsOf and grokContextUsed: the window and the context of Grok', async () => {
  const { windowsOf, grokContextUsed } = await import('./acp-bridge.mjs');
  assert.deepEqual(windowsOf([{ modelId: 'grok-4.7', _meta: { totalContextTokens: 256000 } }, { modelId: 'x' }]), { 'grok-4.7': 256000 });
  assert.equal(grokContextUsed({ sessionUpdate: 'response_completed', usage: { input_tokens: 184, output_tokens: 59, cache_read_input_tokens: 18688, cache_creation_input_tokens: 0 } }), 18872);
  assert.equal(grokContextUsed({ sessionUpdate: 'turn_completed' }), null);
});

for (const grok of [false, true]) test(`a client terminal${grok ? ' that the tool call does not name (Grok)' : ''}: the bridge runs the command, sends its output live and makes it the result`, async () => {
  assert.equal(keepTail('abcdef', 3), 'def');
  assert.equal(keepTail('aé', 2), 'é');
  const dir = mkdtempSync(join(tmpdir(), 'acp-'));
  const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, MTTY_TRANSCRIPT_DIR: dir, MTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs'), ...(grok ? { FAKE_ACP_GROK: '1' } : {}) } });
  let err = ''; p.stderr.on('data', d => { err += d; });
  const seen = [];
  await new Promise(res => createInterface({ input: p.stdout }).on('line', l => { const m = JSON.parse(l); seen.push(m); if (m.subtype === 'init') res(); }));
  p.stdin.write(JSON.stringify({ type: 'user', message: { role: 'user', content: [{ type: 'text', text: 'run it in a terminal' }] } }) + '\n');
  await new Promise(res => { const t = setInterval(() => { if (seen.filter(m => m.type === 'result').length >= 1 && seen.some(m => m.type === 'tool_progress' && m.done)) { clearInterval(t); res(); } }, 50); });
  await new Promise(r => setTimeout(r, 300));
  p.kill();
  const live = seen.filter(m => m.type === 'tool_progress' && !m.done);
  // The end of the live output comes after the last live line, so no stale output stays on the card.
  assert.ok(seen.findLastIndex(m => m.type === 'tool_progress' && m.done) > seen.findLastIndex(m => m.type === 'tool_progress' && !m.done));
  assert.ok(live.some(m => m.tool_use_id === 'tt' && m.output.includes('one')), 'the first line shows while the command runs');
  assert.match(err, /EXIT \{"exitCode":0,"signal":null\}/);
  assert.match(err, /OUTPUT \{"output":"one\\ntwo\\n","truncated":false/);
  const lines = readFileSync(join(dir, 's1.jsonl'), 'utf8').trim().split('\n').map(JSON.parse);
  const result = lines.find(l => l.message.content?.[0]?.type === 'tool_result');
  assert.equal(result.message.content[0].content, 'one\ntwo');
});

test('acpMcpServers: a Claude-style MCP config becomes ACP stdio servers', () => {
  assert.deepEqual(acpMcpServers({ mcpServers: { browser: { command: 'mtty-browser', args: ['mcp'] }, bad: {}, k: { command: '/x', env: { A: 1 } } } }, c => `/bin/${c}`),
    [{ name: 'browser', command: '/bin/mtty-browser', args: ['mcp'], env: [] }, { name: 'k', command: '/bin//x', args: [], env: [{ name: 'A', value: '1' }] }]);
  assert.deepEqual(acpMcpServers(null), []);
});

test('/new closes the old session where the agent has session/close', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'acp-'));
  const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, MTTY_TRANSCRIPT_DIR: dir, MTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs') } });
  let err = ''; p.stderr.on('data', d => { err += d; });
  const seen = [];
  await new Promise(res => createInterface({ input: p.stdout }).on('line', l => { const m = JSON.parse(l); seen.push(m); if (m.subtype === 'init') res(); }));
  p.stdin.write(JSON.stringify({ type: 'control_request', request_id: 'n1', request: { subtype: 'slash', command: 'new', args: '' } }) + '\n');
  await new Promise(res => { const t = setInterval(() => { if (seen.some(m => m.type === 'result')) { clearInterval(t); res(); } }, 50); });
  p.kill();
  assert.match(err, /CLOSE s1/);
});

test('an ACP plan becomes one TodoWrite card for the turn, updated in place', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'acp-'));
  const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, MTTY_TRANSCRIPT_DIR: dir, MTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs') } });
  const seen = [];
  await new Promise(res => createInterface({ input: p.stdout }).on('line', l => { const m = JSON.parse(l); seen.push(m); if (m.subtype === 'init') res(); }));
  p.stdin.write(JSON.stringify({ type: 'user', message: { role: 'user', content: [{ type: 'text', text: 'plan it' }] } }) + '\n');
  await new Promise(res => { const t = setInterval(() => { if (seen.some(m => m.type === 'result')) { clearInterval(t); res(); } }, 50); });
  p.kill();
  const lines = readFileSync(join(dir, 's1.jsonl'), 'utf8').trim().split('\n').map(JSON.parse);
  const uses = lines.flatMap(l => (Array.isArray(l.message.content) ? l.message.content : [])).filter(c => c.type === 'tool_use');
  assert.equal(uses.length, 2);
  assert.equal(uses[0].id, uses[1].id);
  assert.equal(uses[0].name, 'TodoWrite');
  assert.deepEqual(uses[1].input.todos, [{ content: 'A', status: 'completed' }, { content: 'B', status: 'pending' }]);
  assert.equal(lines.filter(l => l.message.content?.[0]?.type === 'tool_result').length, 1);
});

test('promptOf: an attached file gives its text to an agent with embeddedContext, else a link', async () => {
  const { promptOf } = await import('./acp-bridge.mjs');
  const files = { '/p/a.txt': 'hello', '/p/bin.dat': null };
  const read = p => (p in files ? files[p] : undefined);
  const content = [{ type: 'text', text: 'see @/p/a.txt and @/p/bin.dat and @/p/none and mail@x.y' }];
  assert.deepEqual(promptOf(content, { embeddedContext: true }, undefined, read).slice(1), [
    { type: 'resource', resource: { uri: 'file:///p/a.txt', mimeType: 'text/plain', text: 'hello' } },
    { type: 'resource_link', uri: 'file:///p/bin.dat', name: 'bin.dat' },
  ]);
  assert.deepEqual(promptOf(content, {}, undefined, read).slice(1).map(b => b.type), ['resource_link', 'resource_link']);
});

test('sign-in over ACP: the bridge tries the methods, shows the page link, then starts the session', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'acp-'));
  const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, FAKE_ACP_AUTH: '1', MTTY_TRANSCRIPT_DIR: dir, MTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs') } });
  let err = ''; p.stderr.on('data', d => { err += d; });
  const seen = [];
  await new Promise((res, rej) => { setTimeout(() => rej(new Error('no init')), 8000); createInterface({ input: p.stdout }).on('line', l => { const m = JSON.parse(l); seen.push(m); if (m.subtype === 'init') res(); }); });
  p.kill();
  assert.deepEqual([...err.matchAll(/AUTH (\w+)/g)].map(x => x[1]), ['cached', 'web'], 'the terminal method is skipped');
  const link = seen.find(m => m.subtype === 'auth' && m.url === 'https://example.com/login?code=1');
  assert.ok(link, 'the chat shows the link of the page');
  assert.ok(seen.indexOf(link) < seen.findIndex(m => m.subtype === 'init'));
});

test('/add-dir: the next session carries additionalDirectories; a chat with a turn loads the same session again', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'acp-'));
  const extra = mkdtempSync(join(tmpdir(), 'acp-extra-'));
  const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, FAKE_ACP_DIRS: '1', MTTY_TRANSCRIPT_DIR: dir, MTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs') } });
  let err = ''; p.stderr.on('data', d => { err += d; });
  const seen = [];
  const waitFor = f => new Promise(res => { const t = setInterval(() => { if (f()) { clearInterval(t); res(); } }, 30); });
  createInterface({ input: p.stdout }).on('line', l => seen.push(JSON.parse(l)));
  await waitFor(() => seen.some(m => m.subtype === 'init'));
  const slash = (command, args) => p.stdin.write(JSON.stringify({ type: 'control_request', request_id: 'a' + Math.random(), request: { subtype: 'slash', command, args } }) + '\n');
  slash('add-dir', join(extra, 'missing'));
  await waitFor(() => seen.some(m => m.type === 'result'));
  assert.ok(!err.includes('NEW ["'), 'a missing folder is not added');
  slash('add-dir', extra); // no turn yet: a new session
  await waitFor(() => err.includes('NEW ["'));
  assert.ok(err.includes(`NEW ${JSON.stringify([extra])}`), err);
  p.stdin.write(JSON.stringify({ type: 'user', message: { role: 'user', content: [{ type: 'text', text: 'plan it' }] } }) + '\n');
  await waitFor(() => seen.filter(m => m.type === 'result').length >= 3 && seen.some(x => x.type === 'assistant'));
  await new Promise(r => setTimeout(r, 200)); // busy ends right after the result
  const extra2 = mkdtempSync(join(tmpdir(), 'acp-extra-'));
  slash('add-dir', extra2); // a turn is done: session/load with both folders
  await waitFor(() => err.includes('LOAD'));
  p.kill();
  assert.ok(err.includes(`LOAD ${JSON.stringify([extra, extra2])}`), err);
});

test('session_info_update: the title of the agent goes into the transcript as an ai-title line', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'acp-'));
  const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, MTTY_TRANSCRIPT_DIR: dir, MTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs') } });
  const seen = [];
  createInterface({ input: p.stdout }).on('line', l => seen.push(JSON.parse(l)));
  const waitFor = f => new Promise(res => { const t = setInterval(() => { if (f()) { clearInterval(t); res(); } }, 30); });
  await waitFor(() => seen.some(m => m.subtype === 'init'));
  p.stdin.write(JSON.stringify({ type: 'user', message: { role: 'user', content: [{ type: 'text', text: 'name it' }] } }) + '\n');
  await waitFor(() => seen.some(m => m.type === 'result'));
  p.kill();
  const lines = readFileSync(join(dir, 's1.jsonl'), 'utf8').trim().split('\n').map(JSON.parse);
  assert.equal(lines.find(l => l.type === 'ai-title')?.aiTitle, 'A fine name');
});

test('isPlanToggle: the calls that only enter or leave plan mode (Grok) get no card', () => {
  assert.ok(isPlanToggle({ title: 'Plan: Enter', rawInput: { variant: 'EnterPlanMode' } }));
  assert.ok(isPlanToggle({ title: 'Plan: Exit', rawInput: { variant: 'ExitPlanMode' } }));
  assert.ok(isPlanToggle({ title: 'Plan mode entered' }));
  assert.ok(!isPlanToggle({ title: 'Run echo', rawInput: { command: 'echo' } }));
});

test('the phone goes over HTTP only to an agent that takes HTTP MCP servers', async () => {
  const { withHttpPhone } = await import('./acp-bridge.mjs');
  const list = [{ name: 'phone', command: '/usr/local/bin/mtty-api', args: ['mcp'], env: [] }, { name: 'browser', command: 'b', args: [], env: [] }];
  const phone = { url: 'http://127.0.0.1:8767/mcp', headers: { 'X-Mtty-Token': 't', 'X-Mtty-Session': 's' } };
  assert.deepEqual(withHttpPhone(list, false, phone), list);
  assert.deepEqual(withHttpPhone(list, true, null), list);
  assert.deepEqual(withHttpPhone(list, true, phone)[0], { type: 'http', name: 'phone', url: phone.url, headers: [{ name: 'X-Mtty-Token', value: 't' }, { name: 'X-Mtty-Session', value: 's' }] });
  assert.equal(withHttpPhone(list, true, phone)[1], list[1]);
});

test('an Antigravity command that goes on as a background task is a background shell card (Bash run_in_background)', async () => {
  const { bgTask, toolStep } = await import('./acp-bridge.mjs');
  const out = 'Tool is running as a background task with task id: c1/task-353\nTask Description: gradle\nTask logs are available at: file:///root/.gemini/x/tasks/task-353.log\nLog output:\nhi';
  const first = toolStep(undefined, { toolCallId: 't1', name: 'run_command', kind: 'execute', status: 'in_progress', rawInput: { CommandLine: 'gradle build', toolSummary: 'Build', WaitMsBeforeAsync: 10000 } });
  assert.deepEqual(first.use, { name: 'Bash', input: { command: 'gradle build', description: 'Build' } });
  const done = toolStep(first.call, { toolCallId: 't1', status: 'completed', rawOutput: { output: out } });
  assert.deepEqual(bgTask(done.call), { id: 'c1/task-353', log: '/root/.gemini/x/tasks/task-353.log' });
  assert.equal(done.use.input.run_in_background, true); // the tool_use is written again with the flag
  assert.equal(resultText(done.call), 'Command running in background with ID: c1/task-353. Output is being written to: /root/.gemini/x/tasks/task-353.log');
  assert.equal(bgTask({ kind: 'execute', rawOutput: { output: 'Command exited with code 0.\n\nCommand output:\nhi' } }), null);
});

test('Antigravity schedule is a scheduled job card with its next run; manage_task is BashOutput or KillShell', async () => {
  const { agyJob, toolStep } = await import('./acp-bridge.mjs');
  const now = 1_000_000;
  const s = toolStep(undefined, { toolCallId: 's1', name: 'schedule', kind: 'other', status: 'in_progress', rawInput: { DurationSeconds: 180, Prompt: 'check it' } }, now);
  assert.deepEqual(s.use, { name: 'CronCreate', input: { prompt: 'check it', recurring: false, after: '3 min', next: String(now + 180_000) } });
  const done = toolStep(s.call, { toolCallId: 's1', status: 'completed', rawOutput: { output: 'Tool is running as a background task with task id: c1/task-263\nTask Description: Timer: 3m' } }, now + 5);
  assert.deepEqual(agyJob(done.call), { id: 'task263', next: now + 180_000, after: '3 min' });
  assert.equal(resultText(done.call), 'Scheduled one-shot job task263 (After 3 min)');
  const rec = toolStep(undefined, { toolCallId: 's2', name: 'schedule', kind: 'other', status: 'completed', rawInput: { CronExpression: '*/5 * * * *', Prompt: 'poll it' }, rawOutput: { output: 'Tool is running as a background task with task id: c1/task-264\nTask Description: Cron' } }, now);
  assert.deepEqual(rec.use, { name: 'CronCreate', input: { prompt: 'poll it', cron: '*/5 * * * *', recurring: true } });
  assert.deepEqual(agyJob(rec.call), { id: 'task264', next: 0, cron: '*/5 * * * *' });
  assert.equal(resultText(rec.call), 'Scheduled recurring job task264 (*/5 * * * *)');
  assert.deepEqual(toolOf({ name: 'manage_task', kind: 'other', rawInput: { Action: 'status', TaskId: 'c1/task-353' } }), { name: 'BashOutput', input: { bash_id: 'c1/task-353' } });
  assert.deepEqual(toolOf({ name: 'manage_task', kind: 'other', rawInput: { Action: 'kill', TaskId: 'c1/task-353' } }), { name: 'KillShell', input: { shell_id: 'c1/task-353' } });
});

test('Antigravity recurring schedule emits cron_scheduled once:false and manage_task kill / force-stop emits cron_cancelled', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'acp-'));
  const home = mkdtempSync(join(tmpdir(), 'acp-home-'));
  const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, HOME: home, MTTY_TRANSCRIPT_DIR: dir, MTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs') } });
  const seen = [];
  createInterface({ input: p.stdout }).on('line', l => seen.push(JSON.parse(l)));
  const waitFor = f => new Promise(res => { const t = setInterval(() => { const m = seen.find(f); if (m) { clearInterval(t); res(m); } }, 20); });
  const user = text => p.stdin.write(JSON.stringify({ type: 'user', message: { role: 'user', content: [{ type: 'text', text }] } }) + '\n');
  await waitFor(m => m.subtype === 'init');
  user('schedule recurring');
  const sched = await waitFor(m => m.subtype === 'cron_scheduled');
  assert.deepEqual([sched.id, sched.task_id, sched.once], ['task264', 'c1/task-264', false]);
  user('kill task');
  const cancelled = await waitFor(m => m.subtype === 'cron_cancelled' && m.id === 'task264');
  assert.ok(cancelled);
  // Also verify Stop force-cancel notice clears a running recurring cron via watchTasks()
  user('schedule recurring');
  await waitFor(m => m.subtype === 'cron_scheduled' && seen.indexOf(m) > seen.indexOf(cancelled));
  const msgDir = join(home, '.gemini', 'antigravity-cli', 'brain', 's1', '.system_generated', 'messages');
  mkdirSync(msgDir, { recursive: true });
  writeFileSync(join(msgDir, 'stop.json'), JSON.stringify({ sender: 'system', content: '[Notice] All your subagents and background tasks have been stopped due to user force cancellation.' }));
  const forceCancelled = await waitFor(m => m.subtype === 'cron_cancelled' && seen.indexOf(m) > seen.indexOf(cancelled));
  p.kill();
  assert.equal(forceCancelled.id, 'task264');
});

test('Antigravity mid-turn steering flushes buffered text, logs second user message, and emits one final result', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'acp-'));
  // Name the command with "agy" in path via symlink/wrapper? agentName() checks /hermes|cursor|grok|dsh/, else Antigravity!
  const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, MTTY_TRANSCRIPT_DIR: dir, MTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs') } });
  const seen = [];
  createInterface({ input: p.stdout }).on('line', l => seen.push(JSON.parse(l)));
  const waitFor = f => new Promise(res => { const t = setInterval(() => { const m = seen.find(f); if (m) { clearInterval(t); res(m); } }, 20); });
  const user = text => p.stdin.write(JSON.stringify({ type: 'user', message: { role: 'user', content: [{ type: 'text', text }] } }) + '\n');
  await waitFor(m => m.subtype === 'init');
  user('slow turn');
  await waitFor(m => m.type === 'stream_event' && m.event?.delta?.text === 'first');
  user('steer me');
  await waitFor(m => m.type === 'result');
  await new Promise(r => setTimeout(r, 80));
  p.kill();
  assert.equal(seen.filter(m => m.type === 'result').length, 1);
  const lines = readFileSync(join(dir, 's1.jsonl'), 'utf8').trim().split('\n').map(JSON.parse);
  const summary = lines.map(l => (typeof l.message.content === 'string' ? l.message.content : l.message.content[0]?.text));
  assert.deepEqual(summary, ['slow turn', 'first', 'steer me', 'steered']);
});

test('tailBuffer keeps the newest bytes without joining the whole output for each chunk', () => {
  const t = tailBuffer(10);
  for (let i = 0; i < 1000; i++) t.push(`${i % 10}`);
  assert.equal(t.text(), '0123456789');
  assert.equal(t.truncated, true);
  assert.equal(t.text(4), '6789');
  const big = tailBuffer(5);
  big.push('abcdefghij');
  assert.equal(big.text(), 'fghij', 'a chunk over the limit keeps its end');
  const u = tailBuffer(100);
  const euro = Buffer.from('€'); // 3 bytes, split over two chunks
  u.push(euro.subarray(0, 1)); u.push(Buffer.concat([euro.subarray(1), Buffer.from('x')]));
  assert.equal(u.text(), '€x', 'a character split over two chunks is whole');
  assert.equal(u.truncated, false);
  assert.equal(tailBuffer(4).text(), '');
  const cut = tailBuffer(4); cut.push('a€'); // 4 bytes: a + 3
  assert.equal(cut.text(2), '', 'a cut inside a character drops the half character');
});

test('the sign-in opener writes the link to the file of its env var; its text names no path', () => {
  const dir = mkdtempSync(join(tmpdir(), 'acp-open-'));
  const script = join(dir, 'xdg-open');
  writeFileSync(script, OPENER_SCRIPT, { mode: 0o755 });
  const file = join(dir, "it's url");
  execFileSync(script, ['https://example.com/a?b=1&c=2'], { env: { ...process.env, MTTY_AUTH_URL_FILE: file } });
  execFileSync(script, ['https://example.com/two'], { env: { ...process.env, MTTY_AUTH_URL_FILE: file } });
  assert.deepEqual(readFileSync(file, 'utf8').trim().split('\n'), ['https://example.com/a?b=1&c=2', 'https://example.com/two']);
  assert.doesNotMatch(OPENER_SCRIPT, /\/tmp|mtty-acp-auth/);
});

test('agentSpawn: the row of the agent gives the program, its arguments, key files and env; MTTY_AGY_ARGS splits like a shell', () => {
  const home = '/h';
  const files = { '/h/.config/mtty/omp.env': "GEMINI_API_KEY='k1'\n", '/h/.config/mtty/opencode.env': 'OPENCODE_API_KEY=k2\n' };
  const io = (have = []) => ({ exists: f => have.includes(f), read: f => { if (!(f in files)) throw new Error('no'); return files[f]; }, node: '/node' });
  const base = { HOME: home, PATH: '/usr/bin' };
  const grok = agentSpawn('grok', base, io());
  assert.deepEqual([grok.command, grok.args], ['grok', ['agent', 'stdio']]);
  assert.equal(grok.env.GEMINI_API_KEY, 'k1');
  assert.equal(grok.env.OPENCODE_API_KEY, 'k2');
  assert.equal(grok.env.PATH, '/h/.local/bin:/usr/bin');
  const agy = agentSpawn('antigravity', base, io(['/h/.config/mtty/agy.sh']));
  assert.deepEqual([agy.command, agy.args, agy.env.MTTY_AGY_TRUST], ['sh', ['/h/.config/mtty/agy.sh', 'acp'], '1']);
  assert.deepEqual(agentSpawn('antigravity', base, io()).command, 'agy', 'no script: the program');
  const main = '/h/.local/lib/node_modules/@agentclientprotocol/codex-acp/dist/index.js';
  const codex = agentSpawn('codex', base, io([main]));
  assert.deepEqual([codex.command, codex.args], ['/node', [main]], 'codex-acp runs through node, no npx');
  assert.equal(codex.env.CODEX_PATH, '/h/.local/bin/codex');
  assert.equal(codex.env.INITIAL_AGENT_MODE, 'agent-full-access');
  assert.equal(codex.env.GEMINI_API_KEY, undefined, 'Codex loads no key file');
  const oc = agentSpawn('opencode', base, io());
  assert.deepEqual([oc.command, oc.args, oc.env.PATH], ['opencode', ['acp'], '/h/.opencode/bin:/h/.local/bin:/usr/bin']);
  assert.equal(agentSpawn('deepseek', base, io()).env.DSH_PERMISSION_MODE, 'danger-full-access');
  const own = agentSpawn('hermes', { ...base, MTTY_AGY_COMMAND: '/x/fake.mjs', MTTY_AGY_ARGS: `acp --name "two words" 'it''s' a\\ b` }, io());
  assert.deepEqual([own.command, own.args], ['/node', ['/x/fake.mjs', 'acp', '--name', 'two words', 'its', 'a b']]);
  assert.deepEqual(agentSpawn('cursor', { ...base, MTTY_AGY_ARGS: '' }, io()).args, [], 'an empty MTTY_AGY_ARGS is no arguments');
  assert.equal(agentSpawn('nobody', base, io()).command, 'agy', 'an unknown kind is Antigravity');
});

test('plan mode as a config option (Codex collaboration_mode) and the mode names of a row (OpenCode build)', () => {
  const opts = [{ id: 'collaboration_mode', category: 'collaboration_mode', type: 'select', currentValue: 'default', options: [{ value: 'default' }, { value: 'plan' }] }];
  assert.deepEqual(planOptionOf(opts, 'collaboration_mode'), { id: 'collaboration_mode', current: 'default', values: ['default', 'plan'] });
  assert.equal(planOptionOf(opts, undefined), null);
  assert.equal(planOptionOf([{ ...opts[0], options: [{ value: 'default' }] }], 'collaboration_mode'), null);
  const oc = modesOf({ configOptions: [{ id: 'mode', category: 'mode', type: 'select', currentValue: 'build', options: [{ value: 'build' }, { value: 'plan' }] }] });
  const alias = { default: 'build', manual: 'build' };
  assert.equal(rowMode('default', oc, alias), 'build');
  assert.equal(rowMode('manual', oc, alias), 'build');
  assert.equal(rowMode('plan', oc, alias), 'plan');
  assert.equal(rowMode('auto', oc, alias), null);
});

test('/model with a flattened id keeps the base model that setModel picked (it does not write the whole id back)', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'acp-'));
  const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, MTTY_TRANSCRIPT_DIR: dir, MTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs'), MTTY_AGY_RESUME: 'old1' } });
  const seen = [];
  await new Promise(res => createInterface({ input: p.stdout }).on('line', l => { const m = JSON.parse(l); seen.push(m); if (m.subtype === 'init') res(); }));
  p.stdin.write(JSON.stringify({ type: 'control_request', request_id: 'm1', request: { subtype: 'slash', command: 'model', args: 'm-high-high' } }) + '\n');
  await new Promise(res => { const t = setInterval(() => { if (seen.some(m => m.type === 'result')) { clearInterval(t); res(); } }, 50); });
  p.kill();
  assert.equal(seen.filter(m => m.subtype === 'status').at(-1).model, 'm-high');
  assert.match(readFileSync(join(dir, 'old1.jsonl'), 'utf8'), /Model: m-high"/);
});
