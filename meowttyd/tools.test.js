// Run: node --test meowttyd/tools.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { TOOLS, knownTool, toolName, withSubagentMarks } from './tools.js';
import { codexItems } from './parsers.js';
import { toolUse } from './opencode-bridge.mjs';
import { toolOf } from './acp-bridge.mjs';

test('a known tool gets the app name, in any case', () => {
  assert.equal(toolName('opencode', 'Bash'), 'Bash');
  assert.equal(toolName('hermes', 'terminal'), 'Bash');
  assert.equal(toolName('pi', 'find'), 'Glob');
  assert.equal(toolName('codex', 'exec_command'), 'Bash');
  assert.ok(knownTool('acp', 'execute'));
});

test('an unknown tool keeps its real name in every table and every parser', () => {
  for (const agent of Object.keys(TOOLS)) assert.equal(toolName(agent, 'spawn_agent'), 'spawn_agent');
  assert.equal(toolUse('lsp_hover', {}).name, 'lsp_hover');
  assert.equal(toolOf({ kind: 'think', title: 'plan' }).name, 'plan');
  const call = JSON.stringify({ type: 'response_item', payload: { type: 'function_call', name: 'update_plan', call_id: 'c1', arguments: '{"plan":[{"step":"a"}]}' } });
  const [item] = codexItems(call);
  assert.equal(item.name, 'update_plan');
  assert.equal(item.input.plan, '[{"step":"a"}]');
  const shell = JSON.stringify({ type: 'response_item', payload: { type: 'function_call', name: 'exec_command', call_id: 'c2', arguments: '{"cmd":"ls"}' } });
  assert.deepEqual(codexItems(shell)[0].input, { command: 'ls' });
});

test('no parser or bridge keeps a tool table of its own', () => {
  const here = dirname(fileURLToPath(import.meta.url));
  for (const f of ['parsers.js', 'server.js', 'opencode-bridge.mjs', 'acp-bridge.mjs', 'codex-bridge.mjs']) {
    const src = readFileSync(join(here, f), 'utf8');
    assert.doesNotMatch(src, /\{ (?:write|bash|terminal|execute): '(?:Write|Bash)'/, `${f} has its own tool table`);
  }
});

test('withSubagentMarks marks Agent and Task tool items only', () => {
  const out = withSubagentMarks([{ id: '1', kind: 'tool', name: 'Agent' }, { id: '2', kind: 'tool', name: 'Task' }, { id: '3', kind: 'tool', name: 'Bash' }, { id: '4', kind: 'text', name: 'Task' }]);
  assert.deepEqual(out.map(i => !!i.subagent), [true, true, false, false]);
});
