// Follows a chat file (a transcript) that an agent appends to: reads the new lines and parses them into chat items.
// It keeps the file, how far it read and the part line at the end. A test needs only a temp file.
import { closeSync, openSync, readSync, statSync } from 'node:fs';

/** A new window of a big chat shows the end of it: it reads the last 3 MB only. */
export const TAIL_BYTES = 3 * 1024 * 1024;

export function createTail(tailBytes = TAIL_BYTES) {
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
     */
    read(parse, tail = false) {
      let size;
      try { size = statSync(file).size; } catch { return []; }
      if (size < offset) { offset = 0; rest = ''; }
      if (size === offset) return [];
      const cut = tail && offset === 0 && size > tailBytes;
      if (cut) offset = size - tailBytes;
      const fd = openSync(file, 'r');
      const buf = Buffer.alloc(size - offset);
      try { readSync(fd, buf, 0, buf.length, offset); } finally { closeSync(fd); }
      offset = size;
      const lines = (rest + buf.toString('utf8')).split('\n');
      if (cut) lines.shift();
      rest = lines.pop();
      return lines.flatMap(parse);
    },
  };
}
