// The size of a saved chat in tokens, before a resume (the app warns about a big one: docs/PROTOCOL.md, chat-size).
// Claude Code and Codex write the context of each turn in their transcripts: the last value is the context that a resume sends
// again. Other agents: an estimate from the file size.

/** Bytes of a transcript file for one token, for the estimate: JSON keys, tool records and ids make a line much longer than its text. */
export const BYTES_PER_TOKEN = 6;

/**
 * The context of the last turn in [tail] (the end of a transcript, JSONL), or null. Claude Code: the usage of the last
 * assistant message (input, cache read, cache write and output). Codex: the last token_count event.
 * Returns { tokens, window } (window: the context window when the transcript names it, else null).
 */
export function lastContext(tail) {
  const lines = tail.split('\n');
  for (let i = lines.length - 1; i >= 0; i--) {
    const l = lines[i];
    if (!l.includes('usage')) continue;
    let e;
    try { e = JSON.parse(l); } catch { continue; } // the first line of a tail can be cut
    const u = e?.message?.usage;
    if (u && typeof u.input_tokens === 'number') {
      const tokens = u.input_tokens + (u.cache_read_input_tokens || 0) + (u.cache_creation_input_tokens || 0) + (u.output_tokens || 0);
      if (tokens > 0) return { tokens, window: null };
    }
    const info = e?.type === 'event_msg' && e.payload?.type === 'token_count' ? e.payload.info : null;
    const t = info?.last_token_usage?.total_tokens;
    if (typeof t === 'number' && t > 0) return { tokens: t, window: info.model_context_window || null };
  }
  return null;
}

/** The estimate for a transcript of [bytes] with no usage records. */
export const estimate = bytes => Math.round(bytes / BYTES_PER_TOKEN);
