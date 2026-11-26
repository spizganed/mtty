// Writes a state file so that a kill at any moment leaves the old file or the new file, never a part of one.
// Android stops mttyd with SIGKILL when it needs memory. A plain write that a kill stops leaves a cut file,
// readJson then gives {}, and the next save writes over the data of the user.
import { closeSync, fsyncSync, openSync, realpathSync, renameSync, statSync, writeSync } from 'node:fs';

/** Writes [data] to [path] through a temporary file and a rename. A link stays a link: the file that it names changes. */
export function writeAtomic(path, data, opts = {}) {
  let file = path, mode = opts.mode ?? 0o644;
  try { file = realpathSync(path); mode = opts.mode ?? (statSync(file).mode & 0o7777); } catch {}
  const tmp = `${file}.${process.pid}.tmp`;
  const fd = openSync(tmp, 'w', mode);
  try { writeSync(fd, typeof data === 'string' ? data : Buffer.from(data)); fsyncSync(fd); } finally { closeSync(fd); }
  renameSync(tmp, file);
}
