// Pure parts of the Storage page and the Tools page. No I/O here: storage.js and server.js do the reading.

export const DAY_MS = 86_400_000;

/** The name after "## " in the first line of `git status --porcelain -b`. Null: no name (a detached HEAD). */
export function headName(line) {
  const text = String(line || '').replace(/^## /, '');
  if (text.startsWith('HEAD (no branch)')) return null;
  const fresh = text.match(/^No commits yet on (\S+)/);
  if (fresh) return fresh[1];
  return text.split(/\.\.\.| /)[0] || null;
}

/**
 * The summary of one repo from `git status --porcelain -b` and `git log -1 --format=%ct`:
 * the name of the head, the number of changed files and the time of the last commit (ms, 0: none).
 */
export function gitSummary(statusOut, logOut) {
  const lines = String(statusOut || '').split('\n').filter(Boolean);
  const head = lines.find(l => l.startsWith('## '));
  const sec = Number(String(logOut || '').trim());
  return {
    head: head ? headName(head) : null,
    changed: lines.filter(l => !l.startsWith('## ')).length,
    last: Number.isFinite(sec) && sec > 0 ? sec * 1000 : 0,
  };
}

/** The entries of [list] (`{ path, newest }`, newest = ms of the newest file in it) that no file touched for [maxAge] ms. */
export function oldPaths(list, now, maxAge = DAY_MS) {
  return list.filter(e => Number.isFinite(e.newest) && now - e.newest >= maxAge).map(e => e.path);
}

/** True for the log file of a Gradle daemon. */
export const isDaemonLog = name => /^daemon-.*\.out\.log$/.test(name);

/** The first version number in the output of `<tool> --version`. Null: none. */
export function firstVersion(text) {
  const m = String(text || '').match(/\d+\.\d+(?:\.\d+)?(?:-[0-9A-Za-z.]+)?/);
  return m ? m[0] : null;
}

/** True when version [latest] is higher than [current]. A pre-release tag after "-" ranks below the same plain version. */
export function isNewer(latest, current) {
  if (!latest || !current) return false;
  const parts = v => String(v).split('-')[0].split('.').map(n => Number(n) || 0);
  const a = parts(latest), b = parts(current);
  for (let i = 0; i < Math.max(a.length, b.length); i++) {
    const d = (a[i] || 0) - (b[i] || 0);
    if (d) return d > 0;
  }
  return String(current).includes('-') && !String(latest).includes('-');
}
