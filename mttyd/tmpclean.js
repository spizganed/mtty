// The /tmp clean of the Linux system, and the other leftovers (cleanSpot). A normal Linux empties /tmp at boot or with systemd-tmpfiles; the system of mtty has
// neither, so mttyd does it: every hour (entries untouched for TMP_AGE_IDLE), and when the last session closes (entries
// untouched for TMP_AGE_CLOSED). It never removes what a process uses (an open file, a working folder), a socket, a pipe, a
// lock, or the folders of tmux and X. `/tmp/claude-0` holds a folder for each Claude Code session (claude-0/<folder>/<session>):
// it is cleaned one session folder at a time.
import { lstatSync, readdirSync, readlinkSync, rmSync, truncateSync } from 'node:fs';
import { join } from 'node:path';

export const TMP_AGE_IDLE = 6 * 3600 * 1000;
export const TMP_AGE_CLOSED = 3600 * 1000;
/** A folder with more entries than this is not walked to its end: it counts as in use, so nothing big goes by a guess. */
const WALK_MAX = 20000;
/**
 * Names that a running system needs in /tmp, at any age. mtty-attach holds the pictures of chats (an old chat shows them); the
 * bridge transcripts stay too.
 */
const KEEP = [/^mtty-attach$/, /^opencode-chat$/, /^codex-chat$/, /^tmux-/, /^\.X11-unix$/, /^\.ICE-unix$/, /^\.X\d+-lock$/, /^\.font-unix$/, /^\.XIM-unix$/, /^\.Test-unix$/, /^systemd-/, /^ssh-/, /\.lock$/, /\.pid$/, /\.sock$/];
/** Folders whose entries are cleaned one level deeper (each one holds a folder for each session). */
const NESTED = { 'claude-0': 2 };

/**
 * The entries to remove. [entries]: { path, name, kind ('file' | 'dir' | 'link' | 'socket' | 'fifo' | 'other'), newest (ms: the
 * newest change of the entry or of anything in it; null when unknown), bytes }. [inUse]: the paths that a process holds (an
 * open file, a working folder); an entry that holds one of them stays. [names]: names that stay at any age (the session ids of
 * the open chats: their folder in claude-0). Pure: the caller reads the files and removes them.
 */
export function tmpVictims(entries, inUse, now, maxAge, names = new Set(), useKeep = true) {
  const held = [...inUse];
  return entries.filter(e => {
    if ((useKeep && KEEP.some(r => r.test(e.name))) || names.has(e.name)) return false;
    if (e.kind === 'socket' || e.kind === 'fifo' || e.kind === 'other') return false;
    if (e.newest == null || now - e.newest < maxAge) return false;
    return !held.some(p => p === e.path || p.startsWith(`${e.path}/`));
  });
}

/** The paths under [root] that the processes in [proc] hold: their working folder and their open files. */
export function heldPaths(root, proc = '/proc') {
  const out = new Set();
  let pids = [];
  try { pids = readdirSync(proc).filter(p => /^\d+$/.test(p)); } catch { return out; }
  const add = link => { try { const t = readlinkSync(link); if (t.startsWith(`${root}/`)) out.add(t.replace(/ \(deleted\)$/, '')); } catch {} };
  for (const pid of pids) {
    add(join(proc, pid, 'cwd'));
    let fds = [];
    try { fds = readdirSync(join(proc, pid, 'fd')); } catch { continue; }
    for (const fd of fds) add(join(proc, pid, 'fd', fd));
  }
  return out;
}

/** The newest change time and the size of [path] and everything in it. newest is null when the walk passed WALK_MAX entries. */
function measure(path) {
  let newest = 0, bytes = 0, seen = 0;
  const stack = [path];
  while (stack.length) {
    const p = stack.pop();
    if (++seen > WALK_MAX) return { newest: null, bytes };
    let st;
    try { st = lstatSync(p); } catch { continue; }
    newest = Math.max(newest, st.mtimeMs);
    bytes += st.size;
    if (st.isDirectory()) { try { for (const n of readdirSync(p)) stack.push(join(p, n)); } catch {} }
  }
  return { newest, bytes };
}

const kindOf = st => (st.isSymbolicLink() ? 'link' : st.isDirectory() ? 'dir' : st.isFile() ? 'file' : st.isSocket() ? 'socket' : st.isFIFO() ? 'fifo' : 'other');

/** The entries of [dir] to look at: its children, and the children [depth] levels down in a NESTED folder. */
function entriesOf(dir, depth = 1, pass = () => true) {
  const out = [];
  let names = [];
  try { names = readdirSync(dir); } catch { return out; }
  for (const name of names) {
    const path = join(dir, name);
    let st;
    try { st = lstatSync(path); } catch { continue; }
    if (depth === 1 && NESTED[name] && st.isDirectory()) { out.push(...entriesOf(path, NESTED[name], pass)); continue; }
    if (depth > 1 && st.isDirectory()) { out.push(...entriesOf(path, depth - 1, pass)); continue; }
    if (!pass(name)) continue; // before the walk of a folder: a spot with a name filter does not measure the rest
    const kind = kindOf(st);
    const m = kind === 'dir' ? measure(path) : { newest: st.mtimeMs, bytes: st.size };
    out.push({ path, name, kind, ...m });
  }
  return out;
}

/** Cleans [root] (/tmp): removes the entries that [tmpVictims] picks. Returns { count, bytes, at }. */
export function cleanTmp(root, maxAge, names = new Set(), now = Date.now()) {
  const victims = tmpVictims(entriesOf(root), heldPaths(root), now, maxAge, names);
  let count = 0, bytes = 0;
  for (const v of victims) {
    try { rmSync(v.path, { recursive: true, force: true }); count++; bytes += v.bytes; } catch {}
  }
  return { count, bytes, at: now };
}

/**
 * Cleans one more folder of leftovers that a normal Linux rotates or that no program removes (the session-env folders of
 * Claude Code, old chat streams of mtty, downloaded .deb files of apt). [spot]: { dir, maxAge, only (a RegExp source: only
 * these names), keep (name prefixes that stay: the open sessions), busy (a folder: when a process holds a file in it, the
 * spot waits, for example /var/lib/dpkg while apt runs) }. Returns { count, bytes }.
 */
export function cleanSpot(spot, now = Date.now()) {
  const { dir, maxAge, only, keep = [], busy, empty, locks } = spot;
  if (busy && heldPaths(busy).size) return { count: 0, bytes: 0 };
  const re = only ? new RegExp(only) : null;
  const entries = entriesOf(dir, 1, name => (!re || re.test(name)) && !keep.some(k => name.startsWith(k)))
    .filter(e => !empty || (e.kind === 'file' && e.bytes === 0))
    .filter(e => !locks || e.kind === 'file');
  let count = 0, bytes = 0;
  // locks: a lock file stays while a process holds it open; a dead one goes (a flock holder keeps the file open).
  for (const v of tmpVictims(entries, heldPaths(dir), now, maxAge, new Set(), !locks)) {
    try { rmSync(v.path, { recursive: true, force: true }); count++; bytes += v.bytes; } catch {}
  }
  return { count, bytes };
}

/** Empties a log that grew over [max] bytes (a log that nothing rotates, /var/log/dpkg.log). A running dpkg holds it: it waits. */
export function trimLog({ log, max, busy }) {
  if (busy && heldPaths(busy).size) return { count: 0, bytes: 0 };
  try {
    const size = lstatSync(log).size;
    if (size <= max) return { count: 0, bytes: 0 };
    truncateSync(log, 0);
    return { count: 1, bytes: size };
  } catch { return { count: 0, bytes: 0 }; }
}

/** The /tmp clean, then each spot: one total. */
export function cleanAll(root, maxAge, names, spots = [], now = Date.now()) {
  const r = cleanTmp(root, maxAge, names, now);
  for (const s of spots) { const x = s.log ? trimLog(s) : cleanSpot(s, now); r.count += x.count; r.bytes += x.bytes; }
  return r;
}

// Run in a worker thread (mttyd: the walk of /tmp must not hold up the WebSocket server): workerData is { root, maxAge, names, spots }.
import { isMainThread, parentPort, workerData } from 'node:worker_threads';
if (!isMainThread && workerData?.tmpClean) parentPort.postMessage(cleanAll(workerData.root, workerData.maxAge, new Set(workerData.names), workerData.spots));
