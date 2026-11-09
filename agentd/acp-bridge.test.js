// The ACP bridge for chat-only Antigravity, against a fake `agy acp` (fixtures/fake-acp.mjs).
import test from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtempSync, readFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createInterface } from 'node:readline';
import { toolOf, resultText } from './acp-bridge.mjs';

const here = dirname(fileURLToPath(import.meta.url));

test('toolOf and resultText map ACP tool calls to Claude tools', () => {
  assert.deepEqual(toolOf({ kind: 'execute', rawInput: { CommandLine: 'ls' } }), { name: 'Bash', input: { command: 'ls' } });
  assert.deepEqual(toolOf({ kind: 'edit', locations: [{ path: '/a' }], rawInput: { Content: 'x' } }), { name: 'Edit', input: { file_path: '/a', new_string: 'x' } });
  assert.equal(resultText({ rawOutput: { output: 'Command exited with code 0.\n\nCommand output:\nhi' } }), 'hi');
});

for (const allow of [true, false]) {
  test(`the bridge asks for an action and ${allow ? 'runs' : 'stops'} it`, async () => {
    const dir = mkdtempSync(join(tmpdir(), 'acp-'));
    const p = spawn('node', [join(here, 'acp-bridge.mjs')], { cwd: dir, env: { ...process.env, MEOWTTY_TRANSCRIPT_DIR: dir, MEOWTTY_AGY_COMMAND: join(here, 'fixtures', 'fake-acp.mjs') } });
    const seen = [];
    const done = new Promise(res => createInterface({ input: p.stdout }).on('line', l => {
      const m = JSON.parse(l); seen.push(m);
      if (m.type === 'control_request') p.stdin.write(JSON.stringify({ type: 'control_response', response: { request_id: m.request_id, response: { behavior: allow ? 'allow' : 'deny' } } }) + '\n');
      if (m.type === 'result') res();
    }));
    p.stdin.write(JSON.stringify({ type: 'user', message: { role: 'user', content: [{ type: 'text', text: 'list' }] } }) + '\n');
    await done; p.kill();
    const req = seen.find(m => m.type === 'control_request');
    assert.equal(req.request.tool_name, 'Bash');
    assert.equal(req.request.input.command, 'ls');
    const lines = readFileSync(join(dir, 's1.jsonl'), 'utf8').trim().split('\n').map(JSON.parse);
    assert.deepEqual(lines.map(l => l.message.content[0].type ?? l.message.content), ['thinking', 'tool_use', 'tool_result', 'text']);
    assert.equal(lines.at(-1).message.content[0].text, allow ? 'Done.' : 'Denied.');
    assert.equal(lines[2].message.content[0].is_error, !allow);
  });
}
