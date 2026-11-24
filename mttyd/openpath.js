// The file that an agent named in a reply. Agents write a path relative to the folder of the chat, a path in the phone
// storage ("Download/x.apk"), or only a file name ("INSTALL-LINUX.md" for docs/INSTALL-LINUX.md). Pure apart from [fs].
import { basename, dirname, join, resolve } from 'node:path';

/** The top folders of the phone storage: a relative path that starts with one of them is in /sdcard. */
const PHONE_TOPS = /^(Download|Documents|DCIM|Pictures|Movies|Music|Android)\//;
const SKIP = new Set(['node_modules', '.git', 'build', '.gradle', 'dist', 'target', '.cache']);
const MAX_DEPTH = 4;
const MAX_ENTRIES = 20_000;

/**
 * The full path of [raw] (a ":line" end already cut), or null. [base] is the folder of the chat. [fs] gives
 * exists(path) and list(dir) (names of a folder, [] on an error) and isDir(path).
 * Order: the path as written; a phone storage path in [sdcard]; the folders above [base]; the nearest match of the name or path end under [base], then under [home] and [sdcard].
 */
export function resolveNamed(raw, base, home, fs, sdcard = '/sdcard') {
  const first = raw.startsWith('~/') ? join(home, raw.slice(2)) : raw === '~' ? home : resolve(base, raw);
  if (fs.exists(first)) return first;
  if (PHONE_TOPS.test(raw) && fs.exists(join(sdcard, raw))) return join(sdcard, raw);
  if (!raw.trim() || raw.startsWith('/') || raw.startsWith('~')) return null;
  // A relative path of an agent that worked in another folder: the folders above the chat folder, then the home folder.
  for (let dir = dirname(base); dir !== dirname(dir); dir = dirname(dir)) if (fs.exists(join(dir, raw))) return join(dir, raw);
  // A name or the end of a path: the match nearest to the chat folder wins, then one anywhere under the home folder and the phone storage.
  const tail = '/' + raw.replace(/^\.?\//, '');
  const last = basename(raw);
  const seen = new Set();
  for (const root of [base, home, sdcard]) {
    let n = 0;
    let level = [root];
    for (let depth = 0; depth <= MAX_DEPTH && level.length; depth++) {
      const next = [];
      for (const dir of level) {
        for (const name of fs.list(dir)) {
          if (++n > MAX_ENTRIES) { level = []; break; }
          const path = join(dir, name);
          if (seen.has(path)) continue;
          seen.add(path);
          if (name === last && (path.endsWith(tail) || !raw.includes('/'))) return path;
          if (!SKIP.has(name) && !name.startsWith('.') && fs.isDir(path)) next.push(path);
        }
      }
      level = next.sort();
    }
  }
  return null;
}
