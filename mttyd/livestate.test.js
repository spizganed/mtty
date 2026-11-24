// Run: node --test mttyd/livestate.test.js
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

const fresh = () => ({ sig: 'null' });

test('liveStep: a spinner sends the working row once, and again when its retry line changes', () => {
  const st = fresh();
  const status = { detail: null };
  assert.deepEqual(liveStep(st, { busy: true, status }), [{ t: 'working', working: { detail: null } }]);
  assert.deepEqual(liveStep(st, { busy: true, status }), []);
  const next = { detail: 'Retrying 3/10: Connection error · next try in 5 s' };
  assert.deepEqual(liveStep(st, { busy: true, status: next }), [{ t: 'working', working: next }]);
});

test('liveStep: a finished turn clears the working row once', () => {
  const st = { sig: 'Thinking|1' };
  assert.deepEqual(liveStep(st, { busy: false }), [{ t: 'working', working: null }]);
  assert.deepEqual(liveStep(st, { busy: false }), []);
});
