// Run: node --test mttyd/stores.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { claudeLast, codexLast, eachLineBack, firstCodexRollout, firstOpencodeChat, hermesFollow, opencodeLast, piLast, uniqueChats, claudeLastReply, claudeTurnOrigin, acpListedChats } from './stores.js';

const setup = () => {
  const dir = mkdtempSync(join(tmpdir(), 'stores-test-'));
  return { dir, done: () => rmSync(dir, { recursive: true, force: true }) };
};
const jsonl = rows => rows.map(r => (typeof r === 'string' ? r : JSON.stringify(r))).join('\n');

test('eachLineBack gives the lines from the end, also across chunks, and stops when asked', () => {
  const t = setup();
  const file = join(t.dir, 'a.jsonl');
  const long = 'x'.repeat(300 * 1024); // longer than one chunk
  writeFileSync(file, `first\n${long}\nlast\n`);
  const seen = [];
  eachLineBack(file, l => { seen.push(l.length > 20 ? 'long' : l); return false; });
  assert.deepEqual(seen, ['last', 'long', 'first']);
  const one = [];
  eachLineBack(file, l => { one.push(l); return true; });
  assert.deepEqual(one, ['last']);
  t.done();
});

test('claudeLast: the model of the last assistant message and the effort of the last request', () => {
  const t = setup();
  const file = join(t.dir, 'c.jsonl');
  writeFileSync(file, jsonl([
    { type: 'api-request', params: { model: 'claude-sonnet-5-5', output_config: { effort: 'low' } } },
    { type: 'assistant', message: { model: 'claude-sonnet-5-5', content: [] } },
    { type: 'api-request', params: { model: 'claude-opus-5-5', output_config: { effort: 'medium' } } },
    { type: 'assistant', message: { model: 'claude-opus-5-5', content: [] } },
    { type: 'assistant', message: { model: '<synthetic>', content: [] } },
    '{"type":"assistant","mess', // half written
  ]));
  assert.deepEqual(claudeLast(file), { model: 'claude-opus-5-5', effort: 'medium' });
  t.done();
});

test('claudeLast: an old transcript with no request lines has a model and no effort; a missing file has neither', () => {
  const t = setup();
  const file = join(t.dir, 'c.jsonl');
  writeFileSync(file, jsonl([{ type: 'user', message: { content: 'hi' } }, { type: 'assistant', message: { model: 'claude-haiku-5-5' } }]));
  assert.deepEqual(claudeLast(file), { model: 'claude-haiku-5-5', effort: null });
  assert.deepEqual(claudeLast(join(t.dir, 'none.jsonl')), { model: null, effort: null });
  t.done();
});

test('codexLast: the last turn_context, with the effort in either place', () => {
  const t = setup();
  const file = join(t.dir, 'r.jsonl');
  writeFileSync(file, jsonl([
    { type: 'turn_context', payload: { model: 'gpt-old', effort: 'low' } },
    { type: 'turn_context', payload: { model: 'gpt-6-luna', collaboration_mode: { settings: { reasoning_effort: 'high' } } } },
    { type: 'event_msg', payload: { type: 'token_count' } },
  ]));
  assert.deepEqual(codexLast(file), { model: 'gpt-6-luna', effort: 'high' });
  t.done();
});

test('piLast: the last model change and thinking level', () => {
  const t = setup();
  const file = join(t.dir, 'p.jsonl');
  writeFileSync(file, jsonl([
    { type: 'session', cwd: '/root' },
    { type: 'model_change', provider: 'opencode-go', modelId: 'old' },
    { type: 'thinking_level_change', thinkingLevel: 'high' },
    { type: 'model_change', provider: 'opencode-go', modelId: 'beam-free' },
    { type: 'message', message: { role: 'user', content: 'hi' } },
  ]));
  assert.deepEqual(piLast(file), { model: 'opencode-go/beam-free', effort: 'high' });
  const msg = join(t.dir, 'm.jsonl');
  writeFileSync(msg, jsonl([{ type: 'message', message: { role: 'assistant', provider: 'deepseek', model: 'v4' } }]));
  assert.deepEqual(piLast(msg), { model: 'deepseek/v4', effort: null });
  t.done();
});

test('opencodeLast: 2.x session_message with a variant, and the old message table', () => {
  const db = new DatabaseSync(':memory:');
  db.exec('CREATE TABLE session_message (id TEXT, session_id TEXT, seq INTEGER, type TEXT, data TEXT)');
  const add = (seq, type, data) => db.prepare('INSERT INTO session_message VALUES (?, ?, ?, ?, ?)').run(`m${seq}`, 'ses_a', seq, type, JSON.stringify(data));
  add(1, 'assistant', { model: { id: 'big-pickle', providerID: 'opencode', variant: 'default' } });
  add(2, 'assistant', { model: { id: 'claude-haiku-5-5', providerID: 'opencode-go', variant: 'high' } });
  add(3, 'idle', { outcome: 'succeeded' });
  assert.deepEqual(opencodeLast(db, 'ses_a'), { model: 'opencode-go/claude-haiku-5-5', effort: 'high' });
  assert.deepEqual(opencodeLast(db, 'ses_none'), { model: null, effort: null });
  const old = new DatabaseSync(':memory:');
  old.exec('CREATE TABLE message (id TEXT, session_id TEXT, time_created INTEGER, data TEXT)');
  old.prepare('INSERT INTO message VALUES (?, ?, ?, ?)').run('m1', 'ses_b', 1, JSON.stringify({ role: 'assistant', providerID: 'opencode', modelID: 'big-pickle' }));
  assert.deepEqual(opencodeLast(old, 'ses_b'), { model: 'opencode/big-pickle', effort: null });
});


test('firstCodexRollout: the first rollout of the folder after the window start, not one of another window', () => {
  const root = mkdtempSync(join(tmpdir(), 'codex-sessions-'));
  const day = join(root, '2026', '11', '16');
  mkdirSync(day, { recursive: true });
  const id = n => `0000000${n}-aaaa-bbbb-cccc-dddddddddddd`;
  const add = (n, cwd, at) => writeFileSync(join(day, `rollout-2026-11-16T10-00-0${n}-${id(n)}.jsonl`), JSON.stringify({ type: 'session_meta', payload: { id: id(n), cwd, timestamp: new Date(at).toISOString() } }) + '\n');
  const start = Date.parse('2026-11-16T10:00:00Z');
  add(1, '/p', start - 60000); // an old chat of the folder
  add(2, '/p', start + 1000); // the window's own chat
  add(3, '/p', start + 9000); // a `codex exec` that the agent ran later in the folder
  add(4, '/q', start + 500); // another folder
  assert.equal(firstCodexRollout(root, '/p', start - 5000), join(day, `rollout-2026-11-16T10-00-02-${id(2)}.jsonl`));
  // A second window in the same folder: the first chat belongs to the first window.
  assert.equal(firstCodexRollout(root, '/p', start - 5000, new Set([id(2)])), join(day, `rollout-2026-11-16T10-00-03-${id(3)}.jsonl`));
  assert.equal(firstCodexRollout(root, '/none', start), null);
  rmSync(root, { recursive: true, force: true });
});

test('hermesFollow: a terminal goes on after /new and after a compression, not into another window', () => {
  const db = new DatabaseSync(':memory:');
  db.exec('CREATE TABLE sessions (id TEXT, created_source TEXT, cwd TEXT, started_at REAL, ended_at REAL, end_reason TEXT, parent_session_id TEXT)');
  const add = (...v) => db.prepare('INSERT INTO sessions VALUES (?, ?, ?, ?, ?, ?, ?)').run(...v);
  add('a', 'cli', '/p', 100, 200, 'new_session', null);
  add('b', 'cli', '/p', 200, 300, 'compression', null);
  add('b2', 'cli', '/p', 301, null, null, 'b');
  add('x', 'cli', '/p', 205, null, null, null); // another window
  add('o', 'cli', '/p', 100, null, null, null);
  assert.equal(hermesFollow(db, 'a', '/p', new Set(['x'])), 'b2');
  assert.equal(hermesFollow(db, 'o', '/p'), 'o');
  assert.equal(hermesFollow(db, 'a', '/other'), 'a'); // another folder: no follow
});

test('firstOpencodeChat: no chat before the window start, none while the start is unknown', () => {
  const db = new DatabaseSync(':memory:');
  db.exec('CREATE TABLE session_v2 (id TEXT, parent_id TEXT, directory TEXT, time_created INTEGER)');
  const add = (...v) => db.prepare('INSERT INTO session_v2 VALUES (?, ?, ?, ?)').run(...v);
  add('old', null, '/p', 100); add('mine', null, '/p', 1000); add('sub', 'mine', '/p', 1001); add('other', null, '/p', 1002);
  assert.equal(firstOpencodeChat(db, '/p', 900)?.id, 'mine');
  assert.equal(firstOpencodeChat(db, '/p', 900, new Set(['mine']))?.id, 'other');
  assert.equal(firstOpencodeChat(db, '/p', Infinity), undefined);
  assert.equal(firstOpencodeChat(db, '/q', 0), undefined);
});

test('uniqueChats keeps the newest copy of a chat that two Claude Code accounts hold', () => {
  const list = [
    { id: 'a', harness: 'claude', modified: 3 },
    { id: 'b', harness: 'codex', modified: 2 },
    { id: 'a', harness: 'claude-second', modified: 1 },
    { id: 'a', harness: 'codex', modified: 0 },
  ];
  const family = h => (h.harness.startsWith('claude') ? 'claude' : h.harness);
  assert.deepEqual(uniqueChats(list, family).map(h => `${h.harness}:${h.id}`), ['claude:a', 'codex:b', 'codex:a']);
});

test('claudeLastReply reads the last main reply, not a subagent (T-30)', () => {
  const { dir, done } = setup();
  const f = join(dir, 'c.jsonl');
  writeFileSync(f, jsonl([
    { type: 'assistant', message: { content: [{ type: 'text', text: 'first' }] } },
    { type: 'assistant', message: { content: [{ type: 'text', text: 'BACKGROUND' }, { type: 'tool_use', name: 'x' }] } },
    { type: 'assistant', isSidechain: true, message: { content: [{ type: 'text', text: 'sub' }] } },
    { type: 'user', message: { content: 'ok' } },
  ]));
  assert.equal(claudeLastReply(f), 'BACKGROUND');
  done();
});

test('agyFolders and agyTime read the conversation index of Antigravity', async () => {
  const { agyFolders, agyTime } = await import('./stores.js');
  assert.deepEqual(agyFolders('["file:///tmp/a%20b/","file:///root","http://x"]'), ['/tmp/a b', '/root']);
  assert.deepEqual(agyFolders('nope'), []);
  assert.deepEqual(agyFolders('{"a":1}'), []);
  assert.equal(agyTime('2026-11-20 03:51:01.227928738+00:00'), Date.parse('2026-11-20T03:51:01.227Z'));
  assert.equal(agyTime('2026-11-20T20:50:34Z'), Date.parse('2026-11-20T20:50:34Z'));
  assert.equal(agyTime('2026-11-20 21:50:34+01:00'), Date.parse('2026-11-20T20:50:34Z'));
  assert.equal(agyTime(''), 0);
  assert.equal(agyTime(null), 0);
});

test('codexLastReply: the last_agent_message of the last task_complete', async () => {
  const { codexLastReply } = await import('./stores.js');
  const dir = mkdtempSync(join(tmpdir(), 'cxr-'));
  const f = join(dir, 'r.jsonl');
  const ev = (type, extra = {}) => JSON.stringify({ type: 'event_msg', payload: { type, ...extra } });
  writeFileSync(f, [ev('task_complete', { last_agent_message: 'first' }), ev('task_started'), ev('task_complete', { last_agent_message: ' second ' })].join('\n') + '\n');
  assert.equal(codexLastReply(f), 'second');
  writeFileSync(f, ev('task_started') + '\n');
  assert.equal(codexLastReply(f), null);
  assert.equal(codexLastReply(null), null);
  rmSync(dir, { recursive: true, force: true });
});

test('acpListedChats: History entries of an agent session list, without the chats that have a bridge transcript', () => {
  const list = acpListedChats('grok', [
    { sessionId: 'a1', cwd: '/p', title: '  Fix   the bug ', updatedAt: '2026-11-24T03:00:00Z' },
    { sessionId: 'b2', cwd: '/q' },
    { sessionId: 'known' },
    { sessionId: 'bad id;rm' },
  ], id => id === 'known', 5);
  assert.deepEqual(list, [
    { file: 'acp:grok', harness: 'grok', id: 'a1', modified: Date.parse('2026-11-24T03:00:00Z'), entry: { cwd: '/p', title: 'Fix the bug' } },
    { file: 'acp:grok', harness: 'grok', id: 'b2', modified: 5, entry: { cwd: '/q', title: 'Chat from outside mtty' } },
  ]);
});

test('claudeTurnOrigin names who started the last turn', () => {
  const { dir, done } = setup();
  const f = join(dir, 'o.jsonl');
  const tn = '<task-notification><summary>x</summary></task-notification>';
  writeFileSync(f, jsonl([
    { type: 'user', message: { content: 'hi' } },
    { type: 'assistant', message: { content: [{ type: 'text', text: 'a' }] } },
    { type: 'attachment', attachment: { type: 'queued_command', origin: { kind: 'task-notification' }, prompt: tn } },
    { type: 'assistant', message: { content: [{ type: 'tool_use', name: 'x' }] } },
    { type: 'user', message: { content: [{ type: 'tool_result', content: 'ok' }] } },
  ]));
  assert.equal(claudeTurnOrigin(f), 'task-notification');
  writeFileSync(f, jsonl([{ type: 'user', message: { content: tn } }, { type: 'assistant', message: { content: [] } }]));
  assert.equal(claudeTurnOrigin(f), 'task-notification');
  writeFileSync(f, jsonl([{ type: 'user', message: { content: 'hi' } }]));
  assert.equal(claudeTurnOrigin(f), 'human');
  done();
});
