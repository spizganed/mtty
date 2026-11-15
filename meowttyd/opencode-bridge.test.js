// Run: node --test meowttyd/opencode-bridge.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { agentCall, eventLines, formAnswer, formQuestions, messageLines, permissionDecision, permissionRequest, toolUse, usageMessage, SLASH } from './opencode-bridge.mjs';

test('opencode bridge: tool names and inputs follow the Claude format', () => {
  assert.deepEqual(toolUse('shell', { command: 'ls' }), { name: 'Bash', input: { command: 'ls' } });
  assert.deepEqual(toolUse('read', { path: '/a' }), { name: 'Read', input: { file_path: '/a' } });
  assert.equal(toolUse('edit', { path: '/a', oldString: 'x', newString: 'y' }).input.new_string, 'y');
  assert.equal(toolUse('lsp').name, 'lsp'); // an unknown tool keeps its real name (tools.js)
});

test('opencode bridge: a tool call is a tool_use, its end a tool_result, a question has no line', () => {
  const tools = new Map();
  eventLines({ type: 'session.tool.input.started', data: { id: 't1', name: 'shell' } }, tools);
  const use = eventLines({ type: 'session.tool.called', data: { id: 't1', input: { command: 'ls' } } }, tools)[0].message.content[0];
  assert.deepEqual([use.id, use.name, use.input.command], ['t1', 'Bash', 'ls']);
  const res = eventLines({ type: 'session.tool.success', data: { id: 't1', content: [{ type: 'text', text: 'out' }] } }, tools)[0].message.content[0];
  assert.deepEqual([res.tool_use_id, res.content, res.is_error], ['t1', 'out', false]);
  const bad = eventLines({ type: 'session.tool.failed', data: { id: 't1', error: { message: 'no' } } }, tools)[0].message.content[0];
  assert.deepEqual([bad.content, bad.is_error], ['no', true]);
  eventLines({ type: 'session.tool.input.started', data: { id: 'q', name: 'question' } }, tools);
  assert.deepEqual(eventLines({ type: 'session.tool.called', data: { id: 'q', input: {} } }, tools), []);
  assert.deepEqual(eventLines({ type: 'session.tool.success', data: { id: 'q', content: [] } }, tools), []);
});

test('opencode bridge: text and reasoning keep their text, an empty one has no line', () => {
  const t = eventLines({ type: 'session.text.ended', data: { assistantMessageID: 'm', ordinal: 0, text: 'Hi' } }, new Map())[0];
  assert.equal(t.message.content[0].text, 'Hi');
  assert.deepEqual(eventLines({ type: 'session.text.ended', data: { assistantMessageID: 'm', ordinal: 0, text: ' ' } }, new Map()), []);
  assert.equal(eventLines({ type: 'session.reasoning.ended', data: { assistantMessageID: 'm', ordinal: 1, text: 'plan' } }, new Map())[0].message.content[0].thinking, 'plan');
  assert.deepEqual(eventLines({ type: 'session.reasoning.ended', data: { assistantMessageID: 'm', ordinal: 1, text: '' } }, new Map()), []);
});

test('opencode bridge: the messages of an earlier session become transcript lines', () => {
  const lines = messageLines([
    { id: 'u', type: 'user', payload: { text: 'yo' } },
    { id: 'a', type: 'assistant', content: [{ type: 'text', text: 'hey' }, { type: 'reasoning' }] },
    { id: 'i', type: 'idle' },
  ]);
  assert.deepEqual(lines.map(l => [l.type, l.message.content]), [['user', 'yo'], ['assistant', [{ type: 'text', text: 'hey' }]]]);
});

test('opencode bridge: permissions', () => {
  assert.deepEqual(permissionRequest({ action: 'shell', resources: ['rm -rf x'], message: 'why' }).input, { command: 'rm -rf x', description: 'why' });
  assert.equal(permissionRequest({ action: 'edit', resources: ['/a'] }).tool_name, 'Edit');
  assert.equal(permissionRequest({ action: 'network', resources: ['x.dev'] }).tool_name, 'Permissions');
  assert.deepEqual(permissionDecision({ behavior: 'allow' }), { decision: 'once' });
  assert.deepEqual(permissionDecision({ behavior: 'allow', updatedPermissions: [{}] }), { decision: 'always' });
  assert.deepEqual(permissionDecision({ behavior: 'deny' }), { decision: 'reject' });
});

test('opencode bridge: a form becomes questions, the answer goes back by key and value', () => {
  const form = { id: 'f', fields: [
    { key: 'q0', title: 'Color', description: 'Which color?', type: 'string', options: [{ value: 'red', label: 'Red', description: 'r' }, { value: 'blue', label: 'Blue' }] },
    { key: 'q1', title: 'Pets', type: 'multiselect', options: [{ value: 'cat', label: 'Cat' }, { value: 'dog', label: 'Dog' }] },
  ] };
  const q = formQuestions(form);
  assert.deepEqual([q[0].question, q[0].header, q[0].multiSelect, q[0].options[0].label], ['Which color?', 'Color', false, 'Red']);
  assert.equal(q[1].multiSelect, true);
  assert.deepEqual(formAnswer(form, { 'Which color?': 'Blue', Pets: ['Cat', 'Dog'] }), { q0: 'blue', q1: ['cat', 'dog'] });
  assert.deepEqual(formAnswer(form, { 'Which color?': 'Free text' }), { q0: 'Free text' });
});

test('opencode bridge: usage and commands', () => {
  assert.deepEqual(usageMessage({ input: 5, output: 2, cache: { read: 7, write: 1 } }).message.usage, { input_tokens: 5, cache_read_input_tokens: 7, cache_creation_input_tokens: 1, output_tokens: 2 });
  assert.ok(SLASH.some(c => c.name === 'new'));
});

test('opencode bridge: a slash name of a command or a skill of OpenCode is found, any other text is not', () => {
  const known = new Map([['review', { kind: 'command', id: 'review' }], ['pdf', { kind: 'skill', id: 'sk_pdf' }]]);
  assert.deepEqual(agentCall('/review main', known), { kind: 'command', name: 'review', id: 'review', args: 'main' });
  assert.deepEqual(agentCall('/pdf', known), { kind: 'skill', name: 'pdf', id: 'sk_pdf', args: '' });
  assert.equal(agentCall('/unknown x', known), null);
  assert.equal(agentCall('review', known), null);
});
