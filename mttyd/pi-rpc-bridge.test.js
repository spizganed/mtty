// The bridge for chat-only pi and Oh My Pi, against a fake `pi --mode rpc` (fixtures/fake-pi.mjs).
import test from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtempSync, readFileSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createInterface } from 'node:readline';
import { imagesOf, lfRecords, modelRef, streamOf, uiAnswer, uiQuestions } from './pi-rpc-bridge.mjs';

const here = dirname(fileURLToPath(import.meta.url));

test('modelRef, imagesOf and lfRecords', () => {
  assert.deepEqual(modelRef('opencode/deepseek/v4'), { provider: 'opencode', modelId: 'deepseek/v4' });
  assert.equal(modelRef('nomodel'), null);
  assert.equal(modelRef('/x'), null);
  assert.deepEqual(imagesOf([{ type: 'text', text: 'hi' }, { type: 'image', source: { type: 'path', path: '/a.jpg', media_type: 'image/jpeg' } }, { type: 'image', source: { type: 'path', path: '/gone' } }],
    p => { if (p === '/gone') throw new Error('gone'); return 'QUJD'; }), [{ type: 'image', data: 'QUJD', mimeType: 'image/jpeg' }]);
  const got = [];
  const feed = lfRecords(l => got.push(l));
  feed('{"a":"x\u2028y"}\r\n{"b"'); feed(':1}\n\n');
  assert.deepEqual(got, ['{"a":"x\u2028y"}', '{"b":1}'], 'only LF ends a record');
});

test('uiQuestions and uiAnswer: the dialogs of pi extensions as the question form', () => {
  const sel = { id: 'u1', method: 'select', title: 'Pick', options: ['A', 'B'] };
  assert.deepEqual(uiQuestions(sel)[0].options.map(o => o.label), ['A', 'B']);
  assert.deepEqual(uiAnswer(sel, { behavior: 'allow', updatedInput: { answers: { Pick: 'B' } } }), { type: 'extension_ui_response', id: 'u1', value: 'B' });
  assert.deepEqual(uiAnswer(sel, { behavior: 'deny' }), { type: 'extension_ui_response', id: 'u1', cancelled: true });
  const conf = { id: 'u2', method: 'confirm', title: 'Clear?', message: 'All goes.' };
  assert.equal(uiQuestions(conf)[0].question, 'Clear?\nAll goes.');
  assert.deepEqual(uiAnswer(conf, { behavior: 'allow', updatedInput: { answers: { 'Clear?\nAll goes.': 'No' } } }), { type: 'extension_ui_response', id: 'u2', confirmed: false });
  const input = { id: 'u3', method: 'input', title: 'Name' };
  assert.deepEqual(uiQuestions(input)[0].options, []);
  assert.deepEqual(uiAnswer(input, { behavior: 'allow', updatedInput: { answers: { Name: 'Kot' } } }), { type: 'extension_ui_response', id: 'u3', value: 'Kot' });
  assert.equal(uiQuestions({ method: 'notify' }), null);
});

test('streamOf: a run is one turn; a message ends the live block; the cost adds up; an error and an abort end the turn', () => {
  const st = { busy: false, cost: 0, contextWindow: 1000, model: 'p/m', error: null };
  const types = evs => evs.flatMap(e => streamOf(e, st)).map(o => o.type === 'stream_event' ? o.event.type : o.type);
  assert.deepEqual(types([{ type: 'agent_start' }, { type: 'agent_start' }]), ['message_start'], 'a retry is no new turn');
  assert.deepEqual(types([{ type: 'message_update', assistantMessageEvent: { type: 'text_delta', delta: 'x' } }, { type: 'message_end', message: { role: 'user' } },
    { type: 'message_end', message: { role: 'assistant', usage: { input: 3, cost: { total: 0.5 } } } }]), ['content_block_delta', 'assistant']);
  const end = streamOf({ type: 'agent_settled', aborted: false }, st);
  assert.deepEqual([end[0].total_cost_usd, end[0].is_error, end[0].modelUsage['p/m'].contextWindow], [0.5, false, 1000]);
  assert.deepEqual(streamOf({ type: 'agent_settled' }, st), [], 'no turn runs: no result');
  streamOf({ type: 'agent_start' }, st);
  streamOf({ type: 'message_end', message: { role: 'assistant', stopReason: 'error', errorMessage: '429' } }, st);
  const err = streamOf({ type: 'agent_settled', aborted: true }, st)[0];
  assert.deepEqual([err.is_error, err.result, err.stop_reason], [true, '429', 'cancelled']);
});

// Every bridge ends after the tests, also after a failed assert: a live one keeps the test file open.
const bridges = [];
test.after(() => { for (const p of bridges) p.kill(); });

function bridge(env = {}) {
  const dir = mkdtempSync(join(tmpdir(), 'pirpc-'));
  const p = spawn('node', [join(here, 'pi-rpc-bridge.mjs')], { cwd: dir, env: { ...process.env, MTTY_PI_SCRIPT: join(here, 'fixtures', 'fake-pi.mjs'), MTTY_PI_SESSIONS: join(dir, 'sess'), MTTY_TRANSCRIPT_DIR: dir, ...env } });
  let err = '';
  p.stderr.on('data', d => { err += d; });
  const seen = [];
  createInterface({ input: p.stdout }).on('line', l => seen.push(JSON.parse(l)));
  const waitFor = (f, from = 0) => new Promise((res, rej) => { const t0 = Date.now(); const t = setInterval(() => { const m = seen.slice(from).find(f); if (m) { clearInterval(t); res(m); } else if (Date.now() - t0 > 5000) { clearInterval(t); rej(new Error(`timeout; seen ${JSON.stringify(seen).slice(0, 800)}; err ${err}`)); } }, 15); });
  const put = o => p.stdin.write(JSON.stringify(o) + '\n');
  const user = (text, extra = []) => put({ type: 'user', message: { role: 'user', content: [{ type: 'text', text }, ...extra] } });
  bridges.push(p);
  return { p, dir, seen, waitFor, put, user, err: () => err };
}

test('the pi bridge: init, a turn with live text and an image, the model, the thinking level and the slash commands', async () => {
  const b = bridge({ MTTY_PI_MODEL: 'prov/m1', MTTY_PI_THINKING: 'high', MTTY_PI_CONTINUE: '1' });
  const init = await b.waitFor(m => m.subtype === 'init');
  assert.deepEqual([init.session_id, init.model, init.effort], ['s1.jsonl', 'prov/m1', 'medium']);
  assert.ok(init.slash_commands.some(c => c.name === 'skill:review'));
  assert.equal(init.slash_commands.filter(c => c.name === 'model').length, 1, 'the own command wins');
  assert.match(b.err(), /ARGS \["--mode","rpc","--session-dir",".*sess","--model","prov\/m1","--thinking","high","-c"\]/);
  const img = join(b.dir, 'a.png');
  writeFileSync(img, 'PNG');
  b.user('hello', [{ type: 'image', source: { type: 'path', path: img, media_type: 'image/png' } }]);
  const res = await b.waitFor(m => m.type === 'result');
  const kinds = b.seen.slice(0, b.seen.indexOf(res)).map(o => o.type === 'stream_event' ? o.event.delta?.type || o.event.type : o.type);
  assert.deepEqual(kinds.filter(k => k !== 'system' && k !== 'control_response'), ['message_start', 'thinking_delta', 'content_block_start', 'text_delta', 'assistant']);
  assert.match(b.seen.find(o => o.event?.delta?.type === 'text_delta').event.delta.text, /^echo hello 1 image\u2028end$/);
  assert.equal(res.total_cost_usd, 0.25);
  // The pills of the app.
  b.put({ type: 'control_request', request_id: 'r1', request: { subtype: 'set_model', model: 'prov2/m9' } });
  b.put({ type: 'control_request', request_id: 'r2', request: { subtype: 'set_effort', effort: 'low' } });
  await b.waitFor(m => m.subtype === 'status' && m.effort === 'low');
  assert.match(b.err(), /CMD .*"type":"set_model","provider":"prov2","modelId":"m9"/);
  // A slash command of the bridge writes its reply to the notes and ends with a result that counts no turn.
  const before = b.seen.length;
  b.user('/status');
  await b.waitFor(m => m.type === 'result', before);
  const notes = readFileSync(join(b.dir, 's1.jsonl.jsonl'), 'utf8').trim().split('\n').map(l => JSON.parse(l));
  assert.equal(notes[0].message.content, '/status');
  assert.match(notes[1].message.content[0].text, /Model: prov2\/m9/);
  assert.ok(!b.seen.slice(before).some(m => m.event?.type === 'message_start'));
  b.user('/new');
  await b.waitFor(m => m.subtype === 'init' && m.session_id === 's2.jsonl');
  b.p.kill();
});

test('the pi bridge: a dialog of an extension, a stop, a steer and a failed turn', async () => {
  const b = bridge();
  await b.waitFor(m => m.subtype === 'init');
  b.user('ask me');
  const req = await b.waitFor(m => m.type === 'control_request');
  assert.equal(req.request.tool_name, 'AskUserQuestion');
  b.put({ type: 'control_response', response: { request_id: req.request_id, response: { behavior: 'allow', updatedInput: { ...req.request.input, answers: { 'Pick one': 'B' } } } } });
  await b.waitFor(m => m.event?.delta?.text === 'picked B');
  await b.waitFor(m => m.type === 'result');
  let n = b.seen.length;
  b.user('wait here');
  b.user('and also this'); // at once, before pi reports agent_start: still a steer
  await new Promise(r => setTimeout(r, 200));
  assert.match(b.err(), /CMD .*"message":"and also this","streamingBehavior":"steer"/);
  b.put({ type: 'control_request', request_id: 'stop', request: { subtype: 'interrupt' } });
  const stopped = await b.waitFor(m => m.type === 'result', n);
  assert.equal(stopped.stop_reason, 'cancelled');
  n = b.seen.length;
  b.user('fail now');
  const failed = await b.waitFor(m => m.type === 'result', n);
  assert.deepEqual([failed.is_error, failed.result], [true, '429: limit']);
  b.p.kill();
});

test('the pi bridge: a pi that hangs at the start ends with its error text', async () => {
  // The start window must hold a node start of the fake pi under a full parallel test run on a phone (over 600 ms seen), and stay under the 5 s of waitFor.
  const b = bridge({ FAKE_PI_HANG: '1', MTTY_PI_START_MS: '2500' });
  const r = await b.waitFor(m => m.type === 'result');
  assert.equal(r.is_error, true);
  assert.match(r.result, /^pi did not start: [\s\S]*not found[\s\S]*zen\/y/);
  await new Promise(res => b.p.on('exit', res));
});

test('signInError: a login error gets the Sign In text, another error stays', async () => {
  const { signInError } = await import('./pi-rpc-bridge.mjs');
  assert.equal(signInError('No API key found for anthropic', 'pi'), 'pi is not signed in. Tap Sign In.\nNo API key found for anthropic');
  assert.equal(signInError('401 Unauthorized', 'Oh My Pi').startsWith('Oh My Pi is not signed in.'), true);
  assert.equal(signInError('Model not found', 'pi'), 'Model not found');
});
