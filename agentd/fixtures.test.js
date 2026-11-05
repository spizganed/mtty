// Run: node --test agentd/fixtures.test.js
// Real transcripts of the harnesses (agentd/fixtures/<harness>/) through the parsers. docs/HARNESSES.md says what each row means.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { codexItems, opencodeItems } from './parsers.js';

const fixture = (path) => readFileSync(fileURLToPath(new URL(`./fixtures/${path}`, import.meta.url)), 'utf8');

test('opencode: a chat with a greeting and one shell command', () => {
  const items = opencodeItems(JSON.parse(fixture('opencode/export-hi-and-echo.json')));
  assert.deepEqual(items.map(i => i.kind), ['user', 'text', 'tool', 'result', 'text']);
  assert.equal(items[0].text, 'Say hi in three words. Then run the shell command: echo fixture-ok');
  assert.equal(items[1].text, 'Hi there friend.');
  assert.equal(items[2].name, 'Bash');
  assert.deepEqual(items[2].input, { command: 'echo fixture-ok' });
  assert.equal(items[3].text.trim(), 'fixture-ok');
  assert.equal(items[3].error, false);
  assert.equal(items[4].text, 'Output: `fixture-ok`');
});

// The export has a "reasoning" block. opencodeItems drops it: OpenCode shows no thinking card (docs/HARNESSES.md).
test('opencode: reasoning is not an item', () => {
  const items = opencodeItems(JSON.parse(fixture('opencode/export-hi-and-echo.json')));
  assert.equal(items.some(i => i.kind === 'thinking'), false);
});

// Codex 0.166: a rollout with two turns. The tool is a custom_tool_call named exec (not function_call).
test('codex: a rollout with a greeting and one shell command', () => {
  const items = fixture('codex/rollout-hi-and-echo.jsonl').trim().split('\n').flatMap(l => codexItems(l));
  assert.deepEqual(items.map(i => i.kind), ['user', 'text', 'user', 'text', 'tool', 'result', 'text']);
  assert.equal(items[1].text, 'Hi, there, friend.');
  assert.equal(items[4].name, 'Bash');
  assert.deepEqual(items[4].input, { command: 'echo fixture-ok' });
  assert.equal(items[5].text.trim(), 'fixture-ok');
  assert.equal(items[5].error, false);
});
