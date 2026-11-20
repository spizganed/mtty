// Run: node --test meowttyd/codex-bridge.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { approvalAnswer, approvalRequest, rateLimitEvent, skillCall, SLASH } from './codex-bridge.mjs';

test('codex bridge: windows are named by their length', () => {
  const w = rateLimitEvent({ primary: { usedPercent: 10, windowDurationMins: 300, resetsAt: 5 }, secondary: { usedPercent: 4, windowDurationMins: 43200, resetsAt: 9 } }).rate_limit_info.unifiedWindows;
  assert.equal(w.five_hour.utilization, 0.1);
  assert.equal(w.window_43200.label, '30 days');
});

test('codex bridge: approvals', () => {
  const r = approvalRequest('item/commandExecution/requestApproval', { command: "/bin/bash -lc 'rm -rf x'", reason: 'why' });
  assert.deepEqual([r.tool_name, r.input.command], ['Bash', 'rm -rf x']);
  assert.equal(approvalRequest('item/unknown', {}), null);
  assert.deepEqual(approvalAnswer('item/commandExecution/requestApproval', { behavior: 'allow' }), { decision: 'accept' });
  assert.deepEqual(approvalAnswer('item/commandExecution/requestApproval', { behavior: 'allow', updatedPermissions: [{}] }), { decision: 'acceptForSession' });
  assert.deepEqual(approvalAnswer('item/fileChange/requestApproval', { behavior: 'deny' }), { decision: 'decline' });
});

test('codex bridge: permissions grant what Codex asked for, a refusal grants nothing', () => {
  const asked = { network: { enabled: true } };
  assert.deepEqual(approvalAnswer('item/permissions/requestApproval', { behavior: 'allow' }, { permissions: asked }), { permissions: asked, scope: 'turn' });
  assert.deepEqual(approvalAnswer('item/permissions/requestApproval', { behavior: 'deny' }, { permissions: asked }), { permissions: {}, scope: 'turn' });
});

test('codex bridge: the slash commands have names and texts', () => {
  assert.ok(SLASH.length >= 10 && SLASH.every(c => c.name && c.description));
  assert.ok(['model', 'compact', 'review', 'new', 'diff'].every(n => SLASH.some(c => c.name === n)));
});

test('codex bridge: "/name args" for a skill becomes a skill item and "$name args"', () => {
  const skills = new Map([['imagegen', { name: 'imagegen', path: '/s/imagegen/SKILL.md' }]]);
  const r = skillCall({ type: 'text', text: '/imagegen a red cat' }, skills);
  assert.deepEqual(r.item, { type: 'skill', name: 'imagegen', path: '/s/imagegen/SKILL.md' });
  assert.equal(r.text.text, '$imagegen a red cat');
  assert.equal(skillCall({ type: 'text', text: '/imagegen' }, skills).text.text, '$imagegen');
  assert.equal(skillCall({ type: 'text', text: '/nothing x' }, skills), null);
  assert.equal(skillCall({ type: 'text', text: 'hello' }, skills), null);
});

test('codex bridge: collaborationOf sets plan mode, then default once', async () => {
  const { collaborationOf } = await import('./codex-bridge.mjs');
  assert.deepEqual(collaborationOf(true, false, 'gpt-x', 'high'), { mode: 'plan', settings: { model: 'gpt-x', reasoning_effort: 'high', developer_instructions: null } });
  assert.equal(collaborationOf(false, true, 'gpt-x', null).mode, 'default');
  assert.equal(collaborationOf(false, false, 'gpt-x', null), null);
  assert.equal(collaborationOf(true, false, null, null), null, 'no model: no mode');
  assert.equal(collaborationOf(true, false, 'codex', null), null, 'the fallback name is no model');
});

test('codex bridge: a plan of plan mode opens the plan card; Yes builds it in default mode', async t => {
  const { spawn } = await import('node:child_process');
  const { mkdtempSync, writeFileSync, chmodSync, mkdirSync } = await import('node:fs');
  const { tmpdir } = await import('node:os');
  const { join, dirname } = await import('node:path');
  const { fileURLToPath } = await import('node:url');
  const { createInterface } = await import('node:readline');
  const here = dirname(fileURLToPath(import.meta.url));
  const dir = mkdtempSync(join(tmpdir(), 'cx-'));
  mkdirSync(join(dir, 'bin'));
  writeFileSync(join(dir, 'bin', 'codex'), `#!/bin/sh\nexec "${process.execPath}" "${join(here, 'fixtures', 'fake-codex.mjs')}" "$@"\n`);
  chmodSync(join(dir, 'bin', 'codex'), 0o755);
  const p = spawn(process.execPath, [join(here, 'codex-bridge.mjs')], { cwd: dir, env: { ...process.env, PATH: `${join(dir, 'bin')}:${process.env.PATH}`, MEOWTTY_TRANSCRIPT_DIR: dir, MEOWTTY_CODEX_MODE: 'plan' } });
  t.after(() => p.kill()); // also when an assert fails: a live bridge keeps the test file open
  let err = '';
  p.stderr.on('data', d => { err += d; });
  const seen = [];
  createInterface({ input: p.stdout }).on('line', l => seen.push(JSON.parse(l)));
  const waitFor = (f, from = 0) => new Promise((res, rej) => { const t0 = Date.now(); const t = setInterval(() => { const m = seen.slice(from).find(f); if (m) { clearInterval(t); res(m); } else if (Date.now() - t0 > 5000) { clearInterval(t); rej(new Error(`timeout: ${JSON.stringify(seen).slice(0, 600)} ${err}`)); } }, 15); });
  const init = await waitFor(m => m.subtype === 'init');
  assert.equal(init.permissionMode, 'plan');
  p.stdin.write(JSON.stringify({ type: 'user', message: { role: 'user', content: [{ type: 'text', text: 'make a plan' }] } }) + '\n');
  const card = await waitFor(m => m.type === 'control_request');
  assert.ok(seen.indexOf(card) > seen.findIndex(m => m.type === 'result'), 'the card comes after the result');
  assert.deepEqual([card.request.tool_name, card.request.input.plan], ['ExitPlanMode', '1. Make hello.txt']);
  p.stdin.write(JSON.stringify({ type: 'control_response', response: { request_id: card.request_id, response: { behavior: 'allow', updatedInput: card.request.input } } }) + '\n');
  await waitFor(m => m.subtype === 'status' && m.permissionMode === 'default');
  await waitFor(m => m.type === 'result', seen.indexOf(card));
  p.kill();
  const turns = err.split('\n').filter(l => l.startsWith('REQ ') && l.includes('"turn/start"')).map(l => JSON.parse(l.slice(4)).params);
  assert.equal(turns[0].collaborationMode.mode, 'plan');
  assert.equal(turns[1].collaborationMode.mode, 'default', 'the turn after the plan goes back to default');
  assert.equal(turns[1].input[0].text, 'Implement the plan.');
  assert.equal(seen.filter(m => m.type === 'control_request').length, 1, 'no card in default mode');
});
