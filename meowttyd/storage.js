// Storage: the size of folders, the build caches and deletes. Used by the storage page of the app.
import { execFile } from 'node:child_process';
import { existsSync, lstatSync, mkdirSync, readFileSync, readdirSync, rmSync, writeFileSync } from 'node:fs';
import { basename, dirname, join, relative, resolve } from 'node:path';

/** [home] and [conf] are folders. [fast] and [run] come from meowttyd: the single-core wrapper and the command runner. */
export function createStorage({ home: HOME, conf: CONF, fast, run }) {
  // Storage: the size of folders, the build caches, and deletes. du is slow under proot (90 s for the home folder),
  // so a scan sends each folder as soon as it has its size. The sizes stay in a file until a scan asks for fresh ones
  // ("Scan again"): the page opens on the last scan at once.
  const DU_FILE = join(HOME, '.cache', 'meowtty', 'du.json');
  const duCache = new Map((() => { try { return Object.entries(JSON.parse(readFileSync(DU_FILE, 'utf8'))); } catch { return []; } })()); // path -> { at, bytes }
  let duSave = null;
  function saveDu() {
    clearTimeout(duSave);
    duSave = setTimeout(() => {
      try { mkdirSync(dirname(DU_FILE), { recursive: true }); writeFileSync(DU_FILE, JSON.stringify(Object.fromEntries(duCache))); } catch {}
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
    ['.npm/_cacache', 'npm cache'], ['.cache/yarn', 'Yarn cache'], ['.bun/install/cache', 'Bun cache'], ['.local/share/pnpm/store', 'pnpm store'],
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
    if (!allowed || KEEP().includes(p)) throw new Error(`MeowTTY does not delete ${p}.`);
    const bytes = duCache.get(p)?.bytes || 0;
    if (p === '/var/cache/apt/archives') {
      for (const f of readdirSync(p)) if (f.endsWith('.deb')) rmSync(join(p, f), { force: true });
    } else rmSync(p, { recursive: true, force: true });
    // Every cached size above this path is wrong now.
    for (const k of [...duCache.keys()]) if (p === k || p.startsWith(k + '/') || k.startsWith(p + '/')) duCache.delete(k);
    saveDu();
    return bytes;
  }
  return { storageScan, storageCaches, storageDelete };
}
