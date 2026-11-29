import test from 'node:test';
import assert from 'node:assert/strict';
import { closeSync, openSync, mkdirSync, mkdtempSync, rmSync, utimesSync, writeFileSync, existsSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { cleanSpot, cleanTmp, tmpVictims } from './tmpclean.js';

const H = 3600 * 1000;

test('tmpVictims: old entries go; new, held, kept names, sockets and unknown ages stay', () => {
  const now = 100 * H;
  const e = (name, kind, age) => ({ path: `/tmp/${name}`, name, kind, newest: age == null ? null : now - age, bytes: 1 });
  const list = [e('old', 'dir', 10 * H), e('new', 'dir', H), e('tmux-0', 'dir', 50 * H), e('s.sock', 'file', 50 * H),
    e('sock', 'socket', 50 * H), e('held', 'dir', 50 * H), e('huge', 'dir', null), e('x.lock', 'file', 50 * H), e('mtty-attach', 'dir', 50 * H), e('sess-1', 'dir', 50 * H)];
  const out = tmpVictims(list, new Set(['/tmp/held/out.txt']), now, 6 * H, new Set(['sess-1'])).map(v => v.name);
  assert.deepEqual(out, ['old']);
});

test('cleanTmp: removes an old folder, keeps a new one, and cleans claude-0 one session at a time', () => {
  const root = mkdtempSync(join(tmpdir(), 'tmpclean-'));
  try {
    const old = (Date.now() - 10 * H) / 1000;
    const mk = (p, t) => { mkdirSync(join(root, p), { recursive: true }); writeFileSync(join(root, p, 'f'), 'x'); if (t) { utimesSync(join(root, p, 'f'), t, t); utimesSync(join(root, p), t, t); } };
    mk('stale', old);
    mk('fresh');
    mk('claude-0/-root-x/old-session', old);
    mk('claude-0/-root-x/live-session');
    const r = cleanTmp(root, 6 * H);
    assert.equal(existsSync(join(root, 'stale')), false);
    assert.equal(existsSync(join(root, 'fresh')), true);
    assert.equal(existsSync(join(root, 'claude-0/-root-x/old-session')), false);
    assert.equal(existsSync(join(root, 'claude-0/-root-x/live-session')), true);
    assert.equal(r.count, 2);
  } finally { rmSync(root, { recursive: true, force: true }); }
});

test('cleanSpot: old names go; kept prefixes, other names, new entries and a busy spot stay', () => {
  const root = mkdtempSync(join(tmpdir(), 'cleanspot-'));
  try {
    const old = (Date.now() - 10 * H) / 1000;
    const mk = (n, t) => { writeFileSync(join(root, n), 'x'); if (t) utimesSync(join(root, n), t, t); };
    mk('a.deb', old); mk('b.deb'); mk('lock', old); mk('open.claude.json.stream', old); mk('gone.claude.json.stream', old);
    assert.equal(cleanSpot({ dir: root, maxAge: 6 * H, only: '\\.deb$' }).count, 1);
    assert.equal(existsSync(join(root, 'a.deb')), false);
    assert.equal(existsSync(join(root, 'b.deb')), true);
    assert.equal(existsSync(join(root, 'lock')), true);
    cleanSpot({ dir: root, maxAge: 6 * H, keep: ['open.'] });
    assert.equal(existsSync(join(root, 'open.claude.json.stream')), true);
    assert.equal(existsSync(join(root, 'gone.claude.json.stream')), false);
    mk('c.deb', old);
    const busy = mkdtempSync(join(tmpdir(), 'cleanspot-busy-')), fd = openSync(join(busy, 'lock'), 'w');
    try { assert.equal(cleanSpot({ dir: root, maxAge: 6 * H, busy }).count, 0); } finally { closeSync(fd); rmSync(busy, { recursive: true, force: true }); }
    assert.equal(existsSync(join(root, 'c.deb')), true);
  } finally { rmSync(root, { recursive: true, force: true }); }
});
