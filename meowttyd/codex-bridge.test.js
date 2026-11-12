// Run: node --test meowttyd/codex-bridge.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { approvalAnswer, approvalRequest, itemLines, rateLimitEvent, skillCall, SLASH } from './codex-bridge.mjs';

test('codex bridge: a command becomes a tool_use at the start and a tool_result at the end', () => {
  const item = { type: 'commandExecution', id: 'e1', command: "/bin/bash -lc 'ls'", commandActions: [{ type: 'unknown', command: 'ls' }], status: 'completed', exitCode: 1, aggregatedOutput: 'boom' };
  const start = itemLines(item, 'started')[0];
  assert.deepEqual(start.message.content[0], { type: 'tool_use', id: 'e1', name: 'Bash', input: { command: 'ls' } });
  const end = itemLines(item, 'completed')[0].message.content[0];
  assert.deepEqual([end.tool_use_id, end.content, end.is_error], ['e1', 'boom', true]);
});

test('codex bridge: messages and reasoning keep their text, an empty one has no line', () => {
  assert.equal(itemLines({ type: 'agentMessage', id: 'a', text: 'Hi' }, 'completed')[0].message.content[0].text, 'Hi');
  assert.deepEqual(itemLines({ type: 'agentMessage', id: 'a', text: '  ' }, 'completed'), []);
  assert.equal(itemLines({ type: 'userMessage', id: 'u', content: [{ type: 'text', text: 'yo' }] }, 'completed')[0].message.content, 'yo');
  assert.equal(itemLines({ type: 'reasoning', id: 'r', summary: ['plan'] }, 'completed')[0].message.content[0].thinking, 'plan');
});

test('codex bridge: windows are named by their length', () => {
  const w = rateLimitEvent({ primary: { usedPercent: 10, windowDurationMins: 300, resetsAt: 5 }, secondary: { usedPercent: 4, windowDurationMins: 43200, resetsAt: 9 } }).rate_limit_info.unifiedWindows;
  assert.equal(w.five_hour.utilization, 0.1);
  assert.equal(w.window_43200.label, '30 days');
});

test('codex bridge: approvals', () => {
  const r = approvalRequest('item/commandExecution/requestApproval', { command: "/bin/bash -lc 'rm -rf x'", reason: 'why' });
  assert.deepEqual([r.tool_name, r.input.command], ['Bash', 'rm -rf x']);
  assert.equal(approvalRequest('item/unknown', {}), null);
  assert.deepEqual(approvalAnswer('item/commandExecution/requestApproval', { behavior: 'allow' }), { decision: 'accept' });
  assert.deepEqual(approvalAnswer('item/commandExecution/requestApproval', { behavior: 'allow', updatedPermissions: [{}] }), { decision: 'acceptForSession' });
  assert.deepEqual(approvalAnswer('item/fileChange/requestApproval', { behavior: 'deny' }), { decision: 'decline' });
});

test('codex bridge: permissions grant what Codex asked for, a refusal grants nothing', () => {
  const asked = { network: { enabled: true } };
  assert.deepEqual(approvalAnswer('item/permissions/requestApproval', { behavior: 'allow' }, { permissions: asked }), { permissions: asked, scope: 'turn' });
  assert.deepEqual(approvalAnswer('item/permissions/requestApproval', { behavior: 'deny' }, { permissions: asked }), { permissions: {}, scope: 'turn' });
});

test('codex bridge: the slash commands have names and texts', () => {
  assert.ok(SLASH.length >= 10 && SLASH.every(c => c.name && c.description));
  assert.ok(['model', 'compact', 'review', 'new', 'diff'].every(n => SLASH.some(c => c.name === n)));
});

test('codex bridge: "/name args" for a skill becomes a skill item and "$name args"', () => {
  const skills = new Map([['imagegen', { name: 'imagegen', path: '/s/imagegen/SKILL.md' }]]);
  const r = skillCall({ type: 'text', text: '/imagegen a red cat' }, skills);
  assert.deepEqual(r.item, { type: 'skill', name: 'imagegen', path: '/s/imagegen/SKILL.md' });
  assert.equal(r.text.text, '$imagegen a red cat');
  assert.equal(skillCall({ type: 'text', text: '/imagegen' }, skills).text.text, '$imagegen');
  assert.equal(skillCall({ type: 'text', text: '/nothing x' }, skills), null);
  assert.equal(skillCall({ type: 'text', text: 'hello' }, skills), null);
});
