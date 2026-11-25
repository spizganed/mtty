// Usage history across chats: the tokens of each day for each agent, read from the stores of the agents. Pure: no I/O.
// Cost only where the agent writes it (pi and Oh My Pi, OpenCode): a price table of our own would go stale.

/** The local date (YYYY-MM-DD) of a time in ms. */
export const dayOf = ms => {
  const d = new Date(ms);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
};

/**
 * A reader of one transcript file of the [kind] 'claude', 'codex', 'pi' or 'agy' (Antigravity). [state] carries over between reads of the same
 * file (the file grows): the last message id (Claude Code writes one line for each content block of a reply, all with the
 * same usage), the last Codex total (Codex can repeat a token_count) and the folder of the chat. feed(line) gives { day, hour,
 * model, project, input, output, cacheRead, cacheWrite, cost } or null.
 */
export function usageReader(kind, state = {}) {
  const feed = line => {
    if (kind === 'agy') {
      // Antigravity: a PLANNER_RESPONSE line of brain/<id>/.system_generated/logs/transcript.jsonl has the tokens of one reply.
      if (!line.includes('"PLANNER_RESPONSE"')) return null;
      let a;
      try { a = JSON.parse(line); } catch { return null; }
      const when = Date.parse(a?.created_at || '');
      if (a?.type !== 'PLANNER_RESPONSE' || !Number.isFinite(when) || a.input_tokens == null) return null;
      return { day: dayOf(when), hour: new Date(when).getHours(), project: state.cwd || '', model: a.model || '', input: a.input_tokens || 0, output: a.output_tokens || 0, cacheRead: a.cache_read_tokens || 0, cacheWrite: 0, cost: 0 };
    }
    if (!line.includes(kind === 'codex' ? '"token_count"' : '"usage"') && !(kind === 'codex' && line.includes('"turn_context"'))
      && !(kind === 'pi' && line.includes('"type":"session"'))) return null;
    let e;
    try { e = JSON.parse(line); } catch { return null; }
    if (!e || typeof e !== 'object') return null;
    const at = Date.parse(e.timestamp || '') || (typeof e.timestamp === 'number' ? e.timestamp : NaN);
    const rec = (when, r) => ({ day: dayOf(when), hour: new Date(when).getHours(), project: state.cwd || '', ...r });
    if (kind === 'claude') {
      if (typeof e.cwd === 'string') state.cwd = e.cwd;
      const m = e.type === 'assistant' ? e.message : null, u = m?.usage;
      if (!u || !Number.isFinite(at) || (m.id && m.id === state.lastId) || m.model === '<synthetic>') return null;
      state.lastId = m.id;
      return rec(at, { model: m.model || '', input: u.input_tokens || 0, output: u.output_tokens || 0, cacheRead: u.cache_read_input_tokens || 0, cacheWrite: u.cache_creation_input_tokens || 0, cost: 0 });
    }
    if (kind === 'codex') {
      if (e.type === 'turn_context') { state.model = e.payload?.model || state.model; state.cwd = e.payload?.cwd || state.cwd; return null; }
      const info = e.type === 'event_msg' && e.payload?.type === 'token_count' ? e.payload.info : null;
      const last = info?.last_token_usage, total = info?.total_token_usage?.total_tokens;
      if (!last || !Number.isFinite(at) || total === state.lastTotal) return null;
      state.lastTotal = total;
      const cached = last.cached_input_tokens || 0;
      return rec(at, { model: state.model || '', input: Math.max(0, (last.input_tokens || 0) - cached), output: last.output_tokens || 0, cacheRead: cached, cacheWrite: last.cache_write_input_tokens || 0, cost: 0 });
    }
    // pi and Oh My Pi: the header names the folder; an assistant message has its usage and cost.
    if (e.type === 'session') { if (typeof e.cwd === 'string') state.cwd = e.cwd; return null; }
    const m = e.type === 'message' ? e.message : null, u = m?.role === 'assistant' ? m.usage : null;
    if (!u) return null;
    const when = Number.isFinite(at) ? at : m.timestamp;
    if (!Number.isFinite(when)) return null;
    return rec(when, { model: m.model || '', input: u.input || 0, output: u.output || 0, cacheRead: u.cacheRead || 0, cacheWrite: u.cacheWrite || 0, cost: typeof u.cost === 'number' ? u.cost : (u.cost?.total || 0) });
  };
  return { feed, state };
}

const zero = () => ({ input: 0, output: 0, cacheRead: 0, cacheWrite: 0, cost: 0, turns: 0 });
const add = (a, r) => { a.input += r.input || 0; a.output += r.output || 0; a.cacheRead += r.cacheRead || 0; a.cacheWrite += r.cacheWrite || 0; a.cost += r.cost || 0; a.turns += r.turns ?? 1; };

/**
 * Adds the record [r] of the agent [agent] to [days] ({ day: { agent: totals } }) and, when given, to [facets]
 * ({ day: { m: { model: totals }, p: { folder: totals }, h: { hour: totals } } }).
 */
export function addUsage(days, agent, r, facets) {
  add(((days[r.day] ??= {})[agent] ??= zero()), r);
  if (!facets) return;
  const f = (facets[r.day] ??= { m: {}, p: {}, h: {} });
  if (r.model) add((f.m[r.model] ??= zero()), r);
  if (r.project) add((f.p[r.project] ??= zero()), r);
  if (Number.isInteger(r.hour)) add((f.h[r.hour] ??= zero()), r);
}

/**
 * The facets of the days from [first] (YYYY-MM-DD) on, summed over the days and over several facet maps:
 * { models: { model: totals }, projects: { folder: totals }, hours: { hour: totals } }.
 */
export function sumFacets(maps, first) {
  const out = { models: {}, projects: {}, hours: {} };
  for (const m of maps) for (const [day, f] of Object.entries(m || {})) {
    if (day < first) continue;
    for (const [k, name] of [['m', 'models'], ['p', 'projects'], ['h', 'hours']]) {
      for (const [key, t] of Object.entries(f[k] || {})) add((out[name][key] ??= zero()), t);
    }
  }
  return out;
}

/** Joins several { day: { agent: totals } } maps into one. */
export function mergeDays(...maps) {
  const out = {};
  for (const m of maps) for (const [day, agents] of Object.entries(m || {})) for (const [agent, t] of Object.entries(agents)) {
    const a = ((out[day] ??= {})[agent] ??= { input: 0, output: 0, cacheRead: 0, cacheWrite: 0, cost: 0, turns: 0 });
    for (const k of Object.keys(a)) a[k] += t[k] || 0;
  }
  return out;
}

/** The last [n] days up to [today] (oldest first), each { day, agents }, with a day of no use as {}. */
export function lastDays(days, n, today) {
  const out = [];
  const end = new Date(`${today}T12:00:00`);
  for (let i = n - 1; i >= 0; i--) {
    const d = dayOf(end.getTime() - i * 86400_000);
    out.push({ day: d, agents: days[d] || {} });
  }
  return out;
}
