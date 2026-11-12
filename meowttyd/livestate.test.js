// Run: node --test meowttyd/livestate.test.js
import test from 'node:test';
import assert from 'node:assert/strict';
import { createBusyHold, dialogGone, hasDialogFoot, notifyStale, screenState } from './livestate.js';

test('screenState: spinner, mode line and Claude shells', () => {
  const s = screenState('✢ Thinking… (4s · ↓ 253 tokens)\n⏵⏵ auto mode on', 'claude', true);
  assert.equal(s.busy, true);
  assert.equal(s.mode, 'auto');
  assert.equal(screenState('idle', 'claude', true).busy, false);
  assert.equal(screenState('idle', 'claude', true).mode, null);
});

test('screenState: Codex is busy on "Working (3s", not on a dots picture', () => {
  assert.equal(screenState('Working (3s • esc to interrupt)', 'codex', false).busy, true);
  assert.equal(screenState('⠋', 'codex', false).busy, false);
  assert.equal(screenState('idle', 'codex', false).shells, 0);
});

test('busy hold: a window stays busy for 2.5 s after the last spinner', () => {
  let t = 1000;
  const hold = createBusyHold(2500, () => t);
  assert.equal(hold.steady('a', true), true);
  t += 2000;
  assert.equal(hold.steady('a', false), true); // one blank capture in a redraw
  t += 600;
  assert.equal(hold.steady('a', false), false); // 2.6 s since the spinner: the turn ended
});

test('busy hold: sessions are separate, a new session is idle, forget resets', () => {
  let t = 5000;
  const hold = createBusyHold(2500, () => t);
  hold.steady('a', true);
  assert.equal(hold.steady('b', false), false);
  assert.equal(hold.steady('a', false), true);
  hold.forget('a');
  assert.equal(hold.steady('a', false), false);
});

test('dialogGone: the first 3 s give the dialog time to show', () => {
  assert.equal(dialogGone(1000, 3000, 'no dialog'), false);
  assert.equal(dialogGone(1000, 4500, 'no dialog'), true);
  assert.equal(dialogGone(1000, 4500, 'Esc to cancel'), false);
});

test('hasDialogFoot: only the last 3 lines count', () => {
  assert.equal(hasDialogFoot('a\nb\nEsc to cancel\n\n'), true);
  assert.equal(hasDialogFoot('Esc to cancel\n1\n2\n3\n4'), false);
  assert.equal(hasDialogFoot('Enter to confirm'), true);
});

test('notifyStale: only a hook note with no footer and past the grace time', () => {
  assert.equal(notifyStale(null, false, 9000), false);
  assert.equal(notifyStale({ at: 1000 }, false, 9000), true);
  assert.equal(notifyStale({ at: 1000 }, true, 9000), false);
  assert.equal(notifyStale({ at: 8000 }, false, 9000), false);
});

import { liveStep } from './livestate.js';

const fresh = () => ({ text: null, sig: 'null' });

test('liveStep: a spinner sends the working row once, and again when it changes', () => {
  const st = fresh();
  const status = { verb: 'Thinking', elapsedMs: 4000, tokens: 253 };
  assert.deepEqual(liveStep(st, { busy: true, status, text: null }), [{ t: 'working', working: status }]);
  assert.deepEqual(liveStep(st, { busy: true, status, text: null }), []);
  const next = { ...status, tokens: 300 };
  assert.deepEqual(liveStep(st, { busy: true, status: next, text: null }), [{ t: 'working', working: next }]);
});

test('liveStep: streamed text goes to the chat once', () => {
  const st = fresh();
  const out = liveStep(st, { busy: true, status: null, text: 'Hello there' });
  assert.deepEqual(out, [{ t: 'chat', items: [{ id: 'live', kind: 'text', text: 'Hello there' }] }]);
  assert.deepEqual(liveStep(st, { busy: true, status: null, text: 'Hello there' }), []);
});

test('liveStep: text that the transcript answer already has is not sent again', () => {
  const st = fresh();
  // The screen shows Markdown as plain text: "**Done**" shows as "Done".
  assert.deepEqual(liveStep(st, { busy: true, status: null, text: 'Done', answer: '**Done**' }), []);
});

test('liveStep: a finished turn clears the working row and puts the answer back', () => {
  const st = { text: 'partial', sig: 'Thinking|1' };
  const item = { id: 'a1', kind: 'text', text: 'Full answer' };
  assert.deepEqual(liveStep(st, { busy: false, lastItem: item }), [{ t: 'working', working: null }, { t: 'chat', items: [item] }]);
  assert.deepEqual(liveStep(st, { busy: false, lastItem: item }), []);
});

test('liveStep: a finished turn with no live text and no answer sends only the working clear', () => {
  const st = { text: null, sig: 'x|1' };
  assert.deepEqual(liveStep(st, { busy: false }), [{ t: 'working', working: null }]);
});
