// Follows a chat file (a transcript) that an agent appends to: reads the new lines and parses them into chat items.
// It keeps the file, how far it read and the part line at the end. A test needs only a temp file.
import { closeSync, openSync, readSync, statSync } from 'node:fs';

/** A new window of a big chat shows the end of it: it reads the last 3 MB first. */
export const TAIL_BYTES = 3 * 1024 * 1024;
/** The most that the first read of a big chat takes from its end (pictures make a chat big with few messages). */
export const TAIL_MAX_BYTES = 48 * 1024 * 1024;

export function createTail(tailBytes = TAIL_BYTES, maxBytes = TAIL_MAX_BYTES) {
  let file, offset = 0, rest = '';
  return {
    /** The file now followed. undefined: none chosen yet. null: the window has none. */
    get file() { return file; },
    /** Sets the file only: the next [switchTo] starts it from the top. */
    set file(f) { file = f; },
    /** Follow another file from its start. */
    switchTo(f) { file = f; offset = 0; rest = ''; },
    /**
     * Reads the bytes after the offset and returns the items of the whole lines. A part line waits for the next read.
     * With [tail], the first read of a file bigger than [tailBytes] starts near its end and drops the part line at the cut.
     * It reads twice as far back each time until it has [want] items, the whole file or [maxBytes]. A chat with pictures
     * holds few messages in 3 MB: the bubble showed only the last few (user bug, 2026-11-26).
     */
    read(parse, tail = false, want = 0) {
      let size;
      try { size = statSync(file).size; } catch { return []; }
      if (size < offset) { offset = 0; rest = ''; }
      if (size === offset) return [];
      if (!(tail && offset === 0 && size > tailBytes)) {
        const lines = (rest + readRange(file, offset, size)).split('\n');
        offset = size;
        rest = lines.pop();
        return lines.flatMap(parse);
      }
      for (let bytes = tailBytes; ; bytes *= 2) {
        const from = Math.max(0, size - bytes);
        const lines = readRange(file, from, size).split('\n');
        if (from > 0) lines.shift(); // the part line at the cut
        const last = lines.pop();
        const items = lines.flatMap(parse);
        if (items.length >= want || from === 0 || bytes >= maxBytes) { offset = size; rest = last; return items; }
      }
    },
  };
}

/** The text of the bytes [from] to [to] of [file]. */
function readRange(file, from, to) {
  const fd = openSync(file, 'r');
  const buf = Buffer.alloc(to - from);
  try { readSync(fd, buf, 0, buf.length, from); } finally { closeSync(fd); }
  return buf.toString('utf8');
}

/**
 * Puts [notes] into [items] by time: each note goes before the first item that is newer. An item with no time keeps its
 * place; the notes that are newer than every item go at the end. Both lists are in time order.
 */
export function mergeByTime(items, notes) {
  if (!notes.length) return items;
  const out = [];
  let n = 0;
  for (const it of items) {
    while (n < notes.length && it.ts != null && (notes[n].ts ?? Infinity) < it.ts) out.push(notes[n++]);
    out.push(it);
  }
  return out.concat(notes.slice(n));
}

/**
 * The error of a Claude Code run that never ran a turn (a `claude -p` that failed to sign in), from the text of its chat file.
 * Claude Code writes such an error as an assistant line of the model "<synthetic>" with `isApiErrorMessage`. A real reply
 * (any other model) means the chat ran: null. Null too for a file with no error.
 */
export function runFailure(text) {
  let error = null;
  for (const line of text.split('\n')) {
    if (!line.includes('"assistant"')) continue;
    let e;
    try { e = JSON.parse(line); } catch { continue; }
    if (e.type !== 'assistant') continue;
    if (e.message?.model !== '<synthetic>') return null;
    if (e.isApiErrorMessage && error === null) {
      const c = e.message?.content;
      error = (Array.isArray(c) ? c.filter(x => x.type === 'text').map(x => x.text).join('\n') : String(c || '')).trim() || String(e.error || 'Failed');
    }
  }
  return error;
}
