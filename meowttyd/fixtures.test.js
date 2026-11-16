// Run: node --test meowttyd/fixtures.test.js
// Real transcripts of the harnesses (meowttyd/fixtures/<harness>/) through the parsers. docs/HARNESSES.md says what each row means.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { codexItems, opencodeItems } from './parsers.js';

const fixture = (path) => readFileSync(fileURLToPath(new URL(`./fixtures/${path}`, import.meta.url)), 'utf8');

test('opencode: a chat with a greeting and one shell command', () => {
  const items = opencodeItems(JSON.parse(fixture('opencode/export-hi-and-echo.json'))).filter(i => i.kind !== 'thinking');
  assert.deepEqual(items.map(i => i.kind), ['user', 'text', 'tool', 'result', 'text']);
  assert.equal(items[0].text, 'Say hi in three words. Then run the shell command: echo fixture-ok');
  assert.equal(items[1].text, 'Hi there friend.');
  assert.equal(items[2].name, 'Bash');
  assert.deepEqual(items[2].input, { command: 'echo fixture-ok' });
  assert.equal(items[3].text.trim(), 'fixture-ok');
  assert.equal(items[3].error, false);
  assert.equal(items[4].text, 'Output: `fixture-ok`');
});

// The export has a "reasoning" block: it is a thinking card, as in chat only. Was: dropped (agent-parity bug 20).
test('opencode: reasoning is a thinking item', () => {
  const items = opencodeItems(JSON.parse(fixture('opencode/export-hi-and-echo.json')));
  assert.equal(items.filter(i => i.kind === 'thinking').length, 1);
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

// Claude Code: recorded screens and hook payloads (meowttyd/fixtures/claude/, Claude Code 2.1.319). A new version that breaks one is found here.
import { parsePrompt } from './parsers.js';
import { permissionCard } from './permission.js';

test('claude: the permission screen reads as a prompt with four options', () => {
  const p = parsePrompt(fixture('claude/screen-permission-bash.txt'));
  assert.equal(p.options.length, 4);
  assert.equal(p.options[0], 'Yes');
  assert.equal(p.options[3], 'No');
});

test('claude: the question screen has a "Type something" option', () => {
  const p = parsePrompt(fixture('claude/screen-question-single.txt'));
  assert.ok(p.options.some(o => /^Type something/.test(o)), p.options.join('|'));
});

test('claude: the multi-select screen keeps its check boxes in the option text', () => {
  const p = parsePrompt(fixture('claude/screen-question-multi.txt'));
  assert.ok(p.options.some(o => /^\[ \] Cats/.test(o)), p.options.join('|'));
});

test('claude: a Bash permission request makes a permission card with an always-allow choice', () => {
  const card = permissionCard(JSON.parse(fixture('claude/hook-permission-bash.json')));
  assert.equal(card.prompt.kind, 'permission');
  assert.equal(card.prompt.question, 'Allow Bash?');
  assert.deepEqual(card.prompt.options, ['Yes', 'Yes, always allow access to /tmp/probe', 'No']);
  assert.deepEqual(card.choices[0].answer, { behavior: 'allow' });
  assert.equal(card.choices[1].answer.updatedPermissions[0].type, 'addDirectories');
  assert.equal(card.choices[2].answer.behavior, 'deny');
});

test('claude: an AskUserQuestion request makes a form', () => {
  const card = permissionCard(JSON.parse(fixture('claude/hook-permission-question.json')));
  assert.equal(card.prompt.kind, 'form');
  assert.equal(card.prompt.form.length, 2);
  assert.equal(card.prompt.form[1].multi, true);
  assert.deepEqual(card.prompt.form[0].options.map(o => o.label), ['Red', 'Green']);
});
