// Run: node --test mttyd/agents.test.js
// The parity test: the feature table of agents.js is the matrix of docs/audits/2026-11-15-agent-parity.md in code.
// For each kind and part it fails unless the kind has the part or lists it as unsupported with a reason, and unless server.js
// has a way for each value that the table names.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { AGENT_PARTS, NAMED_KINDS, PARTS, capsOf, isUnsupported, need, partOf } from './agents.js';

const src = readFileSync(join(dirname(fileURLToPath(import.meta.url)), 'server.js'), 'utf8');
const MODES = ['terminal', 'chat'];
const CAPS = ['chat', 'terminal', 'terminalChat', 'switch', 'attach', 'model', 'effort', 'subagents', 'history', 'resume', 'slash', 'stop'];
const values = v => (v && typeof v === 'object' && !isUnsupported(v) ? MODES.map(m => v[m]) : [v]);

test('every kind has every part, or lists it as unsupported with a reason', () => {
  for (const kind of [...NAMED_KINDS, 'claude', 'pi', 'custom']) assert.ok(AGENT_PARTS[kind], `no kind ${kind}`);
  for (const [kind, parts] of Object.entries(AGENT_PARTS)) {
    assert.deepEqual(Object.keys(parts).sort(), [...PARTS].sort(), `${kind}: the parts`);
    for (const part of PARTS) {
      for (const v of values(parts[part])) {
        assert.ok(v !== undefined && v !== null && v !== false && v !== '', `${kind}.${part}: a value or unsupported(reason)`);
        if (isUnsupported(v)) assert.ok(v.unsupported.length > 8, `${kind}.${part}: a reason`);
      }
    }
  }
});

test('a mode that the agent does not have is unsupported in every part of that mode', () => {
  for (const [kind, parts] of Object.entries(AGENT_PARTS)) {
    for (const mode of MODES) {
      if (!isUnsupported(parts[mode])) continue;
      for (const part of PARTS) if (part !== 'terminal' && part !== 'chat') {
        const v = partOf(kind, part, mode);
        if (parts[part] && typeof parts[part] === 'object' && !isUnsupported(parts[part])) assert.ok(isUnsupported(v), `${kind}.${part}.${mode}`);
      }
    }
  }
});

test('server.js has a way for every value of the dispatch parts', () => {
  for (const part of ['conversation', 'switchTo', 'subagents', 'attach', 'setModel', 'setEffort', 'stop']) {
    for (const [kind, parts] of Object.entries(AGENT_PARTS)) {
      for (const v of values(parts[part])) {
        if (isUnsupported(v) || v === true) continue;
        const named = new RegExp(`'${v}'|\\b${v}: `).test(src);
        assert.ok(named, `${kind}.${part} = ${v}: server.js has no way for it`);
      }
    }
  }
});

test('no Claude Code default: an unknown harness can do nothing but run in its terminal', () => {
  const c = capsOf('custom');
  assert.equal(c.terminal, true);
  for (const k of CAPS.filter(k => !['terminal', 'attach'].includes(k))) assert.equal(c[k], false, k);
  assert.throws(() => need('custom', 'switchTo', 'chat'), /harness/);
  assert.equal(partOf('nobody', 'conversation', 'terminal').unsupported.length > 0, true);
});

test('caps: the booleans of the protocol, per session mode and per agent', () => {
  for (const kind of Object.keys(AGENT_PARTS)) for (const mode of [null, ...MODES]) assert.deepEqual(Object.keys(capsOf(kind, mode)).sort(), [...CAPS].sort());
  assert.ok(Object.values(capsOf('claude', 'terminal')).every(Boolean), 'Claude Code can do all');
  assert.equal(capsOf('deepseek').terminal, false);
  assert.equal(capsOf('pi').chat, true);
  for (const mode of MODES) assert.equal(capsOf('pi', mode).switch, true, `pi ${mode}: one session folder for both modes`);
  assert.equal(capsOf('cursor', 'terminal').switch, false);
  assert.equal(capsOf('antigravity', 'terminal').switch, true, 'agy --conversation takes an ACP session id');
  // D1: one store per agent, so both ways of the switch resume the same conversation.
  for (const kind of ['claude', 'codex', 'opencode', 'hermes']) for (const mode of MODES) assert.equal(capsOf(kind, mode).switch, true, `${kind} ${mode}`);
  for (const kind of ['codex', 'opencode', 'hermes']) assert.equal(partOf(kind, 'conversation', 'chat'), partOf(kind, 'conversation', 'terminal'), `${kind}: one store`);
  for (const kind of ['antigravity', 'cursor', 'deepseek']) assert.equal(partOf(kind, 'conversation', 'chat'), 'bridge');
  assert.equal(capsOf('opencode', 'chat').effort, true, 'chat-only OpenCode sets its effort through the bridge');
  assert.equal(capsOf('hermes', 'chat').effort, false);
  assert.equal(capsOf('shell', 'terminal').stop, false);
});

test('the call sites ask the feature table, not the harness name', () => {
  assert.doesNotMatch(src, /harness === 'deepseek'|win === 'opencode'\) throw/);
  assert.match(src, /const how = need\(kind, 'switchTo', to\)/);
  assert.doesNotMatch(src, /async function switch(Codex|Hermes|Claude)\b/, 'one switch function for all agents');
  assert.match(src, /need\(kindOf\(win\), 'setEffort', modeOf\(hl\)\)/);
  assert.match(src, /need\(kindOf\(window\), 'setModel', modeOf\(hl\)\)/);
  assert.match(src, /partOf\(kindOf\(harness\), 'conversation', modeOf\(hl\)\)/);
  assert.match(src, /partOf\(kindOf\(s.window\), 'subagents'\)/);
  assert.doesNotMatch(src, /readChat.file\(\)/, 'subagents come from the conversation id, not from the file that a reader follows');
  assert.match(src, /caps: capsOf\(kindOf\(window\), modeOf\(hl\)\)/);
});
