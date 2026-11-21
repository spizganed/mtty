// Scheduled chats: a prompt that starts a chat with an agent at set times. Pure: no I/O. Times are local.
// A schedule: { id, name, cwd, harness, model, prompt, repeat: 'once' | 'daily' | 'weekdays' | 'hours', at: 'HH:MM'
// (once: 'YYYY-MM-DDTHH:MM'), every: hours (repeat 'hours'), on: true|false, last: ms of the last run }.

const REPEATS = new Set(['once', 'daily', 'weekdays', 'hours']);

/** The schedule [s] in a safe shape, or null when it cannot run (the app sends it; meowttyd keeps it). */
export function cleanSchedule(s) {
  if (!s || typeof s !== 'object' || !REPEATS.has(s.repeat)) return null;
  const prompt = String(s.prompt || '').trim(), cwd = String(s.cwd || '').trim(), harness = String(s.harness || '').trim();
  if (!prompt || !cwd.startsWith('/') || !/^[\w-]{1,40}$/.test(harness)) return null;
  const at = String(s.at || '');
  if (s.repeat === 'once' ? Number.isNaN(Date.parse(at)) : s.repeat !== 'hours' && !/^([01]\d|2[0-3]):[0-5]\d$/.test(at)) return null;
  const every = Math.round(Number(s.every) || 0);
  if (s.repeat === 'hours' && (every < 1 || every > 168)) return null;
  return {
    id: /^[\w-]{1,40}$/.test(s.id || '') ? s.id : `s${Date.now().toString(36)}`, name: String(s.name || prompt).trim().slice(0, 80),
    cwd, harness, model: s.model ? String(s.model).slice(0, 120) : null, prompt: prompt.slice(0, 20_000),
    repeat: s.repeat, at, every: s.repeat === 'hours' ? every : null, on: s.on !== false, last: Number(s.last) || 0,
  };
}

/** The next run of [s] after [from] (ms), or null when it will not run again. */
export function nextRun(s, from) {
  if (!s.on) return null;
  if (s.repeat === 'once') { const t = Date.parse(s.at); return s.last ? null : t; }
  if (s.repeat === 'hours') return (s.last || from) + s.every * 3600_000;
  const [h, m] = s.at.split(':').map(Number);
  const d = new Date(from);
  d.setSeconds(0, 0);
  d.setHours(h, m);
  if (d.getTime() <= from) d.setDate(d.getDate() + 1);
  while (s.repeat === 'weekdays' && (d.getDay() === 0 || d.getDay() === 6)) d.setDate(d.getDate() + 1);
  return d.getTime();
}

/** True when [s] must run at [now]: its next run after its last run (or after [since], meowttyd's start) is due. */
export function isDue(s, now, since) {
  if (!s.on) return false;
  const t = nextRun(s, s.last || since);
  return t !== null && t <= now;
}
