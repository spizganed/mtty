import test from 'node:test';
import assert from 'node:assert/strict';
import { appendFileSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { spawn } from 'node:child_process';
import { createInterface } from 'node:readline';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  claudeStreamLine, delegateCommand, delegateIdsIn, delegateSteps, envFile, extractDelegateMarker, findDelegate, killGroup,
  listDelegates, parseDelegateBash, piSessionLines, promptHash, promptHead, runDelegate, saveDelegateMeta, stopDelegate,
} from './delegates.js';
import { acpModelCatalog, splitModelEffort } from './acp-bridge.mjs';
import { agyLast } from './stores.js';
import { withSubagentMarks } from './tools.js';

test('parseDelegateBash extracts harness, role, model and effort', () => {
  assert.deepEqual(
    parseDelegateBash('mtty-delegate claude --role "Fix parser" --model claude-sonnet-5-5 --effort medium "fix it"'),
    { harness: 'claude', role: 'Fix parser', model: 'claude-sonnet-5-5', effort: 'medium' },
  );
  assert.equal(parseDelegateBash('ls -la'), null);
  assert.equal(parseDelegateBash('mtty-delegate unknown "hi"'), null);
});

test('extractDelegateMarker finds id and harness', () => {
  assert.deepEqual(extractDelegateMarker('out [mtty-delegate:del-abc123-ff00aa:claude]\nDone'), { id: 'del-abc123-ff00aa', harness: 'claude' });
  assert.equal(extractDelegateMarker('nothing'), null);
});

const here = dirname(fileURLToPath(import.meta.url));

test('delegateCommand: claude -p stream-json, ACP agents over acp-bridge.mjs, pi over pi-rpc-bridge.mjs', () => {
  const home = mkdtempSync(join(tmpdir(), 'mtty-del-home-'));
  try {
    const c = delegateCommand('claude', { prompt: 'hello', model: 'claude-sonnet-5-5', effort: 'medium', home });
    assert.equal(c.kind, 'claude');
    assert.equal(c.bin, 'claude');
    assert.ok(c.args.includes('-p') && c.args.includes('stream-json') && c.args.includes('--model') && c.args.includes('--effort'));
    assert.equal(c.stdin, 'hello');

    const prev = { ...process.env };
    // A delegate started inside a chat-only window must not take over the env of that window's bridge.
    Object.assign(process.env, { MTTY_AGY_RESUME: 'old', MTTY_AGY_NOTES_ONLY: '1', MTTY_DELEGATE_ID: 'del-parent' });
    let cx;
    try { cx = delegateCommand('codex', { prompt: 'fix', effort: 'low', home, work: '/w' }); } finally {
      for (const k of ['MTTY_AGY_RESUME', 'MTTY_AGY_NOTES_ONLY', 'MTTY_DELEGATE_ID']) if (prev[k] === undefined) delete process.env[k]; else process.env[k] = prev[k];
    }
    assert.equal(cx.kind, 'acp');
    assert.equal(cx.bin, process.execPath);
    assert.match(cx.args[0], /acp-bridge\.mjs$/);
    assert.equal(cx.env.MTTY_ACP_AGENT, 'codex', 'the bridge takes the program of Codex from ACP_AGENTS');
    assert.equal(cx.env.MTTY_AGY_COMMAND, undefined);
    assert.equal(cx.env.MTTY_AGY_MODE, 'bypass');
    assert.equal(cx.env.MTTY_AGY_EFFORT, 'low');
    assert.equal(cx.env.MTTY_TRANSCRIPT_DIR, '/w');
    assert.equal(cx.env.MTTY_AGY_RESUME, undefined);
    assert.equal(cx.env.MTTY_AGY_NOTES_ONLY, undefined);
    assert.equal(cx.env.MTTY_DELEGATE_ID, undefined);
    assert.equal(cx.source, '/w');
    assert.equal(JSON.parse(cx.stdin).message.content[0].text, 'fix');
    assert.equal(delegateCommand('opencode', { prompt: 'x', home, work: '/w' }).env.MTTY_ACP_AGENT, 'opencode');
    assert.equal(delegateCommand('hermes', { prompt: 'x', model: 'p:m', home, work: '/w' }).env.MTTY_AGY_MODEL, 'p:m');
    assert.equal(delegateCommand('antigravity', { prompt: 'x', home, work: '/w' }).env.MTTY_ACP_AGENT, 'antigravity');

    assert.throws(() => delegateCommand('pi', { prompt: 'x', home, work: '/w' }), /not set up/);
    const pi = delegateCommand('pi', { prompt: 'x', effort: 'high', home, work: '/w', program: join(here, 'fixtures', 'fake-pi.mjs') });
    assert.equal(pi.kind, 'pi');
    assert.match(pi.args[0], /pi-rpc-bridge\.mjs$/);
    assert.equal(pi.env.MTTY_PI_SESSIONS, '/w/pi');
    assert.equal(pi.env.MTTY_PI_THINKING, 'high');

    assert.throws(() => delegateCommand('bad', { prompt: 'hi' }));
    assert.throws(() => delegateCommand('claude', { prompt: '' }));
    assert.throws(() => delegateCommand('hermes', { prompt: 'x', home }), /work folder/);
  } finally { rmSync(home, { recursive: true, force: true }); }
});

test('envFile reads KEY=VALUE lines', () => {
  assert.deepEqual(envFile('# c\nexport A=1\nB="two words"\nC=\'3\'\nbad line\n'), { A: '1', B: 'two words', C: '3' });
});

test('claudeStreamLine keeps transcript records, model and reply', () => {
  const cl = claudeStreamLine(JSON.stringify({ type: 'assistant', message: { role: 'assistant', model: 'claude-sonnet-5-5', content: [{ type: 'text', text: 'hi' }] } }));
  assert.equal(cl.reply, 'hi');
  assert.equal(cl.model, 'claude-sonnet-5-5');
  assert.equal(cl.lines.length, 1);
  assert.equal(claudeStreamLine(JSON.stringify({ type: 'system', subtype: 'init', model: 'm' })).model, 'm');
  assert.deepEqual(claudeStreamLine('not json'), { lines: [] });
});

test('piSessionLines turns pi session records into Claude transcript lines', () => {
  const [a] = piSessionLines(JSON.stringify({ type: 'message', id: 'e1', timestamp: '2026-12-02T10:00:00Z', message: { role: 'assistant', model: 'm1',
    content: [{ type: 'thinking', thinking: 'hm' }, { type: 'text', text: 'ok' }, { type: 'toolCall', id: 'c1', name: 'read', arguments: { path: '/a' } }],
    usage: { input: 10, output: 2, cacheRead: 1, cacheWrite: 0 } } }), '/cwd');
  assert.equal(a.type, 'assistant');
  assert.equal(a.cwd, '/cwd');
  assert.equal(a.message.model, 'm1');
  assert.deepEqual(a.message.content[2], { type: 'tool_use', id: 'c1', name: 'Read', input: { file_path: '/a' } });
  assert.equal(a.message.usage.input_tokens, 10);
  const [r] = piSessionLines(JSON.stringify({ type: 'message', message: { role: 'toolResult', toolCallId: 'c1', content: [{ type: 'text', text: 'body' }], isError: false } }));
  assert.deepEqual(r.message.content[0], { type: 'tool_result', tool_use_id: 'c1', content: 'body', is_error: false });
  assert.equal(piSessionLines(JSON.stringify({ type: 'message', message: { role: 'user', content: 'hi' } }))[0].message.content, 'hi');
  assert.deepEqual(piSessionLines(JSON.stringify({ type: 'session', id: 'x' })), []);
});

// A zombie still answers kill(pid, 0): only a live process counts.
const alive = pid => { try { return !/^\d+ \(.*\) Z/.test(readFileSync(`/proc/${pid}/stat`, 'utf8')); } catch { return false; } };
const waitFor = async (fn, ms = 4000) => { const t0 = Date.now(); while (!fn() && Date.now() - t0 < ms) await new Promise(r => setTimeout(r, 50)); return fn(); };

test('stopDelegate ends the whole process group of a delegate, grandchildren too', async () => {
  const root = mkdtempSync(join(tmpdir(), 'mtty-del-'));
  // The fake delegate: a shell that starts a grandchild and waits for it, in its own group as runDelegate starts it.
  const child = spawn('sh', ['-c', 'sleep 30 & echo $!; wait'], { detached: true, stdio: ['ignore', 'pipe', 'ignore'] });
  try {
    const grandchild = Number(await new Promise(res => createInterface({ input: child.stdout }).once('line', res)));
    assert.ok(alive(grandchild));
    saveDelegateMeta('s1', { id: 'del-g', session: 's1', harness: 'claude', done: false, pid: child.pid, startedAt: Date.now() }, root);
    assert.equal(stopDelegate('s1', 'del-g', root, 300), true);
    assert.ok(await waitFor(() => !alive(grandchild)), 'the grandchild is gone');
    assert.ok(await waitFor(() => !alive(child.pid)), 'the delegate is gone');
    const meta = JSON.parse(readFileSync(join(root, 's1', 'del-g.meta.json'), 'utf8'));
    assert.equal(meta.done, true);
    assert.equal(meta.error, 'Stopped by user');
  } finally { try { process.kill(-child.pid, 'SIGKILL'); } catch {} rmSync(root, { recursive: true, force: true }); }
});

test('killGroup sends SIGKILL after the grace time to a process that ignores SIGTERM', async () => {
  const child = spawn('sh', ['-c', 'trap "" TERM; sleep 30 & echo $!; wait; wait'], { detached: true, stdio: ['ignore', 'pipe', 'ignore'] });
  try {
    const grandchild = Number(await new Promise(res => createInterface({ input: child.stdout }).once('line', res)));
    assert.equal(await killGroup(child.pid, 200), true);
    assert.ok(await waitFor(() => !alive(child.pid) && !alive(grandchild)));
  } finally { try { process.kill(-child.pid, 'SIGKILL'); } catch {} }
});

test('runDelegate drives an ACP agent through acp-bridge.mjs: steps go to the log, the reply comes back', async () => {
  const root = mkdtempSync(join(tmpdir(), 'mtty-del-'));
  try {
    const run = runDelegate({ session: 's1', id: 'del-acp', harness: 'antigravity', prompt: 'list the files', cwd: root, root, program: join(here, 'fixtures', 'fake-acp.mjs'), graceMs: 500 });
    const res = await run.done;
    assert.equal(res.error, null);
    assert.equal(res.reply, 'Done.');
    const lines = readFileSync(join(root, 's1', 'del-acp.jsonl'), 'utf8').trim().split('\n').map(l => JSON.parse(l));
    assert.equal(lines.filter(l => l.type === 'user' && l.message.content === 'list the files').length, 1, 'the prompt once');
    const blocks = lines.flatMap(l => (Array.isArray(l.message?.content) ? l.message.content : []));
    assert.ok(blocks.some(b => b.type === 'tool_use' && b.name === 'Bash' && b.input.command === 'ls'));
    assert.ok(blocks.some(b => b.type === 'tool_result' && b.tool_use_id === 't1'));
    assert.ok(blocks.some(b => b.type === 'thinking'));
    const meta = listDelegates('s1', root)[0];
    assert.equal(meta.done, true);
    assert.equal(meta.model, 'm-low');
    assert.equal(meta.result, 'Done.');
    assert.ok(await waitFor(() => !alive(run.pid)), 'the bridge ended after the result');
  } finally { rmSync(root, { recursive: true, force: true }); }
});

test('runDelegate drives pi through pi-rpc-bridge.mjs', async () => {
  const root = mkdtempSync(join(tmpdir(), 'mtty-del-'));
  try {
    const run = runDelegate({ session: 's1', id: 'del-pi', harness: 'pi', prompt: 'hello', cwd: root, root, program: join(here, 'fixtures', 'fake-pi.mjs'), graceMs: 500 });
    const res = await run.done;
    assert.equal(res.error, null);
    assert.match(res.reply, /^echo hello/);
    const meta = listDelegates('s1', root)[0];
    assert.equal(meta.model, 'prov/m1');
    assert.equal(meta.done, true);
  } finally { rmSync(root, { recursive: true, force: true }); }
});

test('runDelegate reports an error result of the agent', async () => {
  const root = mkdtempSync(join(tmpdir(), 'mtty-del-'));
  try {
    const res = await runDelegate({ session: 's1', id: 'del-pf', harness: 'pimono', prompt: 'fail now', cwd: root, root, program: join(here, 'fixtures', 'fake-pi.mjs'), graceMs: 500 }).done;
    assert.match(res.error, /429/);
    assert.equal(res.code, 1);
  } finally { rmSync(root, { recursive: true, force: true }); }
});

test('delegate store list, find, steps and stop', () => {
  const root = mkdtempSync(join(tmpdir(), 'mtty-del-'));
  try {
    saveDelegateMeta('s1', { id: 'del-1', session: 's1', harness: 'claude', role: 'Refactor', model: 'claude-sonnet-5-5', effort: 'medium', done: true, startedAt: 100, endedAt: 200 }, root);
    writeFileSync(join(root, 's1', 'del-1.jsonl'), JSON.stringify({ type: 'assistant', message: { role: 'assistant', model: 'claude-sonnet-5-5', content: [{ type: 'text', text: 'done' }] } }) + '\n');
    const list = listDelegates('s1', root);
    assert.equal(list.length, 1);
    assert.equal(list[0].harness, 'claude');

    const trLine = JSON.stringify({ type: 'user', message: { role: 'user', content: [{ type: 'tool_result', tool_use_id: 'tool-99', content: '[mtty-delegate:del-1:claude]' }] } });
    const hit = findDelegate('s1', 'tool-99', trLine, root);
    assert.equal(hit?.id, 'del-1');

    const st = delegateSteps('s1', 'del-1', l => [{ id: '1', kind: 'text', text: JSON.parse(l).message.content[0].text }], root);
    assert.equal(st.found, true);
    assert.equal(st.harness, 'claude');
    assert.equal(st.model, 'claude-sonnet-5-5');
    assert.equal(st.effort, 'medium');

    assert.equal(stopDelegate('s1', 'del-1', root), true);
  } finally { rmSync(root, { recursive: true, force: true }); }
});

test('acpModelCatalog derives per-model efforts and hides effort for Orchestrator', () => {
  const r = {
    models: {
      currentModelId: 'gemini-4-neon-high',
      availableModels: [
        { modelId: 'gemini-4-neon-low', name: 'Gemini 4 Neon (Low)' },
        { modelId: 'gemini-4-neon-medium', name: 'Gemini 4 Neon (Medium)' },
        { modelId: 'gemini-4-neon-high', name: 'Gemini 4 Neon (High)' },
        { modelId: 'gemini-4-neon-xhigh', name: 'Gemini 4 Neon (XHigh)' },
        { modelId: 'gemini-4-carbon-low', name: 'Gemini 4 Carbon (Low)' },
        { modelId: 'gemini-4-carbon-medium', name: 'Gemini 4 Carbon (Medium)' },
        { modelId: 'gemini-4-carbon-high', name: 'Gemini 4 Carbon (High)' },
        { modelId: 'gemini-pro-orchestrator-neon', name: 'Orchestrator (Neon)' },
      ],
    },
    configOptions: [
      {
        id: 'model', category: 'model', type: 'select', currentValue: 'gemini-4-neon',
        options: [
          { value: 'gemini-4-neon', name: 'Gemini 4 Neon' },
          { value: 'gemini-4-carbon', name: 'Gemini 4 Carbon' },
          { value: 'gemini-pro-orchestrator-neon', name: 'Orchestrator (Neon)' },
        ],
      },
      {
        id: 'thought_level', category: 'thought_level', type: 'select', currentValue: 'high',
        options: [{ value: 'low' }, { value: 'medium' }, { value: 'high' }, { value: 'xhigh' }],
      },
    ],
  };
  const cat = acpModelCatalog(r);
  assert.equal(cat.modelConfig, 'model');
  assert.equal(cat.current, 'gemini-4-neon');
  assert.deepEqual(cat.models.find(m => m.modelId === 'gemini-4-neon').efforts, ['low', 'medium', 'high', 'xhigh']);
  assert.deepEqual(cat.models.find(m => m.modelId === 'gemini-4-carbon').efforts, ['low', 'medium', 'high']);
  assert.deepEqual(cat.models.find(m => m.modelId === 'gemini-pro-orchestrator-neon').efforts, []);
  assert.deepEqual(splitModelEffort('gemini-4-neon-high', cat.models), { base: 'gemini-4-neon', effort: 'high' });
});

test('agyLast reads latest mtty-meta line', () => {
  const dir = mkdtempSync(join(tmpdir(), 'mtty-agy-'));
  try {
    const f = join(dir, 'chat.jsonl');
    writeFileSync(f, '{"type":"mtty-meta","model":"gemini-4-neon","effort":"low"}\n{"type":"mtty-meta","model":"gemini-pro-orchestrator-neon","effort":null}\n');
    assert.deepEqual(agyLast(f), { model: 'gemini-pro-orchestrator-neon', effort: null });
  } finally { rmSync(dir, { recursive: true, force: true }); }
});

test('withSubagentMarks tags native, Bash mtty-delegate and MCP delegate items', () => {
  const out = withSubagentMarks([
    { id: '1', kind: 'tool', name: 'Task', input: { description: 'Explore', model: 'flash' } },
    { id: '2', kind: 'tool', name: 'Bash', input: { command: 'mtty-delegate claude --role "Edit" --model claude-sonnet-5-5 --effort medium "go"' } },
    { id: '3', kind: 'tool', name: 'mcp__phone__delegate', input: { harness: 'codex', model: 'gpt-5.4', effort: 'high', prompt: 'hi' } },
  ], 'antigravity');
  assert.equal(out[0].subagent, true);
  assert.equal(out[0].harness, 'antigravity');
  assert.equal(out[0].model, 'flash');
  assert.equal(out[1].subagent, true);
  assert.equal(out[1].harness, 'claude');
  assert.equal(out[1].model, 'claude-sonnet-5-5');
  assert.equal(out[1].effort, 'medium');
  assert.equal(out[1].input.description, 'Edit');
  assert.equal(out[2].subagent, true);
  assert.equal(out[2].harness, 'codex');
  assert.equal(out[2].model, 'gpt-5.4');
  assert.equal(out[2].effort, 'high');
});

test('delegateIdsIn finds only the delegates that this chat file started, and reads only new bytes', () => {
  const dir = mkdtempSync(join(tmpdir(), 'deleg-ids-'));
  try {
    const a = join(dir, 'a.jsonl'), b = join(dir, 'b.jsonl');
    writeFileSync(a, JSON.stringify({ type: 'user', content: '[mtty-delegate:del-aaa:claude] Started in background (pid 1)' }) + '\n');
    writeFileSync(b, JSON.stringify({ type: 'user', content: 'no delegate here' }) + '\n');
    const scan = {};
    assert.deepEqual([...delegateIdsIn(a, scan)], ['del-aaa']);
    // A marker cut over two writes is found.
    appendFileSync(a, '{"content":"[mtty-delegate:del-b');
    delegateIdsIn(a, scan);
    appendFileSync(a, 'bb:codex] done"}\n');
    assert.deepEqual([...delegateIdsIn(a, scan)].sort(), ['del-aaa', 'del-bbb']);
    // Another chat of the same session: none of them.
    assert.deepEqual([...delegateIdsIn(b, scan)], []);
    assert.deepEqual([...delegateIdsIn(null, scan)], []);
  } finally { rmSync(dir, { recursive: true, force: true }); }
});

test('findDelegate: a running delegate matches the input of its tool call (no marker yet)', () => {
  const root = mkdtempSync(join(tmpdir(), 'mtty-del-run-'));
  try {
    saveDelegateMeta('s2', { id: 'del-2', session: 's2', harness: 'claude', role: 'Fix bug', head: 'Fix the login bug', done: false, pid: process.pid, startedAt: 1 }, root);
    saveDelegateMeta('s2', { id: 'del-3', session: 's2', harness: 'claude', role: 'Other', head: 'Write docs', done: false, pid: process.pid, startedAt: 2 }, root);
    const line = JSON.stringify({ type: 'assistant', message: { content: [{ type: 'tool_use', id: 'toolu_1', name: 'mcp__phone__delegate', input: { prompt: 'Fix the login bug\nin auth.js', role: 'Fix bug' } }] } });
    assert.equal(findDelegate('s2', 'toolu_1', line, root)?.id, 'del-2');
    assert.equal(findDelegate('s2', 'toolu_9', line, root), null);
  } finally { rmSync(root, { recursive: true, force: true }); }
});

test('findDelegate: 4 parallel mcp_phone_delegate calls with shared prefix do not hijack sibling markers or collide on head', () => {
  const root = mkdtempSync(join(tmpdir(), 'mtty-del-par-'));
  try {
    const sharedPrefix = 'Investigate the repository carefully.\nRead every relevant module and report findings.\n';
    const prompts = [
      `${sharedPrefix}Target 1: "auth"\tcheck\\tokens\rand sessions`,
      `${sharedPrefix}Target 2: "billing"\tcheck\\invoices`,
      `${sharedPrefix}Target 3: "sync"\tcheck\\conflicts`,
      `${sharedPrefix}Target 4: "ui"\tcheck\\cards`,
    ];
    const metas = prompts.map((p, i) => ({
      id: `del-p${i + 1}`,
      session: 's-par',
      harness: 'claude',
      role: `Worker ${i + 1}`,
      head: promptHead(p),
      promptHash: promptHash(p),
      done: i === 1, // call #2 finished first
      pid: i === 1 ? undefined : process.pid,
      startedAt: 100 + i,
      endedAt: i === 1 ? 200 : null,
    }));
    for (const m of metas) saveDelegateMeta('s-par', m, root);

    const toolUses = prompts.map((p, i) => ({
      type: 'tool_use',
      id: `toolu_p${i + 1}`,
      name: 'mcp_phone_delegate',
      input: { harness: 'claude', role: `Worker ${i + 1}`, prompt: p },
    }));
    const transcript = [
      JSON.stringify({ type: 'assistant', message: { role: 'assistant', content: toolUses } }),
      // Only call #2 has a tool_result marker so far, placed right next to the tool_use line.
      JSON.stringify({
        type: 'user',
        message: { role: 'user', content: [{ type: 'tool_result', tool_use_id: 'toolu_p2', content: '[mtty-delegate:del-p2:claude]\nDone' }] },
      }),
    ].join('\n');

    assert.equal(findDelegate('s-par', 'toolu_p1', transcript, root)?.id, 'del-p1');
    assert.equal(findDelegate('s-par', 'toolu_p2', transcript, root)?.id, 'del-p2');
    assert.equal(findDelegate('s-par', 'toolu_p3', transcript, root)?.id, 'del-p3');
    assert.equal(findDelegate('s-par', 'toolu_p4', transcript, root)?.id, 'del-p4');
  } finally { rmSync(root, { recursive: true, force: true }); }
});

test('findDelegate: resolves timed-out MCP call (error tool_result without marker) to finished delegate on disk', () => {
  const root = mkdtempSync(join(tmpdir(), 'mtty-del-timeout-'));
  try {
    const prompt = 'Run full audit\non "server.js" and \\utils\\';
    saveDelegateMeta('s-to', {
      id: 'del-old',
      session: 's-to',
      harness: 'codex',
      role: 'Audit',
      head: promptHead(prompt),
      promptHash: promptHash(prompt),
      done: true,
      startedAt: 100,
      endedAt: 150,
    }, root);
    saveDelegateMeta('s-to', {
      id: 'del-new',
      session: 's-to',
      harness: 'codex',
      role: 'Audit',
      head: promptHead(prompt),
      promptHash: promptHash(prompt),
      done: true,
      startedAt: 200,
      endedAt: 300,
    }, root);

    const transcript = [
      JSON.stringify({
        type: 'assistant',
        message: { role: 'assistant', content: [{ type: 'tool_use', id: 'toolu_to', name: 'mcp_phone_delegate', input: { harness: 'codex', role: 'Audit', prompt } }] },
      }),
      JSON.stringify({
        type: 'user',
        message: { role: 'user', content: [{ type: 'tool_result', tool_use_id: 'toolu_to', is_error: true, content: 'MCP error -32001: Request timed out after 180s' }] },
      }),
    ].join('\n');

    // No marker in tool_result, delegate is done=true on disk -> resolves to newest finished match.
    assert.equal(findDelegate('s-to', 'toolu_to', transcript, root)?.id, 'del-new');

    // When a running delegate also matches, running (!done) wins over finished.
    saveDelegateMeta('s-to', {
      id: 'del-run',
      session: 's-to',
      harness: 'codex',
      role: 'Audit',
      head: promptHead(prompt),
      promptHash: promptHash(prompt),
      done: false,
      pid: process.pid,
      startedAt: 150,
    }, root);
    assert.equal(findDelegate('s-to', 'toolu_to', transcript, root)?.id, 'del-run');
  } finally { rmSync(root, { recursive: true, force: true }); }
});

test('findDelegate: Bash mtty-delegate falls back to role + 200-char normalized head', () => {
  const root = mkdtempSync(join(tmpdir(), 'mtty-del-bash-'));
  try {
    const shared = 'Inspect the database layer and check every query builder call across all modules in the workspace ';
    const p1 = `${shared}specifically looking at migrations/001.sql`;
    const p2 = `${shared}specifically looking at migrations/002.sql`;
    saveDelegateMeta('s-bash', {
      id: 'del-b1', session: 's-bash', harness: 'claude', role: 'Check 001',
      head: promptHead(p1), promptHash: promptHash(p1), done: false, pid: process.pid, startedAt: 10,
    }, root);
    saveDelegateMeta('s-bash', {
      id: 'del-b2', session: 's-bash', harness: 'claude', role: 'Check 002',
      head: promptHead(p2), promptHash: promptHash(p2), done: false, pid: process.pid, startedAt: 20,
    }, root);
    const transcript = JSON.stringify({
      type: 'assistant',
      message: {
        role: 'assistant',
        content: [
          { type: 'tool_use', id: 'toolu_b1', name: 'Bash', input: { command: `mtty-delegate claude --role "Check 001" "${p1}"`, description: 'Run 1' } },
          { type: 'tool_use', id: 'toolu_b2', name: 'Bash', input: { command: `mtty-delegate claude --role "Check 002" "${p2}"`, description: 'Run 2' } },
        ],
      },
    });
    assert.equal(findDelegate('s-bash', 'toolu_b1', transcript, root)?.id, 'del-b1');
    assert.equal(findDelegate('s-bash', 'toolu_b2', transcript, root)?.id, 'del-b2');
  } finally { rmSync(root, { recursive: true, force: true }); }
});
