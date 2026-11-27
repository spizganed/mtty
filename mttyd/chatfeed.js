// One chat reader for each session, shared by every link that shows it (the app, a bubble, a second device). Before, each link
// had its own reader: two windows on one chat read and parsed the same transcript twice.
//
// A link that joins a reader that already runs gets the chat items that the reader sent since its last chat reset, in one reset
// message (the replay), then the live messages. The app merges chat items by id, so the replay gives it the same chat as the other links.

/** The ids of a chat message whose items are all live text (the live reply, the live thinking, the output of a running tool). */
function liveIds(m) {
  if (!m.items.length || !m.items.every(i => i.id === 'live' || i.id === 'live-think' || i.running === true)) return null;
  return m.items.map(i => i.id).join('\n');
}

/**
 * The feed of one session. [makeReader](out) makes the reader (server.js `reader`); [maxItems] caps the chat items that
 * came after the reset.
 * Each link calls [join](reply, state) with a function [state]() that gives { visible, window, cwd } of that link.
 */
export function createFeed(makeReader, { maxItems = 2000, fastMs = 200, slowMs = 2000, timers = { setInterval, clearInterval } } = {}) {
  const links = new Map(); // reply -> state()
  let log = []; // the chat messages since the last reset; null: too many items, the next join reads the chat again
  let logItems = 0; // the chat items in the log after its reset
  const latest = new Map(); // the newest message of each other type (usage, working)
  const out = m => {
    for (const reply of links.keys()) reply(m);
    if (m.t !== 'chat') { latest.set(m.t, m); return; }
    if (m.reset) { log = [m]; logItems = 0; return; }
    if (!log) return;
    // A new live text replaces the one before it in the replay: the live reply changes 5 times a second.
    const ids = liveIds(m);
    if (ids) for (let i = log.length - 1; i > 0 && liveIds(log[i]) !== null; i--) if (liveIds(log[i]) === ids) { logItems -= log[i].items.length; log.splice(i, 1); break; }
    log.push(m);
    logItems += m.items.length;
    if (logItems > maxItems) { log = null; logItems = 0; }
  };
  const read = makeReader(out);
  // The window and the folder of the session come from the status of a link that knows them.
  const tick = () => {
    let window = null, cwd = null, session = null;
    for (const state of links.values()) { const s = state(); if (s.window) { ({ window, cwd, session } = s); break; } }
    if (!window) return;
    // A throw here would end the daemon: a file that a restart removes must not.
    try { Promise.resolve(read(session, window, cwd)).catch(() => {}); } catch {}
  };
  // A link that a screen shows reads each fastMs, else each slowMs: the fastest link sets the pace.
  let skip = 0;
  const timer = timers.setInterval(() => {
    const visible = [...links.values()].some(state => state().visible);
    if (!visible && ++skip % Math.round(slowMs / fastMs)) return;
    tick();
  }, fastMs);
  return {
    join(reply, state) {
      if (links.size && log) {
        // One reset with every item of the log: the app merges the items in order, as it merges the messages, but draws the chat
        // once. A message for each item made the rows go away and come back one by one.
        reply({ ...log[0], items: log.flatMap(m => m.items) });
        for (const m of latest.values()) reply(m);
      } else if (links.size) read.forget(); // the replay is too long: the next read sends the whole chat to every link
      links.set(reply, state);
    },
    /** Returns true when no link is left: the caller drops the feed. */
    leave(reply) {
      links.delete(reply);
      if (links.size) return false;
      timers.clearInterval(timer);
      return true;
    },
    /** Reads now: a link that just joined a new feed shows its chat at once, not at the next tick. */
    read: tick,
  };
}
