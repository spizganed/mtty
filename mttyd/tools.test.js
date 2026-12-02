// Run: node --test mttyd/tools.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { TOOLS, knownTool, toolInput, toolName, withSubagentMarks } from './tools.js';
import { codexItems } from './codex-store.js';
import { opencodeItems } from './opencode-store.js';
import { toolOf } from './acp-bridge.mjs';

test('a known tool gets the app name, in any case', () => {
  assert.equal(toolName('opencode', 'Bash'), 'Bash');
  assert.equal(toolName('hermes', 'terminal'), 'Bash');
  assert.equal(toolName('pi', 'find'), 'Glob');
  assert.equal(toolName('codex', 'exec_command'), 'Bash');
  assert.equal(toolName('agy', 'schedule'), 'CronCreate');
  assert.equal(toolName('agy', 'manage_task'), 'BashOutput');
  assert.ok(knownTool('acp', 'execute'));
});

test('an unknown tool keeps its real name in every table and every parser', () => {
  for (const agent of Object.keys(TOOLS)) assert.equal(toolName(agent, 'frobnicate'), 'frobnicate');
  assert.equal(opencodeItems({ messages: [{ id: 'm', type: 'assistant', content: [{ type: 'tool', id: 't', name: 'lsp_hover', state: { input: {} } }] }] })[0].name, 'lsp_hover');
  assert.equal(toolOf({ kind: 'think', title: 'plan' }).name, 'plan');
  const mcp = JSON.stringify({ type: 'response_item', payload: { type: 'function_call', name: 'mcp__x__frob', call_id: 'c0', arguments: '{"opts":[1]}' } });
  const [tool] = codexItems(mcp);
  assert.equal(tool.name, 'mcp__x__frob');
  assert.equal(tool.input.opts, '[1]');
  const shell = JSON.stringify({ type: 'response_item', payload: { type: 'function_call', name: 'exec_command', call_id: 'c2', arguments: '{"cmd":"ls"}' } });
  assert.deepEqual(codexItems(shell)[0].input, { command: 'ls' });
});

test('no parser or bridge keeps a tool table of its own', () => {
  const here = dirname(fileURLToPath(import.meta.url));
  for (const f of ['codex-store.js', 'opencode-store.js', 'agy.js', 'server.js', 'acp-bridge.mjs', 'pi-rpc-bridge.mjs']) {
    const src = readFileSync(join(here, f), 'utf8');
    assert.doesNotMatch(src, /\{ (?:write|bash|terminal|execute): '(?:Write|Bash)'/, `${f} has its own tool table`);
  }
});

test('withSubagentMarks marks Agent and Task tool items only', () => {
  const out = withSubagentMarks([{ id: '1', kind: 'tool', name: 'Agent' }, { id: '2', kind: 'tool', name: 'Task' }, { id: '3', kind: 'tool', name: 'Bash' }, { id: '4', kind: 'text', name: 'Task' }]);
  assert.deepEqual(out.map(i => !!i.subagent), [true, true, false, false]);
});

test('toolInput: the path and edit fields get the names of the app cards', () => {
  assert.deepEqual(toolInput('Read', { path: '/a' }), { file_path: '/a' });
  assert.deepEqual(toolInput('Edit', { path: '/a', oldString: 'x', newString: 'y' }), { file_path: '/a', old_string: 'x', new_string: 'y' });
  assert.deepEqual(toolInput('Bash', { path: '/a' }), { path: '/a' });
  assert.deepEqual(toolInput('Read', { file_path: '/b', path: '/a' }), { file_path: '/b', path: '/a' });
});

test('a Codex view_image is a Read of file_path, so the chat shows the picture', () => {
  const call = JSON.stringify({ type: 'response_item', payload: { type: 'function_call', name: 'view_image', call_id: 'c1', arguments: '{"path":"/a.png"}' } });
  const [item] = codexItems(call);
  assert.equal(item.name, 'Read');
  assert.deepEqual(item.input, { file_path: '/a.png' });
});
