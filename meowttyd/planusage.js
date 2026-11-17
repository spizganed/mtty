// Live plan usage of a Claude Code account, from the OAuth usage API. Pure parts and one fetch function.
// The user allowed meowttyd to read the access token of each account for this one purpose (2026-11-17). The token stays
// inside `fetchPlanUsage`: it is never logged, stored or sent, and the login file is never written or refreshed.
import { readFileSync } from 'node:fs';
import { join } from 'node:path';

export const POLL_MS = 30_000; // the poll interval while an app is connected
export const SLOW_MS = 60_000; // after a 429 or a 401
export const MAX_MS = 300_000; // the longest wait after 429s in a row

const windowOf = w => (w && typeof w.utilization === 'number'
  ? { used_percentage: w.utilization, resets_at: Math.floor(Date.parse(w.resets_at) / 1000) || null } : null);

/** The answer of the API as the status line shape: { fiveHour, sevenDay, windows }. Null when it has neither window. */
export function parsePlanUsage(json) {
  const fiveHour = windowOf(json?.five_hour), sevenDay = windowOf(json?.seven_day);
  if (!fiveHour && !sevenDay) return null;
  const windows = [['seven_day_opus', 'Opus'], ['seven_day_sonnet', 'Sonnet']]
    .map(([k, name]) => [windowOf(json[k]), name]).filter(([w]) => w)
    .map(([w, name]) => ({ label: `${name} (7 days)`, ...w }));
  return { fiveHour, sevenDay, windows };
}

/**
 * The next state of one account's poll after an answer. [status]: the HTTP status, 0 for no answer or no token. [now] is in ms.
 * A 429 or a 401 waits 60 s; each 429 in a row doubles the wait, up to 5 min. After a 429 the account polls every 60 s, not 30 s:
 * the endpoint limits its callers (measured 2026-11-17: 30 s polls plus extra calls got 429, 75 s apart got 200).
 */
export function pollStep(state, status, data, now) {
  if (status === 200 && data) return { data, at: now, stale: false, fails: 0, slow: !!state?.slow, next: now + (state?.slow ? SLOW_MS : POLL_MS) };
  const fails = status === 429 ? (state?.fails || 0) + 1 : 0;
  // 401: the token is old; Claude Code refreshes it on its next run. The old data stays but is stale.
  return {
    data: state?.data || null, at: state?.at || 0, stale: status === 401 || state?.stale || false, fails, slow: status === 429 || !!state?.slow,
    next: now + (status === 429 ? Math.min(SLOW_MS * 2 ** (fails - 1), MAX_MS) : status === 401 || state?.slow ? SLOW_MS : POLL_MS),
  };
}

/**
 * The time (ms) of the plan numbers in a Claude Code status line, or 0 when unknown. The numbers come from the last request,
 * and the prompt cache expires one TTL after it. The file time is no sample time: Claude Code writes the file again with the
 * same old numbers. Was: the file time, so an old status line won over a newer poll and the rings flipped by 1 % (task W).
 */
export function statusSampleAt(status) {
  const c = status?.prompt_cache, ttl = { '5m': 300, '1h': 3600 }[c?.ttl];
  return typeof c?.expires_at === 'number' && ttl ? (c.expires_at - ttl) * 1000 : 0;
}

/**
 * The limits to show: the status line numbers [base] ({ fiveHour, sevenDay }, seen at [baseAt] ms) or the poll [poll]
 * ({ data, at, stale }). The newest wins. Stale poll data (a 401) never wins: the status line numbers show.
 */
export function pickLimits(base, baseAt, poll) {
  if (!poll?.data || poll.stale || poll.at < baseAt) return base;
  return { fiveHour: poll.data.fiveHour || base?.fiveHour || null, sevenDay: poll.data.sevenDay || base?.sevenDay || null };
}

/** [usage] with the newest limits (see pickLimits). The model windows of the poll join the ones that it has. */
export function overlayUsage(usage, baseAt, poll) {
  if (!usage) return usage;
  const l = pickLimits({ fiveHour: usage.fiveHour, sevenDay: usage.sevenDay }, baseAt, poll);
  if (l.fiveHour === usage.fiveHour && l.sevenDay === usage.sevenDay) return usage;
  const have = usage.windows || [];
  const add = (poll.data.windows || []).filter(w => !have.some(o => o.label === w.label));
  return { ...usage, fiveHour: l.fiveHour, sevenDay: l.sevenDay, windows: add.length ? [...have, ...add] : usage.windows };
}

/** One request for the config folder [dir]. Resolves { status, data }. Status 0: no login or no network. */
export async function fetchPlanUsage(dir, fetchFn = fetch) {
  let token;
  try { token = JSON.parse(readFileSync(join(dir, '.credentials.json'), 'utf8'))?.claudeAiOauth?.accessToken; } catch { return { status: 0, data: null }; }
  if (!token) return { status: 0, data: null };
  try {
    const r = await fetchFn('https://api.anthropic.com/api/oauth/usage', {
      headers: { Authorization: `Bearer ${token}`, 'anthropic-beta': 'oauth-2025-04-20' }, signal: AbortSignal.timeout(15_000),
    });
    return { status: r.status, data: r.status === 200 ? parsePlanUsage(await r.json()) : null };
  } catch { return { status: 0, data: null }; }
}
