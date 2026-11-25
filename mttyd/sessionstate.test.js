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
  assert.deepEqual(Object.keys(data), ['home']);
  const back = queuesFromFile(data);
  assert.deepEqual(back.list, [['home', queues.get('home')]]);
  assert.equal(back.seq, 25); // the next queue id is q26: no id of a restored message comes again
  assert.deepEqual(queuesFromFile(null), { list: [], seq: 0 });
  assert.deepEqual(queuesFromFile({ a: 'bad', b: [{ id: 'q1' }] }), { list: [], seq: 0 });
});
