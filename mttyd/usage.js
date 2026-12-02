// The usage message that the app shows (the rings, the model pill): built from what each kind of agent reports.
// Pure functions: the input is what the agent wrote, the output is the object for `{ t: 'usage', usage }`.

/** "claude-opus-4-1-20250805" shows as "Opus 4.1". The prefix of the Hermes plugin goes: "claude-subscription-directsdk-experimental:haiku" shows as "Haiku". */
// A "provider/model" id of an ACP agent (DeepSeek Harness) shows the model only.
// A display name drops its maker prefix: "Claude Haiku 5.5" shows as "Haiku 5.5".
// Only a Claude id gets a made name ("Haiku 5.5"). Another id keeps its spelling: the app shows the name of its model list.
export const prettyModel = id => {
  const bare = id.replace(/^claude-subscription[\w-]*:/, 'claude-').replace(/^[\w.-]+\//, '').replace(/\[.*\]$/, '').replace(/^(Claude|Gemini) (?=\S)/, '');
  // Gemini ids of the tiered, internal line ("gemini-4-hydrogen-tiered-high") show the code name and the version: "Hydrogen 4".
  const tiered = /^gemini-(\d+(?:\.\d+)?)-([a-z]+)-tiered(?:-[a-z]+)?$/.exec(bare);
  if (tiered) return `${tiered[2][0].toUpperCase()}${tiered[2].slice(1)} ${tiered[1]}`;
  if (!/^claude-|^(opus|sonnet|haiku|fable)\b/.test(bare)) return bare;
  return bare.replace(/^claude-/, '').replace(/-(\d+)-(\d+)(?:-\d+)?$/, ' $1.$2').replace(/^./, c => c.toUpperCase());
};

function contextWindowOf(st) {
  const all = st.modelUsage || {};
  if (all[st.model]) return all[st.model];
  const keys = Object.keys(all);
  if (keys.length === 1) return all[keys[0]];
  const base = String(st.model || '').replace(/\[.*\]$/, '');
  const hit = keys.filter(k => base && (k.startsWith(base) || base.startsWith(k.replace(/\[.*\]$/, ''))));
  return hit.length === 1 ? all[hit[0]] : null;
}

/** The context of the last request, from a chat-only (headless) state [st]. */
export function headlessContext(st) {
  // The key of modelUsage can differ from the init model (a date or a [1m] suffix): fall back to the only entry,
  // or to the one key that starts like the model. With several models and no match, the size is unknown.
  const u = st.lastUsage, size = contextWindowOf(st)?.contextWindow;
  if (!u || !size) return null;
  const used = (u.input_tokens || 0) + (u.cache_read_input_tokens || 0) + (u.cache_creation_input_tokens || 0);
  return { used_percentage: Math.min(100, (used / size) * 100), total_input_tokens: used, context_window_size: size };
}

/** The prompt cache of a chat-only session: it lives from the last reply on, 1 h if the last cache write went to the 1 h cache, else 5 min. */
export function headlessCache(st) {
  const u = st.lastUsage;
  if (!u || !st.lastUsageAt || !((u.cache_read_input_tokens || 0) + (u.cache_creation_input_tokens || 0))) return null;
  const ttl = u.cache_creation?.ephemeral_1h_input_tokens > 0 ? '1h' : st.cacheTtl || '5m';
  const used = (u.input_tokens || 0) + (u.cache_read_input_tokens || 0) + (u.cache_creation_input_tokens || 0);
  return { ttl, expiresAt: st.lastUsageAt + (ttl === '1h' ? 3600 : 300), hitRatio: null, coldTokens: used };
}

/** The usage of a chat-only session, or null before the first message names a model. */
export const headlessUsage = st => (st.model ? {
  fiveHour: st.limits?.fiveHour || null, sevenDay: st.limits?.sevenDay || null, context: headlessContext(st), model: prettyModel(st.model), modelId: st.model,
  effort: st.effort || null, cache: headlessCache(st),
  windows: (st.limits?.extra || []).map(x => ({ label: x.label, used_percentage: x.used_percentage, resets_at: x.resets_at })),
} : null);

/** A turn with no line from the agent for this long counts as silent (see headlessWorking). */
export const STALL_MS = 20_000;

/**
 * The working row of a chat-only session: the message and a signature that changes when the message changes. [now] is in ms.
 * [retries]: the agent reports its own failed requests (Claude Code, Codex and pi send api_retry). Its silence is a long think
 * (Claude Code streams no line while it thinks), so "No answer from the service" is only for the agents that report none.
 */
export function headlessWorking(st, now, { retries = false } = {}) {
  // A retry: its count, its cause and the wait before the next try: "Retry 2/3: No connection to the service · next try in 4 s".
  const count = st.retry ? `Retry ${st.retry.attempt}${st.retry.max ? `/${st.retry.max}` : ''}` : null;
  const wait = st.retry?.until ? Math.ceil((st.retry.until - now) / 1000) : 0;
  // An agent that reports no retries (Hermes, and ACP agents in general) is only silent: after STALL_MS with no line, no tool
  // that runs and no question to the user, the line says for how long. A long think streams its thoughts, so it is not silent.
  const quiet = st.busy && !st.retry && !st.pending?.size && !st.running?.size && st.lastAt ? now - st.lastAt : 0;
  const why = st.retry ? [st.retry.cause, wait > 0 ? `next try in ${wait} s` : null].filter(Boolean).join(' · ') : '';
  // No line since the user's message: the agent has not taken it (a dead or frozen process). The service was never asked.
  const untaken = quiet && st.sentAt > st.lastAt ? now - st.sentAt : 0;
  const detail = st.retry ? (why ? `${count}: ${why}` : count)
    : untaken ? (untaken >= STALL_MS ? `No answer since your message for ${Math.floor(untaken / 1000)} s. If it stays, close the chat and resume it from History` : null)
    : quiet >= STALL_MS && !retries ? `No answer from the service for ${Math.floor(quiet / 1000)} s` : null;
  // The app shows a spinner and only this reason: no word, time or tokens (the tool calls show the progress).
  const working = st.busy ? { detail } : null;
  return { working, sig: working ? `busy|${detail}` : 'null' };
}

/** The usage of a Claude Code window, from the JSON that its status line writes. */
export const claudeStatusUsage = status => ({
  fiveHour: status.rate_limits?.five_hour || null,
  sevenDay: status.rate_limits?.seven_day || null,
  context: status.context_window || null,
  // A Claude id gets the short name ("Sonnet 5.5"): Claude Code shows a new id as it is ("Claude-sonnet-5-5").
  model: (/^claude-/.test(status.model?.id || '') ? prettyModel(status.model.id) : status.model?.display_name) || null,
  modelId: status.model?.id || null,
  effort: status.model?.id?.startsWith('claude-') ? status.effort?.level || null : null, // other models ignore it
  // The warm cache of Claude Code: it holds the context cheap until expires_at (s since 1970). The usage sheet shows the clock.
  cache: status.prompt_cache?.expires_at ? {
    ttl: status.prompt_cache.ttl, expiresAt: status.prompt_cache.expires_at, hitRatio: status.prompt_cache.hit_ratio ?? null,
    coldTokens: status.prompt_cache.recache_tokens_if_cold ?? null,
  } : null,
});

/**
 * The usage of a Codex window. [usage] comes from the rollout file. The pill shows the name of the model ("Luna 6.0"), not its id.
 * [chosen] is the model and effort that the user picked in the app: it shows until a new turn reports its own, and then [dropChosen] is true.
 * It sets [chosen].base to the first report (the model of the window before the pick).
 */
export function codexShownUsage(usage, chosen, ownModels) {
  if (!usage) return { usage, dropChosen: false };
  const nameOf = id => ownModels.find(m => m.id === id)?.name;
  let shown = { ...usage, model: nameOf(usage.modelId) || usage.model };
  if (!chosen) return { usage: shown, dropChosen: false };
  const reported = `${usage.modelId}|${usage.effort}`;
  chosen.base ??= reported;
  if (reported !== chosen.base) return { usage: shown, dropChosen: true };
  shown = {
    ...shown,
    ...(chosen.modelId ? { modelId: chosen.modelId, model: nameOf(chosen.modelId) || chosen.modelId } : {}),
    effort: chosen.effort ?? usage.effort,
  };
  return { usage: shown, dropChosen: false };
}

/** The usage of a pi window: the base from the extension plus the cost of the chat file. */
export const piShownUsage = (base, spent) => (base && spent ? { ...base, cost: spent.cost, tokens: spent.tokens } : base);

/**
 * The plan limits of the account are the same in every chat. A new chat reports its own only after its first request:
 * until then it shows [limits] ({ fiveHour, sevenDay }) of an earlier chat. A window that has reset since is left out.
 * [now] is in s since 1970.
 */
export function seedLimits(usage, limits, now) {
  const fresh = w => (w && !(w.resets_at && w.resets_at < now) ? w : null);
  return { ...usage, fiveHour: usage.fiveHour || fresh(limits?.fiveHour), sevenDay: usage.sevenDay || fresh(limits?.sevenDay) };
}

/** The usage of a new Claude Code window before its first status line: the default model and the limits of an earlier chat, or null. */
export function claudeSeedUsage(modelId, limits, now) {
  const u = seedLimits({ fiveHour: null, sevenDay: null, context: null, model: modelId ? prettyModel(modelId) : null, modelId: modelId || null, effort: null, cache: null }, limits, now);
  return u.model || u.fiveHour || u.sevenDay ? u : null;
}

/** The weekly windows of one model ("Fable (7 days)") from the `get_usage` answer of Claude Code. resets_at is an ISO date there. */
export const scopedWindows = rateLimits => (rateLimits?.model_scoped || []).filter(m => m?.display_name).map(m => ({
  label: `${m.display_name} (7 days)`, used_percentage: m.utilization ?? 0, resets_at: Math.floor(Date.parse(m.resets_at) / 1000) || null,
}));
