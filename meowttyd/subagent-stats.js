// The numbers of one Claude Code subagent, from its transcript lines (agent-<id>.jsonl). Pure: no I/O.
// Claude Code writes one line for each content block, so one reply (message.id) can come several times: count it once.

/**
 * [text] is the transcript, [windowOf] maps a model id to its context window (or undefined).
 * Returns { model, contextUsed, contextWindow, cacheTtl, cacheAt, input, output, cacheRead, cacheWrite, turns, toolCalls, startedAt, endedAt }.
 * A field with no data is left out. cacheAt and the times are epoch ms.
 */
export function subagentStats(text, windowOf = () => undefined) {
  const replies = new Map();
  let startedAt, endedAt, toolCalls = 0;
  for (const line of text.split('\n')) {
    if (!line) continue;
    let e;
    try { e = JSON.parse(line); } catch { continue; }
    const t = Date.parse(e.timestamp);
    if (!Number.isNaN(t)) { startedAt ??= t; endedAt = t; }
    if (e.type !== 'assistant' || !e.message?.usage) continue;
    for (const c of e.message.content || []) if (c?.type === 'tool_use') toolCalls++;
    replies.set(e.message.id || e.uuid, { model: e.message.model, usage: e.message.usage, at: t });
  }
  const list = [...replies.values()];
  const s = { turns: list.length, toolCalls, input: 0, output: 0, cacheRead: 0, cacheWrite: 0 };
  for (const r of list) {
    s.input += r.usage.input_tokens || 0;
    s.output += r.usage.output_tokens || 0;
    s.cacheRead += r.usage.cache_read_input_tokens || 0;
    s.cacheWrite += r.usage.cache_creation_input_tokens || 0;
  }
  const last = list[list.length - 1];
  if (last) {
    const u = last.usage;
    s.model = last.model;
    s.contextUsed = (u.input_tokens || 0) + (u.cache_read_input_tokens || 0) + (u.cache_creation_input_tokens || 0);
    const w = windowOf(last.model);
    if (w) s.contextWindow = w;
    if (s.contextUsed && !Number.isNaN(last.at)) {
      s.cacheTtl = u.cache_creation?.ephemeral_1h_input_tokens > 0 ? '1h' : '5m';
      s.cacheAt = last.at;
    }
  }
  if (startedAt !== undefined) { s.startedAt = startedAt; s.endedAt = endedAt; }
  if (!s.model) delete s.model;
  return s;
}
