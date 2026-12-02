// Run: node --test mttyd/sessionstate.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { createLinkGate, createSessionStores } from './sessionstate.js';

test('forget clears a session from every store, by name and by window key', () => {
  const stores = createSessionStores();
  const queues = stores.store();
  const resume = stores.store();
  queues.set('a', [1]);
  queues.set('b', [2]);
  resume.set('a.opencode', 'x');
  resume.set('a.opencode.123', 'y');
  resume.set('b.opencode', 'z');
  stores.forget('a');
  assert.deepEqual([...queues.keys()], ['b']);
  assert.deepEqual([...resume.keys()], ['b.opencode']);
});

test('forget does not touch a session whose name only starts the same', () => {
  const stores = createSessionStores();
  const m = stores.store();
  m.set('s1', 1);
  m.set('s10', 2);
  stores.forget('s1');
  assert.deepEqual([...m.keys()], ['s10']);
});

test('forget of an unknown session does nothing', () => {
  const stores = createSessionStores();
  const m = stores.store();
  m.set('a', 1);
  stores.forget('zzz');
  assert.equal(m.size, 1);
});

test('the link gate lets each link read on its own time', () => {
  const gate = createLinkGate();
  const a = {}, b = {};
  assert.equal(gate.enter(a, 700, 1000), true);
  assert.equal(gate.enter(b, 700, 1100), true, 'a read of another link does not block this one');
  assert.equal(gate.enter(a, 700, 1800), false, 'a read of the link still runs');
  gate.leave(a);
  assert.equal(gate.enter(a, 700, 1500), false, 'the wait has not passed');
  assert.equal(gate.enter(a, 700, 1700), true);
});

test('the queue file keeps the queue of mttyd across a restart, not the queue of Claude Code (crash of 2026-11-25)', async () => {
  const { queueFileData, queuesFromFile } = await import('./sessionstate.js');
  const queues = new Map([['home', [{ id: 'q24', text: 'red text', files: [] }, { id: 'q25', text: 'usage too', cid: 'c1', files: [] }]], ['cc', [{ id: 'q3', text: 'x', claude: true }]]]);
  const data = JSON.parse(JSON.stringify(queueFileData(queues)));
  assert.deepEqual(Object.keys(data), ['home']); // a terminal message of Claude Code has no uuid: the screen check owns its chip
  const back = queuesFromFile(data);
  assert.deepEqual(back.list, [['home', queues.get('home')]]);
  assert.equal(back.seq, 25); // the next queue id is q26: no id of a restored message comes again
  assert.deepEqual(queuesFromFile(null), { list: [], seq: 0 });
  assert.deepEqual(queuesFromFile({ a: 'bad', b: [{ id: 'q1' }] }), { list: [], seq: 0 });
});

test('pipeFresh: an old pipe of an earlier run with the same name is not ready (scheduled chat ENOENT)', async () => {
  const { pipeFresh } = await import('./sessionstate.js');
  const { mkdtempSync, writeFileSync, utimesSync } = await import('node:fs');
  const { tmpdir } = await import('node:os');
  const { join } = await import('node:path');
  const d = mkdtempSync(join(tmpdir(), 'mtty-pipe-'));
  const sf = join(d, 'digest.claude_b.json');
  const since = Date.now();
  assert.equal(pipeFresh(sf, since), false); // no pipe yet
  writeFileSync(`${sf}.in`, '');
  writeFileSync(`${sf}.stream`, '');
  const old = (since - 60_000) / 1000;
  utimesSync(`${sf}.in`, old, old);
  assert.equal(pipeFresh(sf, since), false); // the pipe of the run before
  utimesSync(`${sf}.in`, since / 1000, since / 1000);
  assert.equal(pipeFresh(sf, since), true);
});

test('a chat-only send marks the turn busy only after the write to the pipe', async () => {
  const { readFileSync } = await import('node:fs');
  const src = readFileSync(new URL('./server.js', import.meta.url), 'utf8');
  // Every user message write: no "busy = true" in the lines before it, and markSent after it.
  for (const m of src.matchAll(/headlessWrite\(hl, userMessage\(/g)) {
    const before = src.slice(Math.max(0, m.index - 400), m.index);
    const after = src.slice(m.index, m.index + 300);
    assert.doesNotMatch(before, /state\.busy = true/);
    assert.match(after, /markSent\(hl\)/);
  }
});

test('a message that was in the write when mttyd stopped comes back as a normal queued message', async () => {
  const { queueFileData, queuesFromFile } = await import('./sessionstate.js');
  const queues = new Map([['s', [{ id: 'q4', text: 'hi', cid: 'c1', sending: true }, { id: 'q5', text: 'two' }]]]);
  const back = queuesFromFile(JSON.parse(JSON.stringify(queueFileData(queues))));
  assert.deepEqual(back.list, [['s', [{ id: 'q4', text: 'hi', cid: 'c1' }, { id: 'q5', text: 'two' }]]]);
  assert.equal(back.seq, 5);
});

test('the sends of one session go one after the other, a retry of a cid on its way waits for it', async () => {
  const { createSendChain } = await import('./sessionstate.js');
  const log = [];
  let busy = false;
  const chain = createSendChain(new Map(), async (s, cid, text, ms) => {
    log.push(`${s}:${text}:${busy ? 'saw busy' : 'idle'}`);
    busy = true;
    await new Promise(r => setTimeout(r, ms));
  });
  const a = chain.send('s', 'c1', 'one', 50);
  const b = chain.send('s', 'c2', 'two', 1);
  const retry = chain.send('s', 'c1', 'one again', 1);
  assert.equal(retry, a);
  assert.ok(chain.inflight('c1'));
  await Promise.all([a, b, retry]);
  assert.deepEqual(log, ['s:one:idle', 's:two:saw busy']);
  assert.equal(chain.inflight('c1'), false);
});

test('a failed send does not stop the next send of the session', async () => {
  const { createSendChain } = await import('./sessionstate.js');
  const chain = createSendChain(new Map(), async (s, cid, text) => { if (text === 'bad') throw new Error('no'); return text; });
  await assert.rejects(chain.send('s', 'c1', 'bad'), /no/);
  assert.equal(await chain.send('s', 'c2', 'good'), 'good');
});

test('a user line takes the cid of the message with its words, a reload gets the same cid', async () => {
  const { createCidMatcher } = await import('./sessionstate.js');
  const m = createCidMatcher();
  m.sent('s', 'c1', 'Hello   there');
  m.sent('s', 'c2', 'look at this');
  assert.equal(m.cidOf('s', 'u9', 'something else'), undefined);
  assert.equal(m.cidOf('s', 'u1', 'hello there'), 'c1');
  assert.equal(m.cidOf('s', 'u1', 'hello there'), 'c1');
  assert.equal(m.cidOf('s', 'u2', 'look at this @/tmp/mtty-attach/a.png'), 'c2');
  assert.equal(m.cidOf('t', 'u1', 'hello there'), undefined);
});

test('a durable map comes back after a restart', async () => {
  const { createDurableMaps } = await import('./sessionstate.js');
  const disk = new Map();
  const io = { read: f => JSON.parse(disk.get(f) ?? '{}'), write: (f, t) => disk.set(f, t) };
  const a = createDurableMaps('f', io);
  const cids = a.map('cids', new Map());
  cids.set('c1', false); cids.set('c2', true); cids.delete('c1');
  a.flush();
  const b = createDurableMaps('f', io);
  assert.deepEqual([...b.map('cids', new Map())], [['c2', true]]);
});

test('a chat-only message in the queue of Claude Code stays across a restart of mttyd (eaten messages of 2026-11-28)', async () => {
  const { queueFileData, queuesFromFile } = await import('./sessionstate.js');
  const queues = new Map([['mtty', [{ id: 'q7', text: 'change it', claude: true, uuid: 'u1' }]]]);
  const back = queuesFromFile(JSON.parse(JSON.stringify(queueFileData(queues))));
  assert.deepEqual(back.list, [['mtty', [{ id: 'q7', text: 'change it', claude: true, uuid: 'u1', restored: true }]]]);
});

test('a queued message goes in when the agent is idle, also when no look saw the turn end (stuck Antigravity queue)', async () => {
  const { drainDue, DRAIN_QUIET_MS } = await import('./sessionstate.js');
  const q = [{ id: 'q1', text: 'next' }];
  const idle = { ready: true, busy: false, prompt: null, login: false, headless: true };
  // the turn ended between two looks
  assert.equal(drainDue({ q, s: idle, was: { busy: true } }), true);
  // a turn shorter than the poll: no look saw it busy
  assert.equal(drainDue({ q, s: idle, was: { busy: false } }), true);
  // the turn ended with an open question at that look; the later look sends
  assert.equal(drainDue({ q, s: { ...idle, prompt: { question: 'ok?' } }, was: { busy: true } }), false);
  assert.equal(drainDue({ q, s: idle, was: { busy: false } }), true);
  // Antigravity headless closes open ask_question / plan prompts on user message, so queued messages drain
  assert.equal(drainDue({ q, s: { ...idle, window: 'antigravity', prompt: { kind: 'form', form: [] } }, was: { busy: false } }), true);
  assert.equal(drainDue({ q, s: { ...idle, window: 'antigravity', busy: true, prompt: { kind: 'form', form: [] } }, was: { busy: true } }), false);
  // still working, not ready, login: no
  assert.equal(drainDue({ q, s: { ...idle, busy: true }, was: { busy: true } }), false);
  assert.equal(drainDue({ q, s: { ...idle, ready: false }, was: { busy: false } }), false);
  assert.equal(drainDue({ q, s: { ...idle, login: true }, was: { busy: false } }), false);
});

test('only one queued message is in the write; Claude Code messages and an empty queue never drain', async () => {
  const { drainDue } = await import('./sessionstate.js');
  const idle = { ready: true, busy: false, prompt: null, headless: true };
  assert.equal(drainDue({ q: [{ id: 'q1', sending: true }, { id: 'q2' }], s: idle, was: { busy: true } }), false);
  assert.equal(drainDue({ q: [{ id: 'q1', claude: true }], s: idle, was: { busy: true } }), false);
  assert.equal(drainDue({ q: undefined, s: idle, was: { busy: true } }), false);
});

test('a terminal waits for its spinner after a queued send before the next one', async () => {
  const { drainDue, DRAIN_QUIET_MS } = await import('./sessionstate.js');
  const q = [{ id: 'q2', text: 'two' }];
  const term = { ready: true, busy: false, prompt: null, headless: false };
  assert.equal(drainDue({ q, s: term, was: { busy: false }, now: 1000, sentAt: 1000 - DRAIN_QUIET_MS + 1 }), false);
  assert.equal(drainDue({ q, s: term, was: { busy: false }, now: 1000, sentAt: 1000 - DRAIN_QUIET_MS }), true);
  // the end of a seen turn is immediate
  assert.equal(drainDue({ q, s: term, was: { busy: true }, now: 1000, sentAt: 999 }), true);
});
