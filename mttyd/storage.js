// Storage: the size of folders, the build caches and deletes. Used by the storage page of the app.
import { execFile } from 'node:child_process';
import { existsSync, lstatSync, mkdirSync, readFileSync, readdirSync, realpathSync, rmSync, rmdirSync, statSync } from 'node:fs';
import { basename, dirname, join, relative, resolve } from 'node:path';
import { writeAtomic } from './atomic.js';
import { DAY_MS, gitSummary, isDaemonLog, oldPaths } from './storageinfo.js';

/** [home] and [conf] are folders. [fast] and [run] come from mttyd: the single-core wrapper and the command runner. */
export function createStorage({ home: HOME, conf: CONF, fast, run, tmp: TMP = '/tmp' }) {
  // Storage: the size of folders, the build caches, and deletes. du is slow on a big home folder,
  // so a scan sends each folder as soon as it has its size. The sizes stay in a file until a scan asks for fresh ones
  // ("Scan again"): the page opens on the last scan at once.
  const DU_FILE = join(HOME, '.cache', 'mtty', 'du.json');
  const duCache = new Map((() => { try { return Object.entries(JSON.parse(readFileSync(DU_FILE, 'utf8'))); } catch { return []; } })()); // path -> { at, bytes }
  let duSave = null;
  function saveDu() {
    clearTimeout(duSave);
    duSave = setTimeout(() => {
      try { mkdirSync(dirname(DU_FILE), { recursive: true }); writeAtomic(DU_FILE, JSON.stringify(Object.fromEntries(duCache))); } catch {}
    }, 2000);
  }
  function duBytes(p, fresh) {
    const hit = duCache.get(p);
    if (hit && !fresh) return Promise.resolve(hit.bytes);
    return new Promise(res => execFile(...fast('du', ['-x', '-s', '-k', p]), { maxBuffer: 1024 * 1024, timeout: 900000 }, (err, out) => {
      // du exits with 1 when it cannot read a folder, but its total is still right for the rest.
      const first = String(out || '').split('\t')[0];
      // No size (killed, timeout, no du): do not cache a false 0.
      if (!first.trim() || !Number.isFinite(Number(first))) { res(hit?.bytes ?? 0); return; }
      const bytes = Number(first) * 1024;
      duCache.set(p, { at: Date.now(), bytes });
      saveDu();
      res(bytes);
    }));
  }
  // The time of the oldest size in a list: the page says how old the scan is.
  const oldestAt = paths => paths.reduce((m, p) => Math.min(m, duCache.get(p)?.at || Date.now()), Date.now());
  async function diskFree() {
    try {
      const line = (await run('df', ['-k', '-P', HOME])).trim().split('\n').pop().split(/\s+/);
      return { total: Number(line[1]) * 1024, free: Number(line[3]) * 1024 };
    } catch { return { total: 0, free: 0 }; }
  }
  // The children of one folder with their sizes. [send] gets the growing list; [live] says if the app still wants it.
  async function storageScan(path, send, live, fresh) {
    const dir = resolve(path || HOME);
    let list = [];
    try { list = readdirSync(dir, { withFileTypes: true }); } catch (e) { send({ path: dir, entries: [], done: true, error: e.message }); return; }
    const entries = [];
    const parent = dir === '/' ? null : dirname(dir);
    const disk = await diskFree();
    const push = done => send({ path: dir, parent, entries: [...entries].sort((a, b) => b.bytes - a.bytes), done, ...disk, at: oldestAt(entries.filter(e => e.dir).map(e => e.path)) });
    for (const e of list) {
      const p = join(dir, e.name);
      if (!e.isDirectory()) { try { entries.push({ name: e.name, path: p, bytes: lstatSync(p).size, dir: false }); } catch {} }
    }
    push(false);
    const dirs = list.filter(e => e.isDirectory() && !(dir === '/' && ['proc', 'sys', 'dev'].includes(e.name)));
    // Two at a time: more does not go faster on the phone.
    let i = 0;
    const worker = async () => {
      while (i < dirs.length && live()) {
        const e = dirs[i++];
        const p = join(dir, e.name);
        const bytes = await duBytes(p, fresh);
        // The app left this folder while du ran: its result must not replace the folder that shows now.
        if (!live()) return;
        entries.push({ name: e.name, path: p, bytes, dir: true });
        push(false);
      }
    };
    await Promise.all([worker(), worker()]);
    if (live()) push(true);
  }
  // Build caches: global ones at known places, and the build folders of the projects. Each can go: a build makes it again.
  const GLOBAL_CACHES = [
    ['.gradle/caches', 'Gradle cache'], ['.gradle/wrapper/dists', 'Gradle versions'], ['.m2/repository', 'Maven repository'],
    ['.cache/yarn', 'Yarn cache'], ['.bun/install/cache', 'Bun cache'], ['.local/share/pnpm/store', 'pnpm store'],
    ['.cache/pip', 'pip cache'], ['.cache/uv', 'uv cache'], ['.cache/go-build', 'Go build cache'], ['go/pkg/mod', 'Go modules'],
    ['.cargo/registry', 'Cargo registry'], ['.cargo/git', 'Cargo git sources'], ['.ccache', 'ccache'], ['.cache/ccache', 'ccache'],
    ['.android/cache', 'Android cache'], ['.konan', 'Kotlin/Native'], ['.cache/node-gyp', 'node-gyp headers'], ['.cache/ms-playwright', 'Playwright browsers'],
  ];
  const PROJECT_CACHE = {
    node_modules: () => 'node_modules',
    target: d => existsSync(join(d, 'Cargo.toml')) ? 'Rust build (target)' : existsSync(join(d, 'pom.xml')) ? 'Maven build (target)' : null,
    build: d => ['build.gradle', 'build.gradle.kts', 'CMakeLists.txt', 'settings.gradle', 'settings.gradle.kts'].some(f => existsSync(join(d, f))) ? 'Build output' : null,
    '.gradle': () => 'Gradle project cache',
    '.kotlin': () => 'Kotlin compiler cache',
    __pycache__: () => 'Python bytecode',
    '.next': () => 'Next.js build',
    '.dart_tool': () => 'Dart tool cache',
    '.cxx': () => 'Android NDK build',
  };
  async function storageCaches(send, live, fresh) {
    const items = [];
    const push = done => send({ items: [...items].sort((a, b) => b.bytes - a.bytes), done, at: oldestAt(items.map(f => f.path)) });
    const found = [];
    for (const [rel, label] of GLOBAL_CACHES) { const p = join(HOME, rel); if (existsSync(p)) found.push({ path: p, label }); }
    if (existsSync('/var/cache/apt/archives')) found.push({ path: '/var/cache/apt/archives', label: 'apt downloads' });
    // The project folders, five levels down. A cache folder is not searched inside.
    const names = Object.keys(PROJECT_CACHE);
    try {
      const expr = names.flatMap((n, i) => (i ? ['-o'] : []).concat(['-name', n]));
      const out = await run('find', [join(HOME, 'projects'), '-maxdepth', '6', '-type', 'd', '(', ...expr, ')', '-prune', '-print'], { timeout: 120000 }).catch(e => '');
      for (const p of out.split('\n').filter(Boolean)) {
        const label = PROJECT_CACHE[basename(p)]?.(dirname(p));
        if (label) found.push({ path: p, label, project: relative(join(HOME, 'projects'), dirname(p)) });
      }
    } catch {}
    push(false);
    let i = 0;
    const worker = async () => {
      while (i < found.length && live()) {
        const f = found[i++];
        const bytes = await duBytes(f.path, fresh);
        if (!live()) return;
        if (bytes > 0) items.push({ ...f, bytes });
        push(false);
      }
    };
    await Promise.all([worker(), worker()]);
    if (live()) push(true);
  }
  // Deletes a file or folder. A few folders must never go, whatever the app asks.
  const KEEP = () => [HOME, join(HOME, 'projects'), join(HOME, '.config'), join(HOME, '.local'), join(HOME, '.local', 'share'), join(HOME, '.cache'), CONF, '/'];
  function storageDelete(path) {
    const p = resolve(String(path || ''));
    const allowed = p.startsWith(HOME + '/') || p.startsWith('/var/cache/apt/') || p === '/var/cache/apt/archives' || p.startsWith('/tmp/');
    if (!allowed || KEEP().includes(p)) throw new Error(`mtty does not delete ${p}.`);
    const bytes = duCache.get(p)?.bytes || 0;
    if (p === '/var/cache/apt/archives') {
      for (const f of readdirSync(p)) if (f.endsWith('.deb')) rmSync(join(p, f), { force: true });
    } else rmSync(p, { recursive: true, force: true });
    // Every cached size above this path is wrong now.
    for (const k of [...duCache.keys()]) if (p === k || p.startsWith(k + '/') || k.startsWith(p + '/')) duCache.delete(k);
    saveDu();
    return bytes;
  }
  // The projects of ~/projects with size, branch, changed files and last activity. The list comes at once (names and folder times);
  // each project fills in when its git and du answer. A folder with no repo of its own (a group of repos) sums its repos one level down.
  async function repoSummary(dir) {
    try {
      const [st, log] = await Promise.all([run('git', ['-C', dir, '--no-optional-locks', 'status', '--porcelain', '-b']), run('git', ['-C', dir, 'log', '-1', '--format=%ct']).catch(() => '')]);
      const s = gitSummary(st, log);
      let touched = 0;
      try { touched = statSync(join(dir, '.git', 'index')).mtimeMs; } catch {}
      return { branch: s.head, changed: s.changed, last: Math.max(s.last, touched) };
    } catch { return null; }
  }
  async function projectSummary(dir) {
    const own = existsSync(join(dir, '.git')) ? await repoSummary(dir) : null;
    if (own) return { ...own, repos: 0 };
    let kids = [];
    try { kids = readdirSync(dir, { withFileTypes: true }).filter(e => e.isDirectory() && existsSync(join(dir, e.name, '.git'))); } catch {}
    const subs = (await Promise.all(kids.map(e => repoSummary(join(dir, e.name))))).filter(Boolean);
    if (!subs.length) return { branch: null, changed: null, last: 0, repos: 0 };
    return { branch: null, changed: subs.reduce((n, s) => n + s.changed, 0), last: Math.max(...subs.map(s => s.last)), repos: subs.length };
  }
  async function storageProjects(send, live, fresh) {
    const root = join(HOME, 'projects');
    let dirs = [];
    try { dirs = readdirSync(root, { withFileTypes: true }).filter(e => e.isDirectory() && !e.name.startsWith('.')); } catch {}
    const items = dirs.map(e => {
      const path = join(root, e.name);
      let last = 0;
      try { last = statSync(path).mtimeMs; } catch {}
      return { name: e.name, path, bytes: 0, branch: null, changed: null, repos: 0, last, loading: true };
    });
    const push = done => send({ items: items.map(i => ({ ...i })).sort((a, b) => b.last - a.last), done });
    push(false);
    let i = 0;
    const worker = async () => {
      while (i < items.length && live()) {
        const it = items[i++];
        const [info, bytes] = await Promise.all([projectSummary(it.path), duBytes(it.path, fresh)]);
        if (!live()) return;
        Object.assign(it, { ...info, last: Math.max(it.last, info.last), bytes, loading: false });
        push(false);
      }
    };
    await Promise.all([worker(), worker()]);
    if (live()) push(true);
  }

  // The safe cleans of the Space page. Each one names what it removes; mttyd finds the paths itself at each call, so the app
  // never sends a path to delete here.
  const SAFE = [
    { id: 'pip', label: 'pip cache', detail: 'Downloaded Python packages. pip downloads them again when needed.' },
    { id: 'gradle-logs', label: 'Gradle daemon logs', detail: 'Logs of Gradle daemons, older than 1 day.' },
    { id: 'claude-versions', label: 'Old Claude Code versions', detail: 'Installed versions of Claude Code, except the one the claude command runs.' },
    { id: 'claude-cli-cache', label: 'Claude Code cache', detail: 'The cache of the Claude Code CLI (~/.cache/claude-cli-nodejs). It fills again.' },
    { id: 'npm', label: 'npm cache', detail: 'Downloaded npm packages and logs (~/.npm). npm downloads them again when needed.' },
    { id: 'gradle-caches', label: 'Gradle caches', detail: 'Downloaded dependencies of Gradle (~/.gradle/caches). The next build downloads them again.' },
    { id: 'status-streams', label: 'Old session streams', detail: 'Chat stream files in ~/.cache/mtty/status that no file touched for 1 day.' },
    { id: 'claude-tmp', label: 'Old Claude Code temp folders', detail: 'Session folders in /tmp/claude-0 that no file touched for 1 day.' },
  ];
  const newestIn = async path => {
    // The newest file time in a folder: find prints one file that is newer than a day, else nothing.
    try {
      const out = await run('find', [path, '-mtime', '-1', '-print', '-quit'], { timeout: 60000 });
      if (out.trim()) return Date.now();
      return statSync(path).mtimeMs;
    } catch { return Date.now(); }
  };
  async function safePaths(id) {
    const now = Date.now();
    if (id === 'pip') { const p = join(HOME, '.cache', 'pip'); return existsSync(p) ? [p] : []; }
    if (id === 'claude-cli-cache') { const p = join(HOME, '.cache', 'claude-cli-nodejs'); return existsSync(p) ? [p] : []; }
    if (id === 'npm') { const p = join(HOME, '.npm'); return existsSync(p) ? [p] : []; }
    if (id === 'gradle-caches') { const p = join(HOME, '.gradle', 'caches'); return existsSync(p) ? [p] : []; }
    if (id === 'claude-versions') {
      const base = join(HOME, '.local', 'share', 'claude', 'versions');
      let current;
      try { current = realpathSync(join(HOME, '.local', 'bin', 'claude')); } catch { return []; }
      // The claude command must point into the versions folder, else nothing is known to be in use.
      if (!current.startsWith(base + '/')) return [];
      const keep = current.slice(base.length + 1).split('/')[0];
      try { return readdirSync(base).filter(n => n !== keep).map(n => join(base, n)); } catch { return []; }
    }
    if (id === 'status-streams') {
      const base = join(HOME, '.cache', 'mtty', 'status');
      const list = [];
      try { for (const f of readdirSync(base)) if (f.endsWith('.stream')) { try { list.push({ path: join(base, f), newest: statSync(join(base, f)).mtimeMs }); } catch {} } } catch {}
      return oldPaths(list, now, DAY_MS);
    }
    if (id === 'gradle-logs') {
      const base = join(HOME, '.gradle', 'daemon');
      const out = [];
      try {
        for (const v of readdirSync(base, { withFileTypes: true })) {
          if (!v.isDirectory()) continue;
          for (const f of readdirSync(join(base, v.name))) {
            if (!isDaemonLog(f)) continue;
            try { const p = join(base, v.name, f); out.push({ path: p, newest: statSync(p).mtimeMs }); } catch {}
          }
        }
      } catch {}
      return oldPaths(out, now, DAY_MS);
    }
    if (id === 'claude-tmp') {
      const base = join(TMP, 'claude-0');
      const list = [];
      try {
        for (const proj of readdirSync(base, { withFileTypes: true })) {
          if (!proj.isDirectory()) continue;
          for (const s of readdirSync(join(base, proj.name), { withFileTypes: true })) {
            if (s.isDirectory()) { const p = join(base, proj.name, s.name); list.push({ path: p, newest: await newestIn(p) }); }
          }
        }
      } catch {}
      return oldPaths(list, now, DAY_MS);
    }
    return [];
  }
  async function pathsBytes(paths) {
    let n = 0;
    for (const p of paths) {
      try { n += lstatSync(p).isDirectory() ? await duBytes(p, true) : lstatSync(p).size; } catch {}
    }
    return n;
  }
  // Sends one `storage-safe` message with every item that has something to remove, then ends with done.
  async function storageSafe(send, live) {
    const items = [];
    for (const meta of SAFE) {
      const paths = await safePaths(meta.id);
      if (!live()) return;
      if (paths.length) items.push({ ...meta, count: paths.length, bytes: await pathsBytes(paths) });
      send({ items: [...items], done: false });
    }
    if (live()) send({ items, done: true });
  }
  // Removes what a safe clean names now. Returns the bytes freed.
  async function storageClean(id) {
    if (!SAFE.some(s => s.id === id)) throw new Error(`No such clean: ${id}`);
    const paths = await safePaths(id);
    const freed = await pathsBytes(paths);
    for (const p of paths) {
      const ok = p.startsWith(HOME + '/') || p.startsWith(TMP + '/claude-0/');
      if (ok) rmSync(p, { recursive: true, force: true });
    }
    if (id === 'claude-tmp') {
      // A project folder that has no session left goes too.
      try { for (const e of readdirSync(join(TMP, 'claude-0'))) { try { rmdirSync(join(TMP, 'claude-0', e)); } catch {} } } catch {}
    }
    for (const k of [...duCache.keys()]) if (paths.some(p => k === p || p.startsWith(k + '/') || k.startsWith(p + '/'))) duCache.delete(k);
    saveDu();
    return freed;
  }
  return { storageScan, storageCaches, storageDelete, storageProjects, storageSafe, storageClean, pathBytes: duBytes };
}
