// Run: node --test mttyd/opencode-store.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { opencodeItems } from './opencode-store.js';

test('opencodeItems: a chat, a tool and its result', () => {
  const items = opencodeItems({ messages: [
    { type: 'user', id: 'u1', text: '"hi"', time: { created: 1 } },
    { type: 'assistant', id: 'a1', time: { created: 2 }, content: [
      { type: 'text', id: 't1', text: 'hello' },
      { type: 'tool', id: 'c1', name: 'bash', state: { input: { command: 'ls' }, status: 'completed', content: [{ type: 'text', text: 'file.txt' }] }, time: { created: 3, completed: 4 } },
    ] },
  ] });
  assert.deepEqual(items.map(i => [i.kind, i.text ?? i.name]), [['user', 'hi'], ['text', 'hello'], ['tool', 'Bash'], ['result', 'file.txt']]);
  assert.equal(items[3].tool, 'c1');
  assert.equal(items[3].error, false);
});

test('opencodeItems: with done, a reply that still grows has no text or thinking, its tools stay', () => {
  const data = { messages: [
    { id: 'm1', type: 'assistant', time: { created: 1, completed: 2 }, content: [{ type: 'reasoning', text: 'think' }, { type: 'text', text: 'one' }] },
    { id: 'm2', type: 'assistant', time: { created: 3 }, content: [{ type: 'text', text: 'half' }, { type: 'tool', id: 't1', name: 'bash', state: { status: 'running', input: { command: 'ls' } } }] },
  ] };
  assert.deepEqual(opencodeItems(data, { done: true }).map(i => [i.kind, i.text || i.name]), [['thinking', 'think'], ['text', 'one'], ['tool', 'Bash']]);
  assert.deepEqual(opencodeItems(data).map(i => i.kind), ['thinking', 'text', 'text', 'tool']);
});

test('opencodeItems: an attached image is an image item', () => {
  const data = { messages: [{ id: 'msg_1', type: 'user', time: { created: 1 }, text: '[Image 1] What animal?', files: [
    { mime: 'image/png', source: { type: 'uri', uri: 'file:///root/projects/cat.png' }, name: 'cat.png' },
    { mime: 'text/plain', source: { type: 'uri', uri: 'file:///root/projects/a.txt' }, name: 'a.txt' },
  ] }] };
  assert.deepEqual(opencodeItems(data).map(i => [i.kind, i.src || i.text]), [['image', '/root/projects/cat.png'], ['user', '[Image 1] What animal?']]);
});
