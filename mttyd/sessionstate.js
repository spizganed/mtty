// The state that mttyd keeps for each session lives in a few Maps. Their keys are the session name,
// or "<session>.<harness>..." for a window. This module owns them: when a session ends, one call clears them all.
// (tmux does not allow "." in a session name, so "<session>." never matches another session.)
import { existsSync, statSync } from 'node:fs';

export function createSessionStores() {
  const stores = [];
  return {
    /** A Map that [forget] clears. */
    store() {
      const m = new Map();
      stores.push(m);
      return m;
    },
    /** Removes everything that was kept for [session]. */
    forget(session) {
      for (const m of stores) for (const k of [...m.keys()]) if (k === session || String(k).startsWith(`${session}.`)) m.delete(k);
    },
  };
}

/**
 * The read gate of a poll that each link (each app connection) runs on its own: a link may read when no read of it runs and
 * its last read began [ms] or more ago.
 */
export function createLinkGate() {
  const last = new WeakMap();
  const busy = new WeakSet();
  return {
    /** True when [link] may read now. It marks the read of [link] as begun. */
    enter(link, ms, now = Date.now()) {
      if (busy.has(link) || now - (last.get(link) ?? -Infinity) < ms) return false;
      busy.add(link);
      last.set(link, now);
      return true;
    },
    /** The read of [link] ended. */
    leave(link) { busy.delete(link); },
  };
}

/**
 * The queues in the queue file: { session: [message] }. A message in the queue of Claude Code (claude: true) stays in the file
 * only with its uuid (chat only): the stream that mttyd reads again after a restart says when Claude Code took it. A terminal
 * message has no uuid, and its chip goes with the screen check.
 */
const keptInFile = x => !x.claude || typeof x.uuid === 'string';
export function queueFileData(queues) {
  const out = {};
  for (const [s, q] of queues) { const own = q.filter(keptInFile); if (own.length) out[s] = own; }
  return out;
}

/** A terminal shows its spinner a moment after a send: no second queued message goes in sooner than this after one. */
export const DRAIN_QUIET_MS = 8000;

/**
 * True when the next message of the mttyd queue of a session must go in now. [q] is the queue, [s] the session as the watcher
 * sees it, [was] its state at the last look, [sentAt] when the last queued message went in.
 * A turn that ends is one cause. It is not the only one: a poll misses a turn that is shorter than its interval, and a turn that
 * ends with an open question (s.prompt) ends at a look that must not send. So an idle agent with a message in its queue sends
 * it, whatever the last look saw. Only one queued message is in the write at a time.
 */
export function drainDue({ q, s, was, now = Date.now(), sentAt = 0 }) {
  if (!q?.some(x => !x.claude && !x.sending) || q.some(x => x.sending)) return false;
  // Antigravity closes open ask_question / plan cards when a user message arrives (acp-bridge.mjs), so queued messages drain.
  const blocked = s.prompt && !(s.headless && s.window === 'antigravity');
  if (was?.busy && !s.busy && !blocked) return true;
  if (!s.ready || s.busy || blocked || s.login) return false;
  // Chat only: busy is set by the write itself and cleared by the result, so idle is exact. A terminal needs a moment.
  return !!s.headless || now - sentAt >= DRAIN_QUIET_MS;
}

/** The queues from the queue file (any JSON): the sessions with their messages, and the highest number of a queue id (q<n>). */
export function queuesFromFile(data) {
  const list = [];
  let seq = 0;
  for (const [s, q] of Object.entries(data && typeof data === 'object' ? data : {})) {
    const own = (Array.isArray(q) ? q : []).filter(x => x && typeof x.text === 'string' && typeof x.id === 'string' && keptInFile(x));
    if (!own.length) continue;
    // A message that was in the write when mttyd stopped goes again after the restart. A message of the queue of Claude Code is
    // marked restored: when the stream no longer knows its uuid (a new run of the agent), it is gone.
    list.push([s, own.map(({ sending, ...x }) => (x.claude ? { ...x, restored: true } : x))]);
    for (const x of own) seq = Math.max(seq, Number(x.id.slice(1)) || 0);
  }
  return { list, seq };
}

/**
 * The input pipe of a chat-only run (`<sf>.in`) exists, was made at [since] or later (1 s of slack: the window can be faster
 * than the caller), and the output file is there. The window command removes the pipe of an earlier run with the same name
 * and makes it again, so an old pipe means "not ready yet".
 */
export function pipeFresh(sf, since, fs = { statSync, existsSync }) {
  try { return fs.statSync(`${sf}.in`).mtimeMs >= since - 1000 && fs.existsSync(`${sf}.stream`); } catch { return false; }
}

/**
 * Runs the sends of one session one after the other. [chains] is a Map of the session stores: a session that ends
 * forgets its chain. A call with a message id (cid) that is still on its way gives the same promise: a retry of the app
 * waits for the first send and does not type the message again.
 */
export function createSendChain(chains, sendFn) {
  const inflight = new Map();
  return {
    send(session, cid, ...args) {
      if (cid && inflight.has(cid)) return inflight.get(cid);
      const run = (chains.get(session) || Promise.resolve()).then(() => sendFn(session, cid, ...args));
      chains.set(session, run.catch(() => {}));
      if (cid) { inflight.set(cid, run); run.catch(() => {}).finally(() => inflight.delete(cid)); }
      return run;
    },
    inflight: cid => inflight.has(cid),
  };
}

/**
 * Gives a user line of a transcript the message id (cid) of the app message that made it. mttyd notes each message that
 * goes to an agent ([sent]). The first user line that holds its words takes its cid; a later read of the same line (a reload,
 * a second connection) gets the same cid. The app then replaces the bubble by its cid, not by its text.
 */
export function createCidMatcher(maxLines = 2000) {
  const pending = new Map(); // session -> [{ cid, words }]
  const byLine = new Map(); // `${session}\n${line id}` -> cid
  const words = t => String(t || '').toLowerCase().split(/\s+/).filter(Boolean).join(' ');
  return {
    sent(session, cid, text) {
      if (!cid) return;
      const list = pending.get(session) || [];
      list.push({ cid, words: words(text) });
      pending.set(session, list.slice(-50));
    },
    /** The cid of the user line [id] with [text], or undefined. */
    cidOf(session, id, text) {
      const k = `${session}\n${id}`;
      if (byLine.has(k)) return byLine.get(k);
      const list = pending.get(session);
      const w = words(text);
      const i = list ? list.findIndex(p => p.words && (w === p.words || w.startsWith(`${p.words} `))) : -1;
      if (i < 0) return undefined;
      const [p] = list.splice(i, 1);
      byLine.set(k, p.cid);
      if (byLine.size > maxLines) byLine.delete(byLine.keys().next().value);
      return p.cid;
    },
    forget(session) { pending.delete(session); },
  };
}

/**
 * Maps that live on in [file] after a restart of mttyd. [map(name, m)] loads the saved entries into Map [m] and saves the file
 * a short time after each set, delete or clear of it. One write (atomic) holds all maps.
 */
export function createDurableMaps(file, { read, write, delayMs = 500 }) {
  const maps = new Map();
  let saved = {};
  try { saved = read(file) || {}; } catch {}
  let timer = null;
  const save = () => {
    timer = null;
    try { write(file, JSON.stringify(Object.fromEntries([...maps].map(([n, m]) => [n, [...m]])))); } catch {}
  };
  const later = () => { if (!timer) { timer = setTimeout(save, delayMs); timer.unref?.(); } };
  return {
    map(name, m) {
      for (const [k, v] of Array.isArray(saved[name]) ? saved[name] : []) m.set(k, v);
      maps.set(name, m);
      for (const op of ['set', 'delete', 'clear']) {
        const real = m[op].bind(m);
        m[op] = (...a) => { const r = real(...a); later(); return r; };
      }
      return m;
    },
    flush() { if (timer) { clearTimeout(timer); save(); } },
  };
}
