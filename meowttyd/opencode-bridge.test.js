// Run: node --test meowttyd/opencode-bridge.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { agentCall, formAnswer, formQuestions, permissionDecision, permissionRequest, usageMessage, SLASH } from './opencode-bridge.mjs';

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

test('agentOfMode and modeOfAgent: plan mode is the plan agent of OpenCode', async () => {
  const { agentOfMode, modeOfAgent } = await import('./opencode-bridge.mjs');
  assert.equal(agentOfMode('plan'), 'plan');
  for (const m of ['manual', 'acceptEdits', 'auto', 'bypassPermissions', undefined]) assert.equal(agentOfMode(m), 'build');
  assert.equal(modeOfAgent('plan'), 'plan');
  assert.equal(modeOfAgent('build'), 'default');
  assert.equal(modeOfAgent('my-agent'), 'default');
});
