// The process manager of the Linux system. A normal Linux has systemd and a PID 1 that know each process, cgroups that hold
// back a background job, and an OOM daemon (systemd-oomd, earlyoom). The system of mtty has none of them: no cgroups, no
// PSI, no PID 1 in /proc. mttyd reads /proc itself: who started each process (the environment tags MTTY_SESSION and
// MTTY_SVC), its RAM, CPU, disk writes and age. It gives background work a low priority (nice, ionice, the small cores),
// marks build daemons as the first ones for the kernel OOM killer, stops a build daemon that is idle, and acts before
// Android kills the app for low memory.
import { readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { setPriority } from 'node:os';

const TICK = 100; // clock ticks a second (USER_HZ)
export const BUILD_IDLE_MS = 15 * 60 * 1000;
/** A build daemon with no CPU use for this long works on nothing now: low memory may stop it. One sample of the rules. */
export const BUILD_RESTING_MS = 30 * 1000;
const IDLE_CPU = 0.005;
/** Low memory: less than this share of RAM is available, and less than LOW_SWAP of the swap is free. */
export const LOW_MEM = 0.08, LOW_SWAP = 0.2;

const read = p => { try { return readFileSync(p, 'utf8'); } catch { return null; } };

/** Fields of /proc/<pid>/stat. The name is in parentheses and can hold spaces. */
export function parseStat(text) {
  const close = text.lastIndexOf(')');
  const comm = text.slice(text.indexOf('(') + 1, close);
  const f = text.slice(close + 2).split(' '); // f[0] is field 3 (state)
  return { comm, state: f[0], ppid: +f[1], ticks: +f[11] + +f[12], nice: +f[16], threads: +f[17], start: +f[19], rssPages: +f[21] };
}

/** The kind of a process, for the screen and the rules. [p]: { comm, args, env }. */
export function classify(p) {
  const a = p.args || '';
  if (/GradleDaemon|KotlinCompileDaemon|org\.jetbrains\.kotlin\.daemon|kotlin-daemon/.test(a)) return 'build';
  // The Android process of the app itself (its threads draw the screen): /proc shows it next to the Linux system.
  if (/^com\.spizganed\.mtty/.test(p.comm) || /^com\.spizganed\.mtty/.test(a)) return 'app';
  if (p.env.MTTY_SVC) return 'service';
  if (p.env.MTTY_SESSION) return 'chat';
  if (p.comm === 'mtty-sync' || p.comm === 'mtty-ptyhost' || /mttyd\/server\.js|^node server\.js/.test(a) || /^tmux/.test(p.comm)) return 'mtty';
  return 'other';
}

/** A short name for people: the program, or the main class of a Java process. */
export function nameOf(p) {
  const a = p.args || '';
  if (/GradleDaemon/.test(a)) return 'Gradle daemon';
  if (/KotlinCompileDaemon|kotlin\.daemon/.test(a)) return 'Kotlin daemon';
  if (/server\.js/.test(a) && p.kind === 'mtty') return 'mttyd';
  const first = a.split(' ')[0] || p.comm;
  const base = first.split('/').pop() || p.comm;
  // An interpreter names its script: "python server.py", "node bridge.mjs".
  if (/^(python[\d.]*|node|bun|deno|ruby|perl|bash|sh)$/.test(base)) {
    // `sh -c '<commands>'` names no script: the program name stays.
    const words = a.split(' ').slice(1);
    const script = words.includes('-c') ? null : words.find(x => x && !x.startsWith('-'));
    if (script && /^[\w./@+-]+$/.test(script)) return `${base} ${script.split('/').pop()}`;
  }
  return base;
}

/** The small cores: the CPUs with the lowest top frequency. Empty when all cores are the same. */
export function smallCores(sys = '/sys/devices/system/cpu') {
  const freq = [];
  try {
    for (const n of readdirSync(sys)) {
      const m = n.match(/^cpu(\d+)$/);
      const f = m && read(join(sys, n, 'cpufreq', 'cpuinfo_max_freq'));
      if (f) freq.push([+m[1], +f]);
    }
  } catch {}
  const low = Math.min(...freq.map(x => x[1]));
  const out = freq.filter(x => x[1] === low).map(x => x[0]).sort((a, b) => a - b);
  return out.length && out.length < freq.length ? out : [];
}

/** RAM and swap in bytes, from /proc/meminfo. */
export function memInfo(text = read('/proc/meminfo') || '') {
  const kb = k => +(text.match(new RegExp(`^${k}:\\s+(\\d+)`, 'm'))?.[1] || 0) * 1024;
  return { total: kb('MemTotal'), available: kb('MemAvailable'), swapTotal: kb('SwapTotal'), swapFree: kb('SwapFree') };
}

export const lowMemory = m => m.total > 0 && m.available / m.total < LOW_MEM && (!m.swapTotal || m.swapFree / m.swapTotal < LOW_SWAP);

/** Every process of the system that mttyd may see. Each: { pid, ppid, comm, args, env (MTTY tags only), ticks, start, rss, writes, nice, state }. */
// The command line and the tags of a program never change: they are read once for each pid, start time and name (an exec
// keeps the pid and the start time, and changes the name).
const fixed = new Map();
export function readProcs(proc = '/proc') {
  const page = 4096;
  const out = [];
  let pids = [];
  try { pids = readdirSync(proc).filter(x => /^\d+$/.test(x)); } catch { return out; }
  const live = new Set();
  for (const pid of pids) {
    const stat = read(join(proc, pid, 'stat'));
    if (!stat) continue;
    const s = parseStat(stat);
    const key = `${proc}:${pid}:${s.start}:${s.comm}`;
    live.add(key);
    let f = fixed.get(key);
    if (!f) {
      const args = (read(join(proc, pid, 'cmdline')) || '').split('\0').filter(Boolean).join(' ');
      const env = {};
      for (const kv of (read(join(proc, pid, 'environ')) || '').split('\0')) {
        const m = kv.match(/^(MTTY_SESSION|MTTY_SVC)=(.*)$/);
        if (m) env[m[1]] = m[2];
      }
      // A kernel thread or a process that is ending has no command line: it is read again next time.
      f = { args, env };
      if (args) fixed.set(key, f);
    }
    const { args, env } = f;
    const writes = +((read(join(proc, pid, 'io')) || '').match(/^write_bytes:\s+(\d+)/m)?.[1] || 0);
    out.push({ pid: +pid, ppid: s.ppid, comm: s.comm, args, env, ticks: s.ticks, start: s.start, rss: s.rssPages * page, writes, nice: s.nice, state: s.state });
  }
  for (const k of fixed.keys()) if (k.startsWith(`${proc}:`) && !live.has(k)) fixed.delete(k);
  return out;
}

/**
 * The process table with rates. It keeps the last sample of each process: the CPU share and the writes per minute come from
 * the change since then, and [idleSince] is the time of the last CPU use. [self]: the pid of mttyd.
 */
export function createTable({ self = process.pid, proc = '/proc', now = () => Date.now() } = {}) {
  const last = new Map(); // pid -> { start, ticks, writes, at, idleSince }
  const uptime = () => +((read(join(proc, 'uptime')) || '0').split(' ')[0]);
  return function sample() {
    const t = now(), up = uptime(), list = readProcs(proc);
    const seen = new Set(list.map(p => p.pid));
    for (const pid of last.keys()) if (!seen.has(pid)) last.delete(pid);
    const pids = new Set(list.map(p => p.pid));
    return list.map(p => {
      const prev = last.get(p.pid)?.start === p.start ? last.get(p.pid) : null;
      const dt = prev ? (t - prev.at) / 1000 : 0;
      const cpu = prev && dt > 0 ? Math.max(0, (p.ticks - prev.ticks) / TICK / dt) : 0;
      const writeRate = prev && dt > 0 ? Math.max(0, (p.writes - prev.writes) / dt * 60) : 0;
      // A daemon that waits still wakes now and then (a timer, a GC): under IDLE_CPU of one core is idle.
      const idleSince = !prev || cpu >= IDLE_CPU ? t : prev.idleSince;
      last.set(p.pid, { start: p.start, ticks: p.ticks, writes: p.writes, at: t, idleSince });
      const age = up > 0 ? Math.max(0, up - p.start / TICK) * 1000 : 0;
      const kind = classify(p);
      // No owner: its parent is gone (a daemon that left its shell) or outside the system, and no tag says who started it.
      const orphan = kind === 'other' && !pids.has(p.ppid);
      const owner = p.env.MTTY_SVC ? `service:${p.env.MTTY_SVC}` : p.env.MTTY_SESSION ? `session:${p.env.MTTY_SESSION}` : null;
      return { ...p, kind, orphan, owner, name: nameOf({ ...p, kind }), cpu, writeRate, idleMs: t - idleSince, age, self: p.pid === self };
    });
  };
}

/**
 * What the rules do now, from one sample. Pure: the caller runs the actions. Each action: { pid, do: 'background' | 'build' |
 * 'stop', why }. [done]: the pids that got their priority already. [mem]: memInfo.
 * - mtty-sync: background (nice 10, idle disk class, the small cores).
 * - a build daemon: nice 10 and a high OOM score (the kernel kills it before a chat or the app); stopped after BUILD_IDLE_MS
 *   with no CPU use, or at once when memory is low (the biggest resting one first, one at a time). A build that works keeps
 *   running on low memory: its OOM score already makes the kernel kill it before the app, and a stop broke release builds.
 */
export function plan(list, mem, done = new Set()) {
  const out = [];
  for (const p of list) {
    if (done.has(p.pid)) continue;
    if (p.kind === 'mtty' && p.comm === 'mtty-sync') out.push({ pid: p.pid, do: 'background', why: 'sync runs in the background' });
    if (p.kind === 'build') out.push({ pid: p.pid, do: 'build', why: 'build daemon' });
  }
  const builds = list.filter(p => p.kind === 'build');
  for (const p of builds) if (p.idleMs >= BUILD_IDLE_MS) out.push({ pid: p.pid, do: 'stop', why: `${p.name} idle for ${Math.round(p.idleMs / 60000)} min` });
  if (lowMemory(mem) && !out.some(a => a.do === 'stop')) {
    const big = builds.filter(p => p.idleMs >= BUILD_RESTING_MS).sort((a, b) => b.rss - a.rss)[0];
    if (big) out.push({ pid: big.pid, do: 'stop', why: `low memory: ${big.name} used ${Math.round(big.rss / 1048576)} MB` });
  }
  return out;
}

/** Runs a 'build' or 'background' action. ionice and taskset are programs; their failure only leaves the priority as it was. */
export function lower(pid, how, cores, run) {
  try { setPriority(pid, 10); } catch {}
  if (how === 'build') { try { writeFileSync(`/proc/${pid}/oom_score_adj`, '900'); } catch {} return; }
  run('ionice', ['-c3', '-p', String(pid)]);
  if (cores.length) run('taskset', ['-a', '-p', '-c', cores.join(','), String(pid)]);
}

/** Stops [pid]: SIGTERM, then SIGKILL after 5 s when it still runs with the same start time. */
export function stop(pid, start, proc = '/proc') {
  try { process.kill(pid, 'SIGTERM'); } catch { return false; }
  setTimeout(() => {
    const s = read(join(proc, String(pid), 'stat'));
    if (s && parseStat(s).start === start) try { process.kill(pid, 'SIGKILL'); } catch {}
  }, 5000).unref?.();
  return true;
}

/**
 * Live text for the fake files /proc/uptime, /proc/loadavg and /proc/stat. Android does not let an app read the real ones, so
 * the app binds files that it writes once at its start (Userland.kt fakeProc); mttyd keeps them live. The uptime goes on from
 * the value of the app's file by the wall clock (it counts the time asleep, as the real one). The load is the average of the
 * running processes of the Linux system, as the kernel counts it (every 5 s, over 1, 5 and 15 minutes). The CPU time is the
 * time of the processes of the system, including the ones that ended. [state]: kept between calls.
 */
export function createFakeProc({ upAt, upValue, cpus, btime, seed = { busy: 0, idle: 0 } }) {
  const st = { load: [0, 0, 0], at: 0, ended: null, ticks: new Map(), idle: seed.idle };
  const decay = [60, 300, 900].map(s => Math.exp(-5 / s));
  return function texts(list, now = Date.now()) {
    const up = upValue + (now - upAt) / 1000;
    const running = list.filter(p => p.state === 'R' || p.state === 'D').length;
    const steps = st.at ? Math.max(1, Math.round((now - st.at) / 5000)) : 1;
    for (let i = 0; i < steps; i++) st.load = st.load.map((l, k) => l * decay[k] + running * (1 - decay[k]));
    st.at = now;
    const live = new Map(list.map(p => [`${p.pid}:${p.start}`, p.ticks]));
    if (st.ended == null) st.ended = Math.max(0, seed.busy - [...live.values()].reduce((a, b) => a + b, 0));
    for (const [k, t] of st.ticks) if (!live.has(k)) st.ended += t;
    st.ticks = live;
    const busy = Math.round(st.ended + [...live.values()].reduce((a, b) => a + b, 0));
    st.idle = Math.max(st.idle, Math.round(up * TICK * cpus - busy));
    const per = n => Math.floor(n / cpus);
    const last = list.reduce((m, p) => Math.max(m, p.pid), 0);
    return {
      uptime: `${up.toFixed(2)} ${(st.idle / TICK).toFixed(2)}\n`,
      loadavg: `${st.load.map(l => l.toFixed(2)).join(' ')} ${Math.max(1, running)}/${list.length} ${last}\n`,
      stat: `cpu  ${busy} 0 0 ${st.idle} 0 0 0 0 0 0\n${Array.from({ length: cpus }, (_, i) => `cpu${i} ${per(busy)} 0 0 ${per(st.idle)} 0 0 0 0 0 0\n`).join('')}`
        + `intr 0\nctxt 0\nbtime ${btime}\nprocesses ${last}\nprocs_running ${Math.max(1, running)}\nprocs_blocked 0\nsoftirq 0\n`,
    };
  };
}
