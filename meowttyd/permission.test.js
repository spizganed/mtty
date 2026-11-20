// Run: node --test meowttyd/permission.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { permissionCard } from './permission.js';

test('permissionCard shows a command once when the description repeats it (T-26)', () => {
  const card = permissionCard({ tool: 'Bash', input: { command: 'date', description: 'date' }, suggestions: [] });
  assert.equal(card.prompt.detail, 'date');
  const other = permissionCard({ tool: 'Bash', input: { command: 'ls', description: 'List the files' }, suggestions: [] });
  assert.equal(other.prompt.detail, 'List the files\nls');
});

test('permissionCard: a plan shows its text and "No, keep planning"', () => {
  const card = permissionCard({ tool: 'ExitPlanMode', input: { plan: '# Plan\n\n## Steps\n- Make hello.txt' }, suggestions: [] });
  assert.equal(card.prompt.question, 'Start with this plan?');
  assert.equal(card.prompt.detail, 'Plan\nSteps\n- Make hello.txt');
  assert.deepEqual(card.prompt.options, ['Yes', 'No, keep planning']);
  assert.equal(card.choices[1].answer.behavior, 'deny');
});
