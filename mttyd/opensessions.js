// The open sessions of mttyd, kept in a file. Android ends the PTY host and tmux when it ends the whole app (Force stop,
// low memory). The agents then stop, and the chats were gone from the Chats tab. The file names each open session with the
// conversation in the store of its agent, so the next start of mttyd opens each one again (a resume) in its folder.
// The same idea as the Program Resume Protocol (OSC 7577): the host knows the command that brings a program back.
import { readFileSync } from 'node:fs';
import { writeAtomic } from './atomic.js';

const ID = /^[\w.-]{1,120}$/;

/** One entry of the file for one session of the list, with its conversation id [id] (null: none known). */
export function entryOf(s, id, extra = {}) {
  return {
    name: s.name, cwd: s.path, harness: s.window, headless: !!s.headless,
    ...(id && ID.test(id) && !/^\.+$/.test(id) ? { resume: id } : {}),
    ...(s.mode ? { mode: s.mode } : {}),
    ...extra,
  };
}

export function saveOpen(file, entries) {
  writeAtomic(file, JSON.stringify({ at: Date.now(), sessions: entries }));
}

/** The sessions of the file, or [] for a missing or bad file. */
export function readOpen(file) {
  try {
    const d = JSON.parse(readFileSync(file, 'utf8'));
    return (Array.isArray(d?.sessions) ? d.sessions : []).filter(x => x && typeof x.name === 'string' && typeof x.cwd === 'string' && typeof x.harness === 'string');
  } catch { return []; }
}

/**
 * The sessions to open again at the start of mttyd: only when no session runs (the whole app ended). After a restart of
 * mttyd alone the sessions still run, and nothing opens twice.
 */
export function toRestore(saved, running) {
  return running.length ? [] : saved;
}
