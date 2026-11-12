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
