// Chats that run outside MeowTTY: a `claude -p` job, a `claude` or `codex` in another terminal. Two processes on one
// conversation break it, so meowttyd must know them: it shows them as active and follows them read only.
// Two sources, both exact:
// - Claude Code keeps a file for each process in <config>/sessions/<pid>.json (pid, sessionId, cwd, procStart, startedAt).
//   A file stays after the process ends: the process is alive only when /proc/<pid>/stat has the same start time.
// - Any agent that resumes a chat has its id on the command line (`claude --resume <id>`, `codex resume <id>`).
// A process is MeowTTY's own when a root process of a window (the shell of a host or tmux session) is its ancestor and no
// other agent is between them. A job that an agent of MeowTTY starts (`claude -p` from the Bash tool) is not MeowTTY's own.
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';

/** The start time of [pid] in clock ticks (field 22 of /proc/<pid>/stat), as a string. Null when the process is gone. */
export function procStart(pid, proc = '/proc') {
  try {
    const stat = readFileSync(join(proc, String(pid), 'stat'), 'utf8');
    // The name (field 2) is in parentheses and can hold spaces: count from the last ')'.
    return stat.slice(stat.lastIndexOf(')') + 2).split(' ')[19] ?? null;
  } catch { return null; }
}

/** The parent of [pid], or null. */
export function parentOf(pid, proc = '/proc') {
  try {
    const stat = readFileSync(join(proc, String(pid), 'stat'), 'utf8');
    return Number(stat.slice(stat.lastIndexOf(')') + 2).split(' ')[1]) || null;
  } catch { return null; }
}

// The programs of agents. An interpreter (node, python, bun) runs the script that names the agent.
const AGENTS = new Set(['claude', 'codex', 'opencode', 'hermes', 'omp', 'pi', 'cursor-agent', 'agy', 'dsh', 'gemini']);
const INTERPRETERS = /^(node|nodejs|bun|python[\d.]*|deno)$/;
const base = a => (a || '').split('/').pop();
/** True when [args] run an agent. */
export function isAgent(args) {
  const first = base(args[0]);
  return AGENTS.has(first) || (INTERPRETERS.test(first) && AGENTS.has(base(args.find((a, i) => i > 0 && !a.startsWith('-')))));
}

/**
 * True when [pid] belongs to a MeowTTY window: a root in [roots] is its ancestor, and no agent is between them.
 * [argsOf]: pid -> argv or null. [shells]: the shells of the shell windows. What the user starts in one runs outside
 * MeowTTY, also when meowttyd (a root for its own probes) is an ancestor of that shell through the pty host.
 * Was: the walk went on past the shell to meowttyd, so a `claude -p` in a shell window counted as MeowTTY's own (T-27).
 */
export function ownedBy(pid, roots, argsOf, proc = '/proc', shells = new Set()) {
  let p = pid;
  for (let depth = 0; p && depth < 12; depth++) {
    if (shells.has(p)) return false;
    if (roots.has(p)) return true;
    const up = parentOf(p, proc);
    if (!up || up === 1) return false;
    if (!roots.has(up) && isAgent(argsOf(up) || [])) return false;
    p = up;
  }
  return false;
}

/** The process files of a Claude Code config folder: { pid, id, cwd, procStart, since }. */
export function claudeProcesses(configDir) {
  const out = [];
  const dir = join(configDir, 'sessions');
  let names = [];
  try { names = readdirSync(dir); } catch { return out; }
  for (const f of names) {
    if (!/^\d+\.json$/.test(f)) continue;
    try {
      const e = JSON.parse(readFileSync(join(dir, f), 'utf8'));
      if (e.pid && e.sessionId) out.push({ pid: Number(e.pid), id: String(e.sessionId), cwd: e.cwd || null, procStart: e.procStart != null ? String(e.procStart) : null, since: e.startedAt || null });
    } catch {}
  }
  return out;
}

// The flags that name a conversation to resume or to start, for each agent CLI. `codex resume <id>` is a sub-command.
const ID_FLAGS = new Set(['--resume', '-r', '--session-id', '--session', '-s', 'resume']);
const ID = /^[\w-]{8,100}$/;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

/** The conversation ids on a command line ([args]: argv). */
export function idsInArgs(args) {
  const ids = [];
  for (let i = 0; i < args.length; i++) {
    const a = args[i];
    const eq = a.match(/^(--resume|--session-id|--session)=(.+)$/);
    if (eq && ID.test(eq[2])) ids.push(eq[2]);
    else if (ID_FLAGS.has(a) && ID.test(args[i + 1] || '')) ids.push(args[i + 1]);
  }
  // `codex resume [flags] <id>`: the id is the last word, after the flags.
  const sub = args.indexOf('resume');
  const last = args[args.length - 1];
  if (sub > 0 && args.length > sub + 2 && UUID.test(last) && !ids.includes(last)) ids.push(last);
  return ids;
}

/** Each process: { pid, ppid, args }. */
export function processes(proc = '/proc') {
  const out = [];
  let names = [];
  try { names = readdirSync(proc); } catch { return out; }
  for (const n of names) {
    if (!/^\d+$/.test(n)) continue;
    let args;
    try { args = readFileSync(join(proc, n, 'cmdline'), 'utf8').split('\0').filter(Boolean); } catch { continue; }
    if (!args.length) continue;
    out.push({ pid: Number(n), ppid: parentOf(n, proc), args });
  }
  return out;
}

/**
 * The chats that run outside MeowTTY: a Map of conversation id -> { pid, since } (since: epoch ms).
 * [configDirs]: the Claude Code config folders. [roots]: the pids of the root processes of the MeowTTY windows.
 * [shells]: the pids of the shells of the shell windows (see ownedBy).
 */
export function externalChats({ configDirs = [], roots = new Set(), shells = new Set(), proc = '/proc' } = {}) {
  const list = processes(proc);
  const byPid = new Map(list.map(p => [p.pid, p.args]));
  const own = pid => ownedBy(pid, roots, x => byPid.get(x), proc, shells);
  const found = new Map();
  const add = (id, pid, since) => { const old = found.get(id); if (!old || (since || 0) > (old.since || 0)) found.set(id, { pid, since }); };
  for (const dir of configDirs) {
    for (const p of claudeProcesses(dir)) {
      if (!p.procStart || procStart(p.pid, proc) !== p.procStart || own(p.pid)) continue;
      add(p.id, p.pid, p.since);
    }
  }
  for (const p of list) {
    const ids = idsInArgs(p.args);
    if (!ids.length || own(p.pid)) continue;
    let since = null;
    try { since = Math.round(statSync(join(proc, String(p.pid))).mtimeMs); } catch {}
    for (const id of ids) if (!found.has(id)) add(id, p.pid, since);
  }
  return found;
}
