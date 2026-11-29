// Git work of the Changes screen: the status of a repo, the diff of one file, and stage, unstage and revert of a file or a hunk.
// server.js has the messages (docs/PROTOCOL.md, "Changes"). The parsers are pure; the git calls take the repo folder.
import { execFile } from 'node:child_process';
import { cpSync, existsSync, mkdirSync, renameSync, rmSync } from 'node:fs';
import { isAbsolute, join, relative, resolve, sep } from 'node:path';

/** The most diff text that one answer holds. A longer diff is cut at a line end and marked `truncated`. */
export const MAX_DIFF = 1024 * 1024;

/** Runs git in [cwd]. [input] goes to stdin. Rejects with the stderr of git. */
export function git(cwd, args, input) {
  return new Promise((ok, fail) => {
    const p = execFile('git', ['-C', cwd, '-c', 'core.quotepath=off', ...args], { maxBuffer: 64 * 1024 * 1024, timeout: 30000 }, (e, out, err) => {
      if (e) fail(new Error((err || e.message).trim().split('\n').slice(-3).join(' ')));
      else ok(out);
    });
    if (input !== undefined) p.stdin.end(input);
  });
}

/** The kind of a status entry from its two letters (git status --porcelain). */
export function kindOf(x, y) {
  if (x === '?' && y === '?') return 'untracked';
  if (x === 'U' || y === 'U' || (x === 'A' && y === 'A') || (x === 'D' && y === 'D')) return 'conflict';
  if (x === 'R' || y === 'R') return 'renamed';
  if (x === 'A') return 'added';
  if (x === 'D' || y === 'D') return 'deleted';
  return 'modified';
}

/**
 * Parses `git status --porcelain=v1 -z --branch`. Returns the branch line and one entry for each file.
 * A rename has two names: the new one first, then the old one.
 */
export function parseStatus(out) {
  const parts = out.split('\0');
  let branch = null, ahead = 0, behind = 0;
  const files = [];
  for (let i = 0; i < parts.length; i++) {
    const p = parts[i];
    if (!p) continue;
    if (p.startsWith('## ')) {
      const head = p.slice(3);
      const m = head.match(/^(?:No commits yet on |Initial commit on )?(.+?)(?:\.\.\.(\S+))?(?: \[(.*)\])?$/);
      branch = m ? m[1] : head;
      if (branch.startsWith('HEAD (no branch)')) branch = 'HEAD';
      const a = m?.[3]?.match(/ahead (\d+)/), b = m?.[3]?.match(/behind (\d+)/);
      ahead = a ? +a[1] : 0; behind = b ? +b[1] : 0;
      continue;
    }
    const x = p[0], y = p[1], path = p.slice(3);
    const e = { path, x, y, kind: kindOf(x, y), staged: x !== ' ' && x !== '?', unstaged: y !== ' ' };
    if (x === 'R' || x === 'C') e.old = parts[++i];
    files.push(e);
  }
  return { branch, ahead, behind, files };
}

const HUNK = /^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@(.*)$/;

/**
 * Parses the unified diff of one file. `head` keeps the header lines (diff --git, index, ---, +++) for a hunk patch.
 * Each line has k (' ', '+', '-'), t (the text), o and n (the old and new line numbers; 0 when the line has none).
 * "\ No newline at end of file" sets `noEol` on the line before it.
 */
export function parseDiff(text) {
  const lines = text.split('\n');
  if (lines.at(-1) === '') lines.pop();
  const head = [];
  const hunks = [];
  let h = null, o = 0, n = 0, binary = false, added = 0, removed = 0;
  for (const l of lines) {
    const m = l.match(HUNK);
    if (m) {
      h = { header: l, oldStart: +m[1], oldLines: m[2] === undefined ? 1 : +m[2], newStart: +m[3], newLines: m[4] === undefined ? 1 : +m[4], section: m[5].trim(), lines: [] };
      hunks.push(h);
      o = h.oldStart; n = h.newStart;
      continue;
    }
    if (!h) {
      if (l.startsWith('Binary files ') || l === 'GIT binary patch') binary = true;
      head.push(l);
      continue;
    }
    const k = l[0];
    if (k === '\\') { const last = h.lines.at(-1); if (last) last.noEol = true; continue; }
    if (k === '+') { h.lines.push({ k, t: l.slice(1), o: 0, n: n++ }); added++; }
    else if (k === '-') { h.lines.push({ k, t: l.slice(1), o: o++, n: 0 }); removed++; }
    else if (k === ' ' || l === '') { h.lines.push({ k: ' ', t: l.slice(1), o: o++, n: n++ }); }
  }
  return { head, hunks, binary, added, removed };
}

/** The patch text of hunk [index] alone, with the file header: input for `git apply`. */
export function hunkPatch(parsed, index) {
  const h = parsed.hunks[index];
  if (!h) throw new Error('This change is gone. Load the diff again.');
  const body = h.lines.flatMap(l => l.noEol ? [l.k + l.t, '\\ No newline at end of file'] : [l.k + l.t]);
  return [...parsed.head, h.header, ...body].join('\n') + '\n';
}

/** The top folder of the repo that holds [path], or null outside a repo. */
export async function repoRoot(path) {
  try { return (await git(path, ['rev-parse', '--show-toplevel'])).trim(); } catch { return null; }
}

/** A file name of the repo as git wants it. A name that leaves the repo is refused. */
export function inRepo(root, file) {
  const f = String(file || '');
  const rel = relative(root, resolve(root, f));
  if (!f || rel === '' || rel === '..' || rel.startsWith(`..${sep}`) || isAbsolute(rel)) throw new Error(`${f} is not in the repo`);
  return rel;
}

/** The status of the repo that holds [path]. Outside a repo: `{ repo: false }`. */
export async function status(path) {
  const root = await repoRoot(path);
  if (!root) return { path, repo: false };
  // --no-optional-locks: a status that mttyd runs on its own never takes .git/index.lock, so a git commit of the user does not fail on it.
  const out = await git(root, ['--no-optional-locks', 'status', '--porcelain=v1', '-z', '--branch', '--untracked-files=all']);
  return { path, root, repo: true, ...parseStatus(out) };
}

/** Cuts [text] at the last line end before [max] bytes. */
function capped(text, max) {
  if (text.length <= max) return { text, truncated: false };
  const end = text.lastIndexOf('\n', max);
  return { text: text.slice(0, end > 0 ? end + 1 : max), truncated: true };
}

async function untracked(root, file) {
  const rel = inRepo(root, file);
  if (!existsSync(join(root, rel))) return false;
  try { await git(root, ['ls-files', '--error-unmatch', '--', rel]); return false; } catch { return true; }
}

/** Like git(), but exit code 1 is a normal answer (git diff --no-index exits 1 when the files differ). */
function gitDiffer(cwd, args) {
  return new Promise((ok, fail) => execFile('git', ['-C', cwd, '-c', 'core.quotepath=off', ...args], { maxBuffer: 64 * 1024 * 1024, timeout: 30000 }, (e, out, err) => {
    if (e && e.code !== 1) fail(new Error((err || e.message).trim()));
    else ok(out);
  }));
}

/** The raw diff text of one file: the staged part (index against HEAD) or the unstaged part (work tree against the index). */
async function diffText(root, rel, staged, context) {
  const u = `-U${context}`;
  // A new file has no index entry: diff it against nothing.
  if (!staged && await untracked(root, rel)) return gitDiffer(root, ['diff', '--no-index', '--no-color', u, '--', '/dev/null', rel]);
  return git(root, ['diff', '--no-color', '--no-ext-diff', u, ...(staged ? ['--cached'] : []), '--', rel]);
}

/**
 * The diff of one file. [full] shows the whole file as context (the whole-file view).
 * Returns the parsed hunks, cut at MAX_DIFF bytes of diff text.
 */
export async function diff(path, file, { staged = false, full = false } = {}) {
  const root = await repoRoot(path);
  if (!root) throw new Error(`${path} is not in a git repo`);
  const rel = inRepo(root, file);
  const raw = await diffText(root, rel, staged, full ? 100000 : 3);
  const { text, truncated } = capped(raw, MAX_DIFF);
  return { root, file: rel, staged, full, truncated, ...parseDiff(text) };
}

/**
 * Stage, unstage or revert one file, or one hunk of it ([hunk] is its index, [header] its @@ line as the app saw it).
 * Revert of a new file moves it to [trash]. A hunk that changed since the app loaded it is refused.
 */
export async function apply(path, file, action, { hunk = null, header = null, trash = null } = {}) {
  const root = await repoRoot(path);
  if (!root) throw new Error(`${path} is not in a git repo`);
  const rel = inRepo(root, file);
  if (hunk === null || hunk === undefined) {
    if (action === 'stage') await git(root, ['add', '-A', '--', rel]);
    else if (action === 'unstage') {
      const head = await git(root, ['rev-parse', '--verify', '-q', 'HEAD']).then(() => true, () => false);
      await git(root, head ? ['reset', '-q', 'HEAD', '--', rel] : ['rm', '--cached', '-q', '-r', '--', rel]);
    } else if (action === 'revert') {
      if (await untracked(root, rel)) {
        if (!trash) throw new Error('No trash folder');
        mkdirSync(trash, { recursive: true });
        const dest = join(trash, `${Date.now()}-${rel.replaceAll('/', '_')}`);
        // Another file system (a repo in the phone storage): copy, then remove.
        try { renameSync(join(root, rel), dest); } catch (e) {
          if (e.code !== 'EXDEV') throw e;
          cpSync(join(root, rel), dest, { recursive: true });
          rmSync(join(root, rel), { recursive: true, force: true });
        }
        return { root, file: rel, action, trashed: dest };
      }
      // The work tree goes back to the index: staged changes stay.
      await git(root, ['checkout', '--', rel]);
    } else throw new Error(`unknown action: ${action}`);
    return { root, file: rel, action };
  }
  // One hunk: stage and revert take it from the unstaged diff, unstage from the staged diff. A new file: whole file only.
  if (await untracked(root, rel)) throw new Error('A new file has no hunks to pick: stage or revert the whole file.');
  const fromStaged = action === 'unstage';
  const parsed = parseDiff(await diffText(root, rel, fromStaged, 3));
  const h = parsed.hunks[hunk];
  if (!h || (header && h.header !== header)) throw new Error('This change is gone or changed. Load the diff again.');
  const patch = hunkPatch(parsed, hunk);
  const args = action === 'stage' ? ['apply', '--cached'] : action === 'unstage' ? ['apply', '--cached', '-R'] : action === 'revert' ? ['apply', '-R'] : null;
  if (!args) throw new Error(`unknown action: ${action}`);
  await git(root, [...args, '-'], patch);
  return { root, file: rel, action, hunk };
}
