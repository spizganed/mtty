// Chat titles from a small model, for the agents that write no title of their own (Codex, pi, Oh My Pi, Cursor, Grok, DeepSeek,
// the local models). Claude Code, OpenCode, Hermes and Antigravity keep their own titles. Pure: no I/O.

/** The harness kinds whose chats get a made title. */
export const TITLE_KINDS = new Set(['codex', 'pi', 'pimono', 'omp', 'local', 'cursor', 'grok', 'deepseek']);

/** A first message this short is a title already: no model call. */
export const needsTitle = first => typeof first === 'string' && first.trim().split(/\s+/).length > 6;

/** The prompt for the model: the first message of the chat, cut to 2000 characters. */
export function titlePrompt(first) {
  return 'Write a title of 2 to 6 words for a chat with a coding agent that starts with the message below. ' +
    'Answer with the title only: no quotes, no period, no markdown.\n\n<message>\n' + String(first).slice(0, 2000) + '\n</message>';
}

/** The title from the JSON output of `claude -p --output-format json`, or null when it is not a usable title. */
export function parseTitle(stdout) {
  let r;
  try { r = JSON.parse(stdout); } catch { return null; }
  if (r?.is_error || typeof r?.result !== 'string') return null;
  const t = r.result.split('\n').map(l => l.trim()).find(Boolean)?.replace(/^["'`*#\s]+|["'`*.\s]+$/g, '').replace(/^title:\s*/i, '');
  return t && t.length <= 80 && t.split(/\s+/).length <= 10 ? t : null;
}
