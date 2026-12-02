// Pure parts of the Storage page and the Tools page. No I/O here: storage.js and server.js do the reading.

export const DAY_MS = 86_400_000;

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
