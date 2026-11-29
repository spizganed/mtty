// The metrics of mtty: one sample a minute of what the phone spends on the Linux system and the app, kept 7 days on the
// phone (no upload). The process table gives CPU and disk writes by owner (every sample of procs.js adds to the minute, so a
// process that lives 10 s counts too); mttyd adds its event loop delay and its message count; the app adds its frame times,
// memory, battery, temperature and network (`metrics-app`). The Metrics page and `mtty-metrics` read it. Each sample is one
// line appended to the file of its day (about 6 MB of writes a day).
import { appendFileSync, mkdirSync, readdirSync, readFileSync, rmSync } from 'node:fs';
import { join } from 'node:path';

export const KEEP_DAYS = 7;
const TOP = 6;

/** The group of a process for the charts: app, mttyd, sync, chat, service, build, other. */
export function groupOf(p) {
  if (p.kind === 'app') return 'app';
  if (p.kind === 'mtty') return p.comm === 'mtty-sync' ? 'sync' : 'mttyd';
  if (p.kind === 'chat' || p.kind === 'service' || p.kind === 'build') return p.kind;
  return 'other';
}

/**
 * Adds the CPU ticks and the bytes written since the last process sample to the minute. [acc]: { last: Map(pid:start ->
 * {ticks, writes}), groups: {g: {cpu (ticks), writes}}, procs: Map(key -> {name, owner, group, cpu, writes, rss}) }.
 */
export function accumulate(acc, list) {
  const seen = new Map();
  for (const p of list) {
    const key = `${p.pid}:${p.start}`, prev = acc.last.get(key);
    seen.set(key, { ticks: p.ticks, writes: p.writes });
    const g = groupOf(p);
    const dc = prev ? Math.max(0, p.ticks - prev.ticks) : 0, dw = prev ? Math.max(0, p.writes - prev.writes) : 0;
    const grp = (acc.groups[g] ??= { cpu: 0, writes: 0 });
    grp.cpu += dc; grp.writes += dw;
    const name = `${p.name}${p.owner ? ` (${p.owner.split(':')[1]})` : ''}`;
    const row = acc.procs.get(name) ?? { name, group: g, cpu: 0, writes: 0, rss: 0 };
    row.cpu += dc; row.writes += dw; row.rss = Math.max(row.rss, p.rss);
    acc.procs.set(name, row);
  }
  acc.last = seen;
  return acc;
}

export const newMinute = last => ({ last: last || new Map(), groups: {}, procs: new Map() });

/** Nearest-rank percentile of a sorted list. */
export const pct = (sorted, q) => (sorted.length ? sorted[Math.min(sorted.length - 1, Math.ceil(q * sorted.length) - 1)] : 0);

/**
 * One sample from a closed minute. [secs]: the length of the minute; [extra]: { mem, load, loop, msgs, links, disk, app, rss }.
 * cpu is a share of one core; writes are bytes a minute.
 */
export function sampleOf(acc, secs, extra, now = Date.now()) {
  const per = v => +(v / 100 / secs).toFixed(4), wpm = v => Math.round(v / secs * 60);
  const cpu = {}, writes = {};
  for (const [g, v] of Object.entries(acc.groups)) { cpu[g] = per(v.cpu); writes[g] = wpm(v.writes); }
  const rows = [...acc.procs.values()];
  const pick = (k) => rows.filter(r => r[k] > 0).sort((a, b) => b[k] - a[k]).slice(0, TOP).map(r => [r.name, r.group, per(r.cpu), wpm(r.writes), r.rss]);
  return { t: now, cpu, writes, topCpu: pick('cpu'), topWrites: pick('writes'), ...extra };
}

/** The recorder: a buffer of samples and the files of the last KEEP_DAYS days in [dir] (metrics-YYYY-MM-DD.jsonl). */
export function createRecorder(dir) {
  let buf = [];
  const day = t => new Date(t).toISOString().slice(0, 10);
  return {
    add(s) { buf.push(s); },
    flush(now = Date.now()) {
      if (!buf.length) return;
      try {
        mkdirSync(dir, { recursive: true });
        const by = new Map();
        for (const s of buf) { const d = day(s.t); by.set(d, (by.get(d) || '') + `${JSON.stringify(s)}\n`); }
        for (const [d, text] of by) appendFileSync(join(dir, `metrics-${d}.jsonl`), text);
        buf = [];
        const cut = day(now - KEEP_DAYS * 86400_000);
        for (const f of readdirSync(dir)) { const m = f.match(/^metrics-(\d{4}-\d\d-\d\d)\.jsonl$/); if (m && m[1] < cut) rmSync(join(dir, f), { force: true }); }
      } catch {}
    },
    /** The samples since [since] (ms), oldest first: the files and the buffer. */
    read(since) {
      const out = [];
      let files = [];
      try { files = readdirSync(dir).filter(f => /^metrics-.*\.jsonl$/.test(f) && f.slice(8, 18) >= day(since)).sort(); } catch {}
      for (const f of files) {
        for (const line of readFileSync(join(dir, f), 'utf8').split('\n')) {
          if (!line) continue;
          try { const s = JSON.parse(line); if (s.t >= since) out.push(s); } catch {}
        }
      }
      return out.concat(buf.filter(s => s.t >= since));
    },
  };
}

/**
 * The samples in [buckets] equal steps (for a chart over 1 h, 24 h or 7 days): each step has the mean of the numbers in it.
 * [pick] gives the numbers of one sample as { key: value }.
 */
export function series(samples, since, until, buckets, pick) {
  const step = (until - since) / buckets;
  const sums = Array.from({ length: buckets }, () => ({ n: 0, v: {} }));
  for (const s of samples) {
    const i = Math.floor((s.t - since) / step);
    if (i < 0 || i >= buckets) continue;
    const b = sums[i]; b.n++;
    for (const [k, v] of Object.entries(pick(s) || {})) if (typeof v === 'number') b.v[k] = (b.v[k] || 0) + v;
  }
  return sums.map((b, i) => ({ t: Math.round(since + i * step), ...(b.n ? Object.fromEntries(Object.entries(b.v).map(([k, v]) => [k, +(v / b.n).toFixed(4)])) : {}) }));
}

/**
 * The summary for people and agents: the mean and the peak of each number over [samples], the top processes by CPU and by
 * writes, and what grew: a mean in the newer half that is more than twice the older half (and big enough to matter).
 */
export function summary(samples) {
  if (!samples.length) return { samples: 0 };
  const stat = vals => { const s = vals.filter(v => typeof v === 'number').sort((a, b) => a - b); return s.length ? { mean: +(s.reduce((a, b) => a + b, 0) / s.length).toFixed(4), p95: pct(s, 0.95), max: s.at(-1) } : null; };
  const keys = (f) => [...new Set(samples.flatMap(s => Object.keys(f(s) || {})))];
  const by = (f) => Object.fromEntries(keys(f).map(k => [k, stat(samples.map(s => f(s)?.[k]))]));
  const tops = (field, i) => {
    const m = new Map();
    for (const s of samples) for (const r of s[field] || []) { const x = m.get(r[0]) ?? { name: r[0], group: r[1], sum: 0 }; x.sum += r[i]; m.set(r[0], x); }
    return [...m.values()].sort((a, b) => b.sum - a.sum).slice(0, 8).map(x => ({ name: x.name, group: x.group, mean: +(x.sum / samples.length).toFixed(4) }));
  };
  const half = Math.floor(samples.length / 2), older = samples.slice(0, half), newer = samples.slice(half);
  const grew = [];
  const check = (label, f, floor) => {
    for (const k of keys(f)) {
      const m = arr => { const v = arr.map(s => f(s)?.[k]).filter(x => typeof x === 'number'); return v.length ? v.reduce((a, b) => a + b, 0) / v.length : 0; };
      const a = m(older), b = m(newer);
      if (half >= 10 && b > floor && b > 2 * a) grew.push({ what: `${label} ${k}`, before: +a.toFixed(4), now: +b.toFixed(4) });
    }
  };
  check('CPU', s => s.cpu, 0.02);
  check('writes', s => s.writes, 100_000);
  check('frames', s => s.app?.frames && { p95: s.app.frames.p95, janky: s.app.frames.janky / Math.max(1, s.app.frames.n) }, 0);
  return {
    samples: samples.length, from: samples[0].t, to: samples.at(-1).t,
    cpu: by(s => s.cpu), writes: by(s => s.writes),
    mem: by(s => s.mem && { available: s.mem.available, swapUsed: s.mem.swapTotal - s.mem.swapFree }),
    loop: by(s => s.loop), frames: by(s => s.app?.frames && { p50: s.app.frames.p50, p95: s.app.frames.p95, p99: s.app.frames.p99 }),
    battery: by(s => s.app && { currentMa: s.app.currentMa, tempC: s.app.tempC }),
    topCpu: tops('topCpu', 2), topWrites: tops('topWrites', 3), grew,
  };
}
