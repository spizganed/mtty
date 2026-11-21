import test from 'node:test';
import assert from 'node:assert/strict';
import { lineText, searchLines, snippet } from './search.js';

test('lineText: the message text of each store, with no reminders, side chains or tool lines', () => {
  assert.equal(lineText(JSON.stringify({ type: 'user', message: { content: 'fix the <system-reminder>x</system-reminder>build' } })), 'fix the build');
  assert.equal(lineText(JSON.stringify({ type: 'assistant', message: { content: [{ type: 'text', text: 'Done.' }, { type: 'tool_use', name: 'Bash' }] } })), 'Done.');
  assert.equal(lineText(JSON.stringify({ type: 'user', isSidechain: true, message: { content: 'sub' } })), null);
  assert.equal(lineText(JSON.stringify({ type: 'response_item', payload: { type: 'message', role: 'user', content: [{ type: 'input_text', text: 'codex q' }] } })), 'codex q');
  assert.equal(lineText(JSON.stringify({ type: 'message', message: { role: 'assistant', content: [{ type: 'text', text: 'pi a' }] } })), 'pi a');
  assert.equal(lineText(JSON.stringify({ step_index: 0, type: 'USER_INPUT', content: '<USER_REQUEST>\nagy q\n</USER_REQUEST>' })), 'agy q');
  assert.equal(lineText(JSON.stringify({ type: 'response_item', payload: { type: 'function_call' } })), null);
  assert.equal(lineText('not json'), null);
});

test('snippet: text around the hit, any case, on one line', () => {
  assert.equal(snippet('The Gradle build fails\non ARM', 'gradle'), 'The Gradle build fails on ARM');
  const long = `${'a'.repeat(200)} needle ${'b'.repeat(200)}`;
  const s = snippet(long, 'NEEDLE', 40);
  assert.ok(s.startsWith('…') && s.endsWith('…') && s.includes('needle'));
  assert.equal(snippet('nothing here', 'x1'), null);
});

test('searchLines: the first hit and the count; a hit only in a tool line does not count', () => {
  const lines = [
    JSON.stringify({ type: 'user', message: { content: 'please fix fastroot' } }),
    JSON.stringify({ type: 'assistant', message: { content: [{ type: 'tool_use', input: { command: 'fastroot test' } }] } }),
    JSON.stringify({ type: 'assistant', message: { content: 'fastroot is fixed' } }),
  ];
  assert.deepEqual(searchLines(lines, 'FastRoot'), { snippet: 'please fix fastroot', count: 2 });
  assert.equal(searchLines(lines, 'missing'), null);
});
