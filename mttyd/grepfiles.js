// Text search in the files of a folder, for the Files screen: ripgrep when it is installed, else grep.
// server.js has the message (`file-search`, docs/PROTOCOL.md).
import { execFile } from 'node:child_process';

/** Ours: the most hits that one search sends. */
export const MAX_HITS = 300;
/** Ours: the longest line text that a hit carries. */
const MAX_TEXT = 300;
const SKIP = ['.git', 'node_modules', 'build', '.gradle', 'dist', '.venv', '__pycache__'];

/** Parses `path:line:text` lines (rg and grep with -n and -H). The folder prefix goes. */
export function parseHits(out, dir) {
  const hits = [];
  const prefix = dir.endsWith('/') ? dir : `${dir}/`;
  for (const l of out.split('\n')) {
    const m = l.match(/^(.+?):(\d+):(.*)$/);
    if (!m) continue;
    const file = m[1].startsWith(prefix) ? m[1].slice(prefix.length) : m[1].replace(/^\.\//, '');
    hits.push({ file, line: Number(m[2]), text: m[3].slice(0, MAX_TEXT) });
    if (hits.length >= MAX_HITS) break;
  }
  return hits;
}

function run(cmd, args, cwd) {
  return new Promise((ok, fail) => execFile(cmd, args, { cwd, maxBuffer: 16 * 1024 * 1024, timeout: 15000 }, (e, out) => {
    // Exit code 1 is "no match"; a timeout or a full buffer still gives the lines so far.
    if (e && e.code === 'ENOENT') return fail(e);
    ok({ out: out || '', cut: !!e && e.code !== 1 });
  }));
}

/** Searches [q] (plain text, not a pattern) in the files under [dir]. [caseSensitive] false finds any case. */
export async function searchFiles(dir, q, caseSensitive = false) {
  const text = String(q || '');
  if (text.length < 2 || text.length > 200) throw new Error('Search for 2 to 200 characters.');
  const ci = caseSensitive ? [] : ['-i'];
  let r;
  try {
    // --hidden --no-ignore: the same files as the grep fallback; SKIP keeps the big folders out.
    r = await run('rg', ['-n', '-H', '--no-heading', '--color', 'never', '--hidden', '--no-ignore', '-F', ...ci, '--max-columns', '400', '--max-count', '50',
      ...SKIP.flatMap(s => ['-g', `!${s}`]), '--', text, '.'], dir);
  } catch {
    r = await run('grep', ['-rnHI', '-F', ...ci, '-m', '50', ...SKIP.map(s => `--exclude-dir=${s}`), '--', text, '.'], dir);
  }
  const hits = parseHits(r.out, dir);
  return { path: dir, q: text, case: !!caseSensitive, hits, more: r.cut || hits.length >= MAX_HITS };
}
