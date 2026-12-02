// Small text helpers that many parts of mttyd use. Pure: no I/O.

const MAX_FIELD = 4000;
/** [s] cut to MAX_FIELD characters, with an ellipsis line when it was longer. */
export const cut = s => (s.length > MAX_FIELD ? s.slice(0, MAX_FIELD) + '\n…' : s);

/**
 * The output of a command as a terminal shows it. "\r" starts the line again, so a progress bar ("####  77.1%" written again
 * and again) stays one line.
 * push(chunk) gives the lines that ended in this chunk. lines() gives the last [max] lines, with the open line last.
 */
export function outputLog(max) {
  const done = [];
  let cur = '';
  let cr = false;
  return {
    push(chunk) {
      const ended = [];
      for (const ch of String(chunk)) {
        if (cr) { cr = false; if (ch === '\n') { ended.push(cur); cur = ''; continue; } cur = ''; }
        if (ch === '\r') cr = true;
        else if (ch === '\n') { ended.push(cur); cur = ''; }
        else cur += ch;
      }
      const kept = ended.map(l => l.trimEnd()).filter(l => l.trim());
      done.push(...kept);
      if (done.length > max) done.splice(0, done.length - max);
      return kept;
    },
    lines() { return [...done, ...(cur.trim() ? [cur.trimEnd()] : [])].slice(-max).map(l => l.slice(0, 200)); },
    last() { return (this.lines().at(-1) || '').trim(); },
  };
}

/**
 * The title of a terminal window as the app shows it. Claude Code puts a spinner glyph (✳, ✶, ◑, *) before its title, other
 * agents a braille spinner: \p{So} holds them all, and a path title ("~/p/x") keeps its "~". OpenCode puts "OC | " before the
 * chat title: the agent mark of the app says that already.
 */
export const plainTitle = title => (title || '').replace(/^[\p{So}·*\s]+/u, '').replace(/^OC\s*\|\s*/, '');

/** Pure: the KEY=VALUE pairs of a shell env file (the key files of mtty: omp.env, opencode.env). */
export function envFile(text) {
  const out = {};
  for (const raw of String(text || '').split('\n')) {
    const m = /^\s*(?:export\s+)?([A-Za-z_]\w*)=(.*)$/.exec(raw);
    if (!m) continue;
    let v = m[2].trim();
    if ((v.startsWith('"') && v.endsWith('"')) || (v.startsWith("'") && v.endsWith("'"))) v = v.slice(1, -1);
    out[m[1]] = v;
  }
  return out;
}

/**
 * Pure: [line] split into words as a POSIX shell splits them, with no expansion and no shell: 'single quotes' keep all,
 * "double quotes" keep all but a backslash before " \ $ or `, and a backslash outside quotes keeps the next character.
 * Throws on an open quote.
 */
export function shellWords(line) {
  const words = [];
  let cur = '', has = false, q = null;
  const s = String(line ?? '');
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    if (q === "'") { if (c === "'") q = null; else cur += c; continue; }
    if (q === '"') {
      if (c === '"') q = null;
      else if (c === '\\' && i + 1 < s.length && '"\\$`'.includes(s[i + 1])) cur += s[++i];
      else cur += c;
      continue;
    }
    if (c === "'" || c === '"') { q = c; has = true; continue; }
    if (c === '\\' && i + 1 < s.length) { cur += s[++i]; has = true; continue; }
    if (/\s/.test(c)) { if (has || cur) words.push(cur); cur = ''; has = false; continue; }
    cur += c;
  }
  if (q) throw new Error(`open ${q} quote in: ${s}`);
  if (has || cur) words.push(cur);
  return words;
}
