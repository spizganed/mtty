// Run: node --test mttyd/agents.test.js
// The parity test: the feature table of agents.js (docs/HARNESSES.md shows it as a table).
// For each kind and part it fails unless the kind has the part or lists it as unsupported with a reason, and unless server.js
// has a way for each value that the table names.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { ACP_AGENTS, AGENT_PARTS, NAMED_KINDS, PARTS, acpSignIn, capsOf, isUnsupported, need, partOf } from './agents.js';

const src = readFileSync(join(dirname(fileURLToPath(import.meta.url)), 'server.js'), 'utf8');
const MODES = ['terminal', 'chat'];
const CAPS = ['chat', 'terminal', 'attach', 'model', 'effort', 'subagents', 'history', 'resume', 'slash', 'stop'];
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
  for (const part of ['conversation', 'subagents', 'attach', 'setModel', 'setEffort', 'stop']) {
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
  assert.throws(() => need('custom', 'setModel', 'chat'), /harness/);
  assert.equal(partOf('nobody', 'conversation', 'terminal').unsupported.length > 0, true);
});

test('caps: the booleans of the protocol, per session mode and per agent', () => {
  for (const kind of Object.keys(AGENT_PARTS)) for (const mode of [null, ...MODES]) assert.deepEqual(Object.keys(capsOf(kind, mode)).sort(), [...CAPS].sort());
  assert.ok(Object.values(capsOf('claude', 'chat')).every(Boolean), 'chat-only Claude Code can do all');
  assert.equal(capsOf('deepseek').terminal, false);
  assert.equal(capsOf('pi').chat, true);
  // A terminal window is a plain terminal: no chat, no model or effort control, no switch to chat only.
  for (const kind of Object.keys(AGENT_PARTS)) {
    assert.ok(isUnsupported(partOf(kind, 'conversation', 'terminal')) || isUnsupported(partOf(kind, 'conversation')), `${kind}: no chat in the terminal`);
    assert.equal(capsOf(kind, 'terminal').model, false, `${kind}: model in the terminal`);
    assert.equal(capsOf(kind, 'terminal').effort, false, `${kind}: effort in the terminal`);
  }
  assert.equal(capsOf('opencode', 'chat').effort, true, 'chat-only OpenCode sets its effort through the bridge');
  assert.equal(capsOf('codex', 'chat').effort, true);
  assert.equal(capsOf('hermes', 'chat').effort, false);
  assert.equal(capsOf('shell', 'terminal').stop, false);
});

test('ACP_AGENTS: one row for each ACP agent, and the store of the row is the store of the feature table', () => {
  assert.deepEqual(Object.keys(ACP_AGENTS).sort(), ['antigravity', 'codex', 'cursor', 'deepseek', 'grok', 'hermes', 'opencode']);
  for (const [kind, row] of Object.entries(ACP_AGENTS)) {
    assert.equal(partOf(kind, 'conversation', 'chat'), row.store, `${kind}: store`);
    assert.ok(row.name && row.slug && row.program && Array.isArray(row.args), `${kind}: name, slug, program, args`);
    assert.ok(['acp', 'key'].includes(row.auth), `${kind}: auth`);
    assert.ok(['bridge', 'codex', 'opencode'].includes(row.models), `${kind}: models`);
    assert.match(acpSignIn(kind), /Sign In|key/);
  }
  assert.equal(ACP_AGENTS.codex.store, 'codex', 'chat-only Codex reads its rollout');
  assert.equal(ACP_AGENTS.opencode.store, 'opencode', 'chat-only OpenCode reads its database');
  assert.equal(ACP_AGENTS.antigravity.steer, true);
  assert.equal(Object.values(ACP_AGENTS).filter(r => r.steer).length, 1, 'only Antigravity steers a turn');
  assert.equal(new Set(Object.values(ACP_AGENTS).map(r => r.slug)).size, Object.keys(ACP_AGENTS).length, 'one folder each');
});

test('the call sites ask the feature table, not the harness name', () => {
  assert.doesNotMatch(src, /harness === 'deepseek'|win === 'opencode'\) throw/);
  assert.match(src, /need\(kindOf\(win\), 'setEffort', modeOf\(hl\)\)/);
  assert.match(src, /need\(kindOf\(window\), 'setModel', modeOf\(hl\)\)/);
  assert.match(src, /partOf\(kindOf\(harness\), 'conversation', 'chat'\)/);
  assert.match(src, /partOf\(kindOf\(s.window\), 'subagents'\)/);
  assert.doesNotMatch(src, /readChat.file\(\)/, 'subagents come from the conversation id, not from the file that a reader follows');
  assert.match(src, /caps: capsOf\(kindOf\(window\), modeOf\(hl \|\| ext\)\)/);
});

test('no screen of a TUI is read to make a chat: no screen parser, no hidden login window, no live switch', () => {
  assert.doesNotMatch(src, /parsePrompt|loginScreenState|ocAuthState|inputBox|ghostSuggestion|retryLine|switchInterface|LOGIN_WIN|pi-bridge\.ts|codex-bridge|opencode-bridge/);
  assert.doesNotMatch(src, /terminalChat/);
});
