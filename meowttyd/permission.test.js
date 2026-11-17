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
