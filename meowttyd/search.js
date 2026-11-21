// Search in the text of the chats (History search). Pure: no I/O. The caller gives each chat file and its lines.

/** The message text of one transcript line of any file store (Claude Code, Codex, pi, the bridges), or null. */
export function lineText(line) {
  let e;
  try { e = JSON.parse(line); } catch { return null; }
  if (!e || typeof e !== 'object') return null;
  const parts = c => (typeof c === 'string' ? c : Array.isArray(c) ? c.filter(x => x && (x.type === 'text' || x.type === 'input_text' || x.type === 'output_text')).map(x => x.text || '').join('\n') : '');
  // Claude Code and the bridges: { type: user|assistant, message: { content } }. Skip the side chains and the meta lines.
  if ((e.type === 'user' || e.type === 'assistant') && e.message && !e.isSidechain && !e.isMeta) return clean(parts(e.message.content));
  // Codex: { type: response_item, payload: { type: message, content } }.
  if (e.type === 'response_item' && e.payload?.type === 'message') return clean(parts(e.payload.content));
  // pi and Oh My Pi: { type: message, message: { role, content } }.
  if (e.type === 'message' && (e.message?.role === 'user' || e.message?.role === 'assistant')) return clean(parts(e.message.content));
  // An Antigravity transcript: USER_INPUT and PLANNER_RESPONSE steps.
  if (e.type === 'USER_INPUT' || e.type === 'PLANNER_RESPONSE') return clean(String(e.content || ''));
  return null;
}

// The system reminders and the image tags are not what the user or the agent wrote.
const clean = t => t.replace(/<system-reminder>[\s\S]*?<\/system-reminder>/g, '').replace(/<\/?(?:USER_REQUEST|image)[^>]*>/g, '').trim() || null;

/** About [width] characters of [text] around the first hit of [q] (any case), on one line. Null when [text] has no hit. */
export function snippet(text, q, width = 90) {
  const at = text.toLowerCase().indexOf(q.toLowerCase());
  if (at < 0) return null;
  const from = Math.max(0, at - Math.floor((width - q.length) / 2));
  const to = Math.min(text.length, from + width);
  return `${from > 0 ? '…' : ''}${text.slice(from, to).replace(/\s+/g, ' ').trim()}${to < text.length ? '…' : ''}`;
}

/** The first hit of [q] in the lines of one chat file: { snippet, count } (count: the lines with a hit), or null. */
export function searchLines(lines, q) {
  const low = q.toLowerCase();
  let first = null, count = 0;
  for (const line of lines) {
    if (!line || !line.toLowerCase().includes(low)) continue; // a cheap test before the JSON parse
    const text = lineText(line);
    const s = text && snippet(text, q);
    if (!s) continue;
    count++;
    first ??= s;
  }
  return first ? { snippet: first, count } : null;
}
