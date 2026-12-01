// A faster node for the Linux system. Ubuntu and Debian build node with no startup snapshot and no code cache, so each start
// compiles the whole bootstrap: `node -e 0` takes 500-600 ms under fastroot, the official build 120-180 ms. Every hook call,
// mtty-* command and agent bridge starts node. mttyd puts the official build of the same major version (same module ABI,
// so native addons keep working) in /usr/local/lib/mtty-node, with links in /usr/local/bin, which comes first in PATH.
// The distribution's node stays installed: its packages (npm) need it, and removing the links undoes the change.
import { spawn } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, renameSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

export const DIR = '/usr/local/lib/mtty-node';
export const BIN = '/usr/local/bin';

/** True when this node compiles its bootstrap at each start (no startup snapshot) and runs on a CPU that nodejs.org builds for. */
export function needsFastNode(config = process.config.variables, arch = process.arch) {
  return config.node_use_node_snapshot === false && (arch === 'arm64' || arch === 'x64');
}

/** The newest release of [major] in the nodejs.org index (an array of { version }), or null. */
export function newestOf(index, major) {
  return index.map(r => r.version).find(v => v.startsWith(`v${major}.`)) || null;
}

/** The SHA-256 of [file] in a SHASUMS256.txt text, or null. */
export function shaOf(sums, file) {
  const line = sums.split('\n').find(l => l.trim().endsWith(`  ${file}`));
  return line ? line.split(/\s+/)[0] : null;
}

const run = (cmd, args, opts = {}) => new Promise((resolve, reject) => {
  const p = spawn(cmd, args, { stdio: ['ignore', 'pipe', 'pipe'], ...opts });
  let out = '', err = '';
  p.stdout.on('data', d => { out += d; });
  p.stderr.on('data', d => { err = (err + d).slice(-2000); });
  p.on('error', reject);
  p.on('close', code => (code === 0 ? resolve(out) : reject(new Error(err.trim().split('\n').pop() || `${cmd} failed (${code})`))));
});

/**
 * Installs the official node once ([mark] holds the version that is in place). Runs in the background: a failure is only
 * logged, and the next mttyd start tries again. Returns the installed version, or null when nothing was done.
 */
export async function ensureFastNode({ mark, log = () => {}, tmp = '/tmp' } = {}) {
  if (!needsFastNode()) return null;
  const major = process.versions.node.split('.')[0];
  if (mark && existsSync(mark) && existsSync(join(DIR, 'bin', 'node'))) return null;
  const index = JSON.parse(await run('curl', ['-fsSL', 'https://nodejs.org/dist/index.json']));
  const version = newestOf(index, major);
  if (!version) throw new Error(`no node ${major} release on nodejs.org`);
  const arch = process.arch === 'x64' ? 'x64' : 'arm64';
  const file = `node-${version}-linux-${arch}.tar.xz`;
  const base = `https://nodejs.org/dist/${version}`;
  const sum = shaOf(await run('curl', ['-fsSL', `${base}/SHASUMS256.txt`]), file);
  if (!sum) throw new Error(`no checksum for ${file}`);
  const work = join(tmp, `mtty-node-${process.pid}`);
  rmSync(work, { recursive: true, force: true });
  mkdirSync(work, { recursive: true });
  try {
    const tar = join(work, file);
    log(`fastnode: download ${file}`);
    await run('curl', ['-fsSL', '-o', tar, `${base}/${file}`]);
    const got = (await run('sha256sum', [tar])).split(/\s+/)[0];
    if (got !== sum) throw new Error(`checksum of ${file} does not match`);
    // Only the program, its headers (node-gyp builds addons against them) and npm's own copy stay out: npm comes from the system.
    await run('tar', ['-xJf', tar, '-C', work, '--strip-components=1', `node-${version}-linux-${arch}/bin/node`, `node-${version}-linux-${arch}/include`]);
    const next = `${DIR}.new`;
    rmSync(next, { recursive: true, force: true });
    mkdirSync(next, { recursive: true });
    renameSync(join(work, 'bin'), join(next, 'bin'));
    renameSync(join(work, 'include'), join(next, 'include'));
    await run(join(next, 'bin', 'node'), ['-e', '0']); // it runs here, else the links do not change
    rmSync(DIR, { recursive: true, force: true });
    renameSync(next, DIR);
    mkdirSync(BIN, { recursive: true });
    const link = join(BIN, 'node');
    rmSync(link, { force: true });
    symlinkSync(join(DIR, 'bin', 'node'), link);
    if (mark) writeFileSync(mark, version);
    log(`fastnode: ${version} in ${DIR}`);
    return version;
  } finally {
    rmSync(work, { recursive: true, force: true });
  }
}

/** The version that [mark] names, or null. */
export const fastNodeVersion = mark => { try { return readFileSync(mark, 'utf8').trim() || null; } catch { return null; } };
