// Workspaces: folders that hold a git repo, saved in a list. A chat starts in one.
// This file has the list and the branch work. server.js has the messages.
import { execFile } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, statSync } from 'node:fs';
import { basename, dirname, join, resolve } from 'node:path';
import { promisify } from 'node:util';
import { writeAtomic } from './atomic.js';

const exec = promisify(execFile);
const git = async (cwd, ...args) => (await exec('git', ['-C', cwd, ...args], { timeout: 30000 })).stdout.trim();

/** The saved folders that still exist. A bad file gives an empty list. */
export function loadWorkspaces(file) {
  try {
    const list = JSON.parse(readFileSync(file, 'utf8'));
    return Array.isArray(list) ? list.filter(p => typeof p === 'string' && isDir(p)) : [];
  } catch { return []; }
}

export function saveWorkspaces(file, list) {
  mkdirSync(dirname(file), { recursive: true });
  writeAtomic(file, JSON.stringify([...new Set(list)], null, 1));
}

const isDir = p => { try { return statSync(p).isDirectory(); } catch { return false; } };

/** Adds [path] to the saved list. The path must be a folder. Returns the new list. */
export function addWorkspace(file, path) {
  const full = resolve(path);
  if (!isDir(full)) throw new Error(`${path} is not a folder`);
  const list = loadWorkspaces(file);
  if (!list.includes(full)) list.push(full);
  saveWorkspaces(file, list);
  return list;
}

export function removeWorkspace(file, path) {
  const list = loadWorkspaces(file).filter(p => p !== resolve(path));
  saveWorkspaces(file, list);
  return list;
}

/** The repos below [home], three levels deep, that the list and [skip] do not hold yet. */
export async function findRepos(home, known, skip = []) {
  const out = await exec('find', [home, '-maxdepth', '4', '-name', '.git', '-type', 'd',
    '-not', '-path', '*/node_modules/*', '-not', '-path', '*/.cache/*', '-not', '-path', '*/.local/*', '-not', '-path', '*/.npm/*'],
  { timeout: 60000, maxBuffer: 1 << 24 }).then(r => r.stdout, e => e.stdout || '');
  return out.split('\n').filter(Boolean).map(dirname)
    .filter(p => !known.includes(p) && !skip.some(s => dirname(p) === s)).sort();
}

/** The local branches of the repo at [path], the one that is checked out, and whether it has changes. */
export async function branchInfo(path) {
  // symbolic-ref also works in a repo with no commit yet (rev-parse HEAD fails there).
  const current = await git(path, 'symbolic-ref', '--short', 'HEAD').catch(() => git(path, 'rev-parse', '--abbrev-ref', 'HEAD'));
  const list = (await git(path, 'for-each-ref', '--format=%(refname:short)', '--sort=-committerdate', 'refs/heads')).split('\n').filter(Boolean);
  const dirty = (await git(path, '--no-optional-locks', 'status', '--porcelain')) !== ''; // no .git/index.lock while the user commits
  return { current, list, dirty };
}

const slug = s => s.replace(/[^\w.-]+/g, '-');

/**
 * Makes [branch] ready for a chat. mode "checkout" switches the folder (changes that do not conflict stay).
 * mode "worktree" makes a worktree under [wtRoot] on a new branch that starts at [branch]: git does not
 * allow one branch in two folders. Returns the folder the chat uses.
 */
export async function useBranch(path, branch, mode, wtRoot) {
  if (!(await branchInfo(path)).list.includes(branch)) throw new Error(`no branch ${branch}`);
  if (mode === 'checkout') {
    await git(path, 'checkout', branch);
    return path;
  }
  if (mode !== 'worktree') throw new Error('mode is checkout or worktree');
  mkdirSync(wtRoot, { recursive: true });
  const base = `${basename(path)}-${slug(branch)}`;
  for (let n = 1; n < 100; n++) {
    const dir = join(wtRoot, n === 1 ? base : `${base}-${n}`);
    if (existsSync(dir)) continue;
    const name = n === 1 ? `${slug(branch)}-wt` : `${slug(branch)}-wt${n}`;
    // A branch of an earlier worktree can outlive its folder: take the next number.
    if (await git(path, 'rev-parse', '--verify', '--quiet', `refs/heads/${name}`).then(() => true, () => false)) continue;
    await git(path, 'worktree', 'add', '-b', name, dir, branch);
    return dir;
  }
  throw new Error('too many worktrees');
}
