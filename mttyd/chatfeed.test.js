import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createFeed } from './chatfeed.js';

// A fake reader: each read sends the messages of the next step. forget() makes the next read start again with a reset.
function fakeReader(steps) {
  const made = { reads: 0, forgets: 0 };
  const make = out => {
    let n = 0;
    const read = () => { made.reads++; for (const m of steps[n++] || []) out(m); };
    read.forget = () => { made.forgets++; n = 0; };
    return read;
  };
  return { make, made };
}
const timers = { setInterval: () => 1, clearInterval: () => {} };
const state = (visible = true) => () => ({ session: 's', window: 'claude', cwd: '/x', visible });
const chat = (items, reset = false) => ({ t: 'chat', items, ...(reset ? { reset: true, available: true } : {}) });

test('two links share one reader, and a late link gets the replay', () => {
  const { make, made } = fakeReader([
    [chat([{ id: 'u1', kind: 'user', text: 'hi' }], true), { t: 'usage', usage: { model: 'a' } }],
    [chat([{ id: 'live', kind: 'text', text: 'h' }])],
    [chat([{ id: 'live', kind: 'text', text: 'hel' }])],
    [chat([{ id: 't1', kind: 'tool', name: 'Bash' }]), { t: 'working', working: { detail: null } }],
  ]);
  const feed = createFeed(make, { timers });
  const a = [], b = [];
  feed.join(m => a.push(m), state());
  for (let i = 0; i < 4; i++) feed.read();
  feed.join(m => b.push(m), state());
  assert.equal(made.reads, 4);
  assert.equal(made.forgets, 0);
  // The replay: one reset with the items, the newest live text only, then the newest usage and working.
  assert.deepEqual(b.map(m => m.t === 'chat' ? m.items.map(i => i.text || i.id).join() : m.t), ['hi,hel,t1', 'usage', 'working']);
  assert.equal(b[0].reset, true);
  assert.equal(a.length, 6);
});

test('a live text before a tool call stays in the replay', () => {
  const { make } = fakeReader([
    [chat([], true)], [chat([{ id: 'live', kind: 'text', text: 'a' }])], [chat([{ id: 't1', kind: 'tool' }])], [chat([{ id: 'live', kind: 'text', text: 'b' }])],
  ]);
  const feed = createFeed(make, { timers });
  feed.join(() => {}, state());
  for (let i = 0; i < 4; i++) feed.read();
  const b = [];
  feed.join(m => b.push(m), state());
  assert.deepEqual(b.map(m => m.items.map(i => i.text || i.id).join()), ['a,t1,b']);
});

test('a replay that is too long makes the reader send the whole chat again', () => {
  const { make, made } = fakeReader([[chat([{ id: '0' }], true)], [chat([{ id: '1' }, { id: '2' }])], [chat([{ id: '3' }])]]);
  const feed = createFeed(make, { timers, maxItems: 2 });
  feed.join(() => {}, state());
  feed.read(); feed.read();
  const b = [];
  feed.join(m => b.push(m), state());
  assert.equal(b.length, 1); // 2 items after the reset: still in the cap, in one reset
  assert.deepEqual(b[0].items.map(i => i.id), ['0', '1', '2']);
  feed.read();
  const c = [];
  feed.join(m => c.push(m), state());
  assert.equal(c.length, 0);
  assert.equal(made.forgets, 1);
});

test('the feed stops when its last link leaves; a hidden link reads slowly', () => {
  let tickFn = null, cleared = false;
  const { make, made } = fakeReader([]);
  const feed = createFeed(make, { timers: { setInterval: f => { tickFn = f; return 7; }, clearInterval: t => { cleared = t === 7; } } });
  const ra = () => {}, rb = () => {};
  feed.join(ra, state(false));
  for (let i = 0; i < 10; i++) tickFn();
  assert.equal(made.reads, 1);
  feed.join(rb, state(true));
  for (let i = 0; i < 10; i++) tickFn();
  assert.equal(made.reads, 11);
  assert.equal(feed.leave(ra), false);
  assert.equal(feed.leave(rb), true);
  assert.equal(cleared, true);
});

// User bug (2026-11-27): a switch to a chat that a reader already followed got its old reset and then each later item as a message
// of its own. The app drew each one: rows went away and came back one by one, and the list jumped for seconds.
test('the replay is one reset message, so the app draws the chat once', () => {
  const { make } = fakeReader([[{ ...chat([{ id: 'u1' }], true), session: 's' }], [chat([{ id: 'r1' }])], [chat([{ id: 't1' }, { id: 't1r' }])]]);
  const feed = createFeed(make, { timers });
  feed.join(() => {}, state());
  for (let i = 0; i < 3; i++) feed.read();
  const b = [];
  feed.join(m => b.push(m), state());
  const chats = b.filter(m => m.t === 'chat');
  assert.equal(chats.length, 1);
  assert.deepEqual({ ...chats[0], items: chats[0].items.map(i => i.id) }, { t: 'chat', reset: true, available: true, session: 's', items: ['u1', 'r1', 't1', 't1r'] });
});
