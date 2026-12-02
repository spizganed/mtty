// Run: node --test mttyd/headless.test.js
// The stream of a headless Claude Code (`claude -p --output-format stream-json`), shaped as in Claude Code 2.1.319.
import test from 'node:test';
import assert from 'node:assert/strict';
import { controlRequest, cronTools, permissionAnswer, streamParser, userMessage } from './headless.js';

const line = o => JSON.stringify(o);
const items = l => (JSON.parse(l).type === 'assistant' ? [{ id: 'a1', kind: 'text', text: JSON.parse(l).message.content[0].text }] : []);

test('headless: a turn goes busy on the first delta and idle on the result', () => {
  const p = streamParser(items);
  p.feed(line({ type: 'system', subtype: 'init', session_id: 's1', model: 'claude-haiku-5-5', permissionMode: 'default', slash_commands: ['compact'] }));
  assert.equal(p.state.model, 'claude-haiku-5-5');
  assert.equal(p.state.busy, false);
  p.feed(line({ type: 'stream_event', event: { type: 'message_start' } }));
  assert.equal(p.state.busy, true);
  const r = p.feed(line({ type: 'result', total_cost_usd: 0.004, usage: { input_tokens: 5 } }));
  assert.equal(p.state.busy, false);
  assert.equal(r.done, true);
  assert.equal(p.state.cost, 0.004);
});

test('headless: text deltas grow one live item, the assistant line replaces it', () => {
  const p = streamParser(items);
  p.feed(line({ type: 'stream_event', event: { type: 'content_block_start', content_block: { type: 'text' } } }));
  p.feed(line({ type: 'stream_event', event: { type: 'content_block_delta', delta: { type: 'text_delta', text: 'Hel' } } }));
  const second = p.feed(line({ type: 'stream_event', event: { type: 'content_block_delta', delta: { type: 'text_delta', text: 'lo' } } }));
  assert.deepEqual(second.items, [{ id: 'live', kind: 'text', text: 'Hello' }]);
  const done = p.feed(line({ type: 'assistant', message: { content: [{ type: 'text', text: 'Hello' }], usage: { input_tokens: 9 } } }));
  assert.equal(done.items[0].id, 'a1');
  assert.deepEqual(p.state.lastUsage, { input_tokens: 9 });
});

test('headless: a can_use_tool request waits in pending until it is cancelled', () => {
  const p = streamParser(items);
  p.feed(line({ type: 'control_request', request_id: 'r1', request: { subtype: 'can_use_tool', tool_name: 'Bash', input: { command: 'ls' }, permission_suggestions: [] } }));
  assert.equal(p.state.pending.get('r1').tool, 'Bash');
  p.feed(line({ type: 'control_cancel_request', request_id: 'r1' }));
  assert.equal(p.state.pending.size, 0);
});

test('headless: a failed result is an error item', () => {
  const p = streamParser(items);
  const r = p.feed(line({ type: 'result', is_error: true, result: 'Credit balance is too low', uuid: 'u9' }));
  assert.deepEqual(r.items, [{ id: 'err-u9', kind: 'error', text: 'Credit balance is too low' }]);
});

test('headless: messages for the process', () => {
  assert.deepEqual(userMessage('hi').message.content, [{ type: 'text', text: 'hi' }]);
  assert.equal(userMessage('', [{ mime: 'image/png', data: 'AA' }]).message.content[0].source.media_type, 'image/png');
  assert.equal(controlRequest('x', { subtype: 'interrupt' }).request.subtype, 'interrupt');
  const allow = permissionAnswer('r1', { behavior: 'allow', updatedInput: { a: 1 } });
  assert.deepEqual(allow.response.response, { behavior: 'allow', updatedInput: { a: 1 } });
  assert.equal(allow.response.request_id, 'r1');
  assert.equal(permissionAnswer('r1', { behavior: 'deny' }).response.response.message, 'Denied in the app');
});

test('headless: the title line of garbage does not throw', () => {
  const p = streamParser(items);
  assert.deepEqual(p.feed('not json'), { items: [] });
});

test('headless: a rate limit event gives the plan limits as the status line does', () => {
  const p = streamParser(items);
  p.feed(line({ type: 'rate_limit_event', rate_limit_info: { unifiedWindows: { five_hour: { utilization: 0.16, resetsAt: 100 }, seven_day: { utilization: 0.664, resetsAt: 200 } } } }));
  assert.deepEqual(p.state.limits, { fiveHour: { used_percentage: 16, resets_at: 100 }, sevenDay: { used_percentage: 66, resets_at: 200 }, extra: [] });
  assert.ok(Date.now() - p.state.limitsAt < 1000); // the time of the numbers, for the merge with the poll
  p.feed(line({ type: 'rate_limit_event', rate_limit_info: { unifiedWindows: { window_43200: { utilization: 0.04, resetsAt: 9, label: '30 days' } } } }));
  assert.deepEqual(p.state.limits.extra, [{ label: '30 days', used_percentage: 4, resets_at: 9 }]);
});

test('headless: a background shell counts until it ends', () => {
  const p = streamParser(items);
  p.feed(line({ type: 'system', subtype: 'task_started', task_id: 'b1', tool_use_id: 't1', task_type: 'local_bash', is_backgrounded: true }));
  p.feed(line({ type: 'system', subtype: 'task_started', task_id: 'f1', tool_use_id: 't2', task_type: 'local_bash', is_backgrounded: false }));
  assert.deepEqual([...p.state.bg], [['b1', 't1']]); // a foreground command is no background shell
  p.feed(line({ type: 'result', total_cost_usd: 0 }));
  assert.equal(p.state.bg.size, 1); // a shell outlives its turn
  p.feed(line({ type: 'system', subtype: 'task_updated', task_id: 'f1', patch: { is_backgrounded: true } }));
  assert.equal(p.state.bg.size, 2); // a command that moves to the background counts
  p.feed(line({ type: 'system', subtype: 'task_updated', task_id: 'b1', patch: { status: 'completed' } }));
  p.feed(line({ type: 'system', subtype: 'task_notification', task_id: 'f1', status: 'killed' }));
  assert.equal(p.state.bg.size, 0);
});

test('headless: the lifecycle of a message is kept by its uuid', () => {
  const p = streamParser(items);
  p.feed(line({ type: 'command_lifecycle', command_uuid: 'u1', state: 'queued' }));
  assert.equal(p.state.cmd.get('u1'), 'queued');
  p.feed(line({ type: 'command_lifecycle', command_uuid: 'u1', state: 'cancelled' }));
  assert.equal(p.state.cmd.get('u1'), 'cancelled');
  assert.equal(userMessage('hi', [], 'u2').uuid, 'u2');
});

test('headless: a subagent reply does not change the usage or the cache TTL', () => {
  const p = streamParser(items);
  const reply = (usage, parent) => line({ type: 'assistant', parent_tool_use_id: parent, message: { content: [{ type: 'text', text: 'x' }], usage } });
  p.feed(reply({ input_tokens: 9, cache_creation: { ephemeral_1h_input_tokens: 4 } }, null));
  p.feed(reply({ input_tokens: 99, cache_creation: { ephemeral_5m_input_tokens: 40 } }, 'toolu_1'));
  assert.equal(p.state.lastUsage.input_tokens, 9);
  assert.equal(p.state.cacheTtl, '1h');
});

test('headless: a replayed local command (set_model) does not start a turn (T-05)', () => {
  const p = streamParser(items);
  p.feed(line({ type: 'user', message: { role: 'user', content: '<local-command-stdout>Set model to `claude-sonnet-5-5`</local-command-stdout>' }, isReplay: true }));
  p.feed(line({ type: 'control_response', response: { subtype: 'success', request_id: 'model-1' } }));
  assert.equal(p.state.busy, false);
});

test('headless: Stop with no reply started clears busy; Stop during a reply waits for the result', () => {
  const p = streamParser(items);
  p.feed(line({ type: 'user', message: { role: 'user', content: 'hi' } }));
  assert.equal(p.state.busy, true);
  p.feed(line({ type: 'control_response', response: { subtype: 'success', request_id: 'stop-1', response: { still_queued: [] } } }));
  assert.equal(p.state.busy, false);
  p.feed(line({ type: 'user', message: { role: 'user', content: 'again' } }));
  p.feed(line({ type: 'stream_event', event: { type: 'message_start' } }));
  p.feed(line({ type: 'control_response', response: { subtype: 'success', request_id: 'stop-2' } }));
  assert.equal(p.state.busy, true);
  p.feed(line({ type: 'result', subtype: 'error_during_execution', is_error: false }));
  assert.equal(p.state.busy, false);
});

test('headless: each failed result counts, so the same error twice is two errors (T-24)', () => {
  const p = streamParser(items);
  const fail = line({ type: 'result', subtype: 'error', is_error: true, result: 'Internal error: turn failed: 429' });
  p.feed(fail);
  assert.equal(p.state.errors, 1);
  p.feed(fail);
  assert.equal(p.state.errors, 2);
  assert.ok(p.state.errorAt > 0);
});

test('headless: a result ends the questions of its turn, also on a read from the start (T-39)', () => {
  const p = streamParser(items);
  p.feed(line({ type: 'control_request', request_id: '7', request: { subtype: 'can_use_tool', tool_name: 'Bash', input: { command: 'date' } } }));
  assert.equal(p.state.pending.size, 1);
  p.feed(line({ type: 'result', subtype: 'success', is_error: false, result: '' }));
  assert.equal(p.state.pending.size, 0);
});

test('headless: turns count only real turns, and the reply is the last main text', () => {
  const p = streamParser(() => []);
  const start = () => p.feed(line({ type: 'stream_event', event: { type: 'message_start' } }));
  const say = (text, extra = {}) => p.feed(line({ type: 'assistant', message: { role: 'assistant', content: [{ type: 'text', text }] }, ...extra }));
  // A bridge slash command: a result with no turn.
  p.feed(line({ type: 'result', subtype: 'success', result: '' }));
  assert.equal(p.state.turns, 0);
  start(); say('First answer'); say('from the subagent', { parent_tool_use_id: 't1' });
  p.feed(line({ type: 'assistant', message: { role: 'assistant', content: [{ type: 'tool_use', id: 't2', name: 'Bash', input: {} }] } }));
  p.feed(line({ type: 'result', subtype: 'success' }));
  assert.equal(p.state.turns, 1);
  assert.equal(p.state.reply, 'First answer');
  // A turn that the user stopped does not count.
  start(); p.feed(line({ type: 'result', subtype: 'success', stop_reason: 'cancelled' }));
  assert.equal(p.state.turns, 1);
  // A new user message clears the reply of the turn before.
  p.feed(line({ type: 'user', message: { role: 'user', content: 'next' } }));
  assert.equal(p.state.reply, '');
  // A turn with no text (only tools) has no reply: the reply of the turn before does not come back.
  say('old'); p.feed(line({ type: 'result', subtype: 'success' }));
  start(); p.feed(line({ type: 'result', subtype: 'success' }));
  assert.equal(p.state.reply, '');
});

test('jsonLine: U+2028 and U+2029 go escaped, so a line reader keeps the message whole', async () => {
  const { jsonLine } = await import('./headless.js');
  const l = jsonLine({ text: 'a\u2028b\u2029c' });
  assert.ok(!l.includes('\u2028') && !l.includes('\u2029'));
  assert.ok(l.endsWith('\n') && l.indexOf('\n') === l.length - 1);
  assert.equal(JSON.parse(l).text, 'a\u2028b\u2029c');
});

test('headless: api_retry sets the retry until the next output of the turn', () => {
  const p = streamParser(() => []);
  p.feed(line({ type: 'stream_event', event: { type: 'message_start' } }));
  p.feed(line({ type: 'system', subtype: 'api_retry', attempt: 2, max_retries: 3, error: '529' }));
  assert.deepEqual(p.state.retry, { attempt: 2, max: 3, error: '529', cause: '529', until: null });
  p.feed(line({ type: 'stream_event', event: { type: 'content_block_delta', delta: { type: 'text_delta', text: 'x' } } }));
  assert.equal(p.state.retry, null);
  p.feed(line({ type: 'system', subtype: 'api_retry', attempt: 1 }));
  p.feed(line({ type: 'result', subtype: 'error', is_error: true, result: 'gave up' }));
  assert.equal(p.state.retry, null);
});

test('tool_progress: the live output of a running command, gone at its end and at the end of the turn', () => {
  const p = streamParser(() => []);
  p.feed(JSON.stringify({ type: 'tool_progress', tool_use_id: 't1', output: 'one\n' }));
  assert.deepEqual(p.state.toolLive, { id: 't1', text: 'one\n' });
  p.feed(JSON.stringify({ type: 'tool_progress', tool_use_id: 't1', done: true }));
  assert.equal(p.state.toolLive, null);
  p.feed(JSON.stringify({ type: 'tool_progress', tool_use_id: 't2', output: 'x' }));
  p.feed(JSON.stringify({ type: 'result', subtype: 'success' }));
  assert.equal(p.state.toolLive, null);
});

test('plainError keeps the prefix and the most specific message of a JSON provider error', async () => {
  const { plainError } = await import('./headless.js');
  const raw = 'Internal error: turn failed: 429: {"message":"Provider returned error","code":429,"metadata":{"raw":"m:free is temporarily rate-limited upstream.","provider_name":"X"}}';
  assert.equal(plainError(raw), 'Internal error: turn failed: 429: m:free is temporarily rate-limited upstream.');
  assert.equal(plainError('{"error":{"message":"Bad key"}}'), 'Bad key');
  assert.equal(plainError('The turn failed'), 'The turn failed');
  assert.equal(plainError('see {not json'), 'see {not json');
});

test('retryCause names why a request goes again', async () => {
  const { retryCause } = await import('./headless.js');
  assert.equal(retryCause({ error_status: null, error: 'unknown' }), 'No connection to the service');
  assert.equal(retryCause({ error_status: 429, error: 'rate_limit' }), 'Rate limited');
  assert.equal(retryCause({ error_status: 529, error: 'server_error' }), 'The service is overloaded');
  assert.equal(retryCause({ error_status: 502, error: 'server_error' }), 'Server error 502');
  assert.equal(retryCause({ attempt: 2, error: 'fetch failed: ECONNRESET' }), 'fetch failed: ECONNRESET');
  assert.equal(retryCause({ attempt: 2 }), null);
});

test('a chat-only retry shows its cause and the wait in the working line', async () => {
  const { headlessWorking } = await import('./usage.js');
  const now = 1_000_000;
  const st = { busy: true, since: now - 12_000, tokens: 0, retry: { attempt: 2, max: 10, cause: 'No connection to the service', until: now + 4_200 } };
  const { working } = headlessWorking(st, now);
  assert.equal(working.detail, 'Retry 2/10: No connection to the service · next try in 5 s');
  assert.equal(headlessWorking({ busy: true, since: now }, now).working.detail, null);
});

test('the retry line of a Claude Code screen becomes one short line', async () => {
  const { retryLine } = await import('./parsers.js');
  const screen = '✻ Cascading… (12s · ↓ 1.0k tokens)\n  ⎿  API Error (Connection error.) · Retrying in 5 seconds… (attempt 3/10)\n';
  assert.equal(retryLine(screen), 'Retrying 3/10: Connection error · next try in 5 s');
  assert.equal(retryLine('✻ Cascading… (12s)'), null);
});

test('a silent chat-only turn says how long the service gives no answer, but not while a tool runs', async () => {
  const { headlessWorking, STALL_MS } = await import('./usage.js');
  const now = 5_000_000;
  const base = { busy: true, since: now - 60_000, tokens: 0, pending: new Map(), running: new Set() };
  assert.equal(headlessWorking({ ...base, lastAt: now - STALL_MS - 25_000 }, now).working.detail, 'No answer from the service for 45 s');
  assert.equal(headlessWorking({ ...base, lastAt: now - 5_000 }, now).working.detail, null);
  // A message that the agent never took: the time counts from the message, not from the last line of the old turn.
  const untaken = { ...base, lastAt: now - 600_000, sentAt: now - STALL_MS - 5_000 };
  assert.match(headlessWorking(untaken, now).working.detail, /^No answer since your message for 25 s/);
  assert.equal(headlessWorking({ ...untaken, sentAt: now - 5_000 }, now).working.detail, null);
  assert.equal(headlessWorking({ ...base, lastAt: now - 60_000, running: new Set(['t1']) }, now).working.detail, null);
  assert.equal(headlessWorking({ ...base, lastAt: now - 60_000, pending: new Map([['r', {}]]) }, now).working.detail, null);
});

test('the parser keeps the tool calls that run and the time of the last line', () => {
  const p = streamParser(() => []);
  p.feed(line({ type: 'assistant', message: { role: 'assistant', content: [{ type: 'tool_use', id: 't1', name: 'Bash', input: {} }] } }));
  assert.deepEqual([...p.state.running], ['t1']);
  assert.ok(p.state.lastAt > 0);
  p.feed(line({ type: 'user', message: { role: 'user', content: [{ type: 'tool_result', tool_use_id: 't1', content: 'ok' }] } }));
  assert.equal(p.state.running.size, 0);
});

test('an ACP bridge names the tool call that runs: no silence line while a long tool runs (Hermes Bash, 2026-11-25)', async () => {
  const { headlessWorking, STALL_MS } = await import('./usage.js');
  const p = streamParser(items);
  p.feed(line({ type: 'stream_event', event: { type: 'message_start' } }));
  p.feed(line({ type: 'system', subtype: 'tool_started', tool_use_id: 'b1' }));
  const later = p.state.lastAt + STALL_MS + 11_000;
  assert.equal(headlessWorking(p.state, later).working.detail, null);
  p.feed(line({ type: 'system', subtype: 'tool_ended', tool_use_id: 'b1' }));
  assert.equal(headlessWorking(p.state, p.state.lastAt + STALL_MS + 11_000).working.detail, 'No answer from the service for 31 s');
});

test('headless: a monitor is a background task, a scheduled job lasts until CronDelete or its one fire', () => {
  const p = streamParser(items);
  p.feed(line({ type: 'system', subtype: 'task_started', task_id: 'm1', tool_use_id: 'tm', task_type: 'local_bash', is_backgrounded: true, description: 'watch log' }));
  assert.deepEqual([...p.state.bg.values()], ['tm']);
  const made = (tool, r) => line({ type: 'user', message: { role: 'user', content: [{ type: 'tool_result', tool_use_id: tool, content: 'Scheduled' }] }, tool_use_result: r });
  p.feed(made('tc1', { id: 'j1', humanSchedule: '4,19,34,49 * * * *', recurring: true, nextFireAt: 10 }));
  p.feed(made('tc2', { id: 'j2', humanSchedule: 'once', recurring: false, nextFireAt: 100 }));
  assert.deepEqual(cronTools(p.state, 50), ['tc1', 'tc2']);
  assert.deepEqual(cronTools(p.state, 150), ['tc1']); // the one-shot job fired
  p.feed(line({ type: 'assistant', message: { role: 'assistant', content: [{ type: 'tool_use', id: 'td', name: 'CronDelete', input: { id: 'j1' } }] } }));
  assert.deepEqual(cronTools(p.state, 50), ['tc2']);
});

test('headless: the answer to a model change sets the model, also when mttyd reads the stream again', () => {
  const p = streamParser(items);
  p.feed(line({ type: 'system', subtype: 'init', session_id: 's1', model: 'claude-sonnet-5-5' }));
  p.feed(line({ type: 'control_response', response: { subtype: 'success', request_id: 'model-1', response: { model: 'claude-opus-5-5' } } }));
  assert.equal(p.state.model, 'claude-opus-5-5');
  p.feed(line({ type: 'control_response', response: { subtype: 'error', request_id: 'model-2', error: 'no' } }));
  assert.equal(p.state.model, 'claude-opus-5-5');
});

test('headless: a bridge that only streams its text still gives the last reply', () => {
  const p = streamParser(items);
  p.feed(line({ type: 'stream_event', event: { type: 'message_start' } }));
  p.feed(line({ type: 'stream_event', event: { type: 'content_block_delta', delta: { type: 'text_delta', text: 'pear' } } }));
  p.feed(line({ type: 'result', result: '' }));
  assert.equal(p.state.reply, 'pear');
});

test('a bridge frame names a background shell and a timer: both show as background tasks (Antigravity)', async () => {
  const { streamParser, cronTools } = await import('./headless.js');
  const p = streamParser(() => []);
  p.feed(JSON.stringify({ type: 'system', subtype: 'task_started', task_id: 'c/task-1', tool_use_id: 't1', task_type: 'local_bash', is_backgrounded: true }));
  p.feed(JSON.stringify({ type: 'system', subtype: 'cron_scheduled', id: 'task2', task_id: 'c/task-2', tool_use_id: 't2', once: true, next: Date.now() + 60_000 }));
  p.feed(JSON.stringify({ type: 'system', subtype: 'cron_scheduled', id: 'task3', task_id: 'c/task-3', tool_use_id: 't3', once: false, next: 0 }));
  assert.deepEqual([...p.state.bg.values()], ['t1']);
  assert.deepEqual(cronTools(p.state), ['t2', 't3']);
  p.feed(JSON.stringify({ type: 'system', subtype: 'task_notification', task_id: 'c/task-1', status: 'stopped' }));
  assert.equal(p.state.bg.size, 0);
  // cron_cancelled removes by id or task_id; KillShell shell_id removes matching cron
  p.feed(JSON.stringify({ type: 'system', subtype: 'cron_cancelled', id: 'c/task-3' }));
  assert.deepEqual(cronTools(p.state), ['t2']);
  p.feed(JSON.stringify({ type: 'assistant', message: { role: 'assistant', content: [{ type: 'tool_use', id: 'tk', name: 'KillShell', input: { shell_id: 'c/task-2' } }] } }));
  assert.deepEqual(cronTools(p.state), []);
});
