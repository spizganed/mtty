// The state that meowttyd keeps for each session lives in a few Maps. Their keys are the session name,
// or "<session>.<harness>..." for a window. This module owns them: when a session ends, one call clears them all.
// (tmux does not allow "." in a session name, so "<session>." never matches another session.)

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
 * its last read began [ms] or more ago. Was: one gate for the window, so the link whose 200 ms tick came first after the
 * wait read each time, and another link could wait for ever (the OpenCode terminal chat stayed empty).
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
