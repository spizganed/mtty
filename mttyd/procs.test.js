import test from 'node:test';
import assert from 'node:assert/strict';
import { BUILD_IDLE_MS, BUILD_RESTING_MS, classify, lowMemory, memInfo, nameOf, parseStat, plan, readProcs, createTable } from './procs.js';

test('parseStat: a name with spaces and parentheses', () => {
  const s = parseStat('42 (my (odd) prog) S 7 42 42 0 -1 0 0 0 0 0 150 50 0 0 20 5 3 0 12345 0 2560 0');
  assert.equal(s.comm, 'my (odd) prog');
  assert.equal(s.ppid, 7);
  assert.equal(s.ticks, 200);
  assert.equal(s.nice, 5);
  assert.equal(s.start, 12345);
  assert.equal(s.rssPages, 2560);
});

test('classify and nameOf: builds, services, chats, mtty, the rest', () => {
  const p = (comm, args, env = {}) => ({ comm, args, env });
  assert.equal(classify(p('java', 'java -cp x org.gradle.launcher.daemon.bootstrap.GradleDaemon 8.9', { MTTY_SESSION: 'a' })), 'build');
  assert.equal(classify(p('python', 'python server.py', { MTTY_SVC: 'web' })), 'service');
  assert.equal(classify(p('claude', 'claude', { MTTY_SESSION: 'mtty' })), 'chat');
  assert.equal(classify(p('node', 'node server.js')), 'mtty');
  assert.equal(classify(p('mtty-sync', '/usr/local/bin/mtty-sync run')), 'mtty');
  assert.equal(classify(p('ssh', 'ssh -fN host')), 'other');
  assert.equal(classify(p('com.spizganed.mtty.dev', '')), 'app');
  assert.equal(nameOf({ comm: 'python', args: '/venv/bin/python /x/compare/server.py 48790' }), 'python server.py');
  assert.equal(nameOf({ comm: 'java', args: 'java GradleDaemon' }), 'Gradle daemon');
  assert.equal(nameOf({ comm: 'sh', args: '/bin/sh -c { tail -c 1 x; }' }), 'sh');
  assert.equal(nameOf({ comm: 'node', args: 'node server.js', kind: 'mtty' }), 'mttyd');
});

test('lowMemory: needs little RAM and little free swap', () => {
  const g = 1 << 30;
  assert.equal(lowMemory({ total: 10 * g, available: 0.5 * g, swapTotal: 8 * g, swapFree: 1 * g }), true);
  assert.equal(lowMemory({ total: 10 * g, available: 0.5 * g, swapTotal: 8 * g, swapFree: 4 * g }), false);
  assert.equal(lowMemory({ total: 10 * g, available: 3 * g, swapTotal: 0, swapFree: 0 }), false);
  assert.equal(memInfo('MemTotal: 100 kB\nMemAvailable: 5 kB\nSwapTotal: 0 kB\nSwapFree: 0 kB').available, 5120);
});

test('plan: sync goes to the background, builds get a low priority, an idle or the biggest resting build stops', () => {
  const g = 1 << 30, ok = { total: 10 * g, available: 5 * g, swapTotal: 8 * g, swapFree: 8 * g }, low = { ...ok, available: 0.2 * g, swapFree: 0.5 * g };
  const list = [
    { pid: 1, comm: 'mtty-sync', kind: 'mtty', idleMs: 0, rss: 1 },
    { pid: 2, comm: 'java', kind: 'build', name: 'Gradle daemon', idleMs: BUILD_RESTING_MS, rss: 2 * g },
    { pid: 3, comm: 'java', kind: 'build', name: 'Kotlin daemon', idleMs: BUILD_RESTING_MS, rss: g },
    { pid: 4, comm: 'claude', kind: 'chat', idleMs: BUILD_IDLE_MS * 9, rss: 3 * g },
  ];
  assert.deepEqual(plan(list, ok).map(a => [a.pid, a.do]), [[1, 'background'], [2, 'build'], [3, 'build']]);
  assert.deepEqual(plan(list, ok, new Set([1, 2, 3])), []);
  assert.deepEqual(plan(list, low, new Set([1, 2, 3])).map(a => [a.pid, a.do]), [[2, 'stop']]);
  list[2].idleMs = BUILD_IDLE_MS;
  assert.deepEqual(plan(list, low, new Set([1, 2, 3])).map(a => [a.pid, a.do]), [[3, 'stop']]);
});

test('plan: low memory never stops a build that works now', () => {
  const g = 1 << 30, low = { total: 10 * g, available: 0.2 * g, swapTotal: 8 * g, swapFree: 0.5 * g };
  const working = { pid: 2, comm: 'java', kind: 'build', name: 'Gradle daemon', idleMs: 0, rss: 3 * g };
  const resting = { pid: 3, comm: 'java', kind: 'build', name: 'Kotlin daemon', idleMs: BUILD_RESTING_MS, rss: g };
  assert.deepEqual(plan([working], low, new Set([2])), []);
  assert.deepEqual(plan([working, resting], low, new Set([2, 3])).map(a => [a.pid, a.do]), [[3, 'stop']]);
});

test('readProcs and the table: this process is in the list, with its owner tag and a CPU share on the second sample', () => {
  const me = readProcs().find(p => p.pid === process.pid);
  assert.ok(me && me.rss > 0);
  let t = Date.now();
  const sample = createTable({ now: () => t });
  sample();
  const end = Date.now() + 200; while (Date.now() < end); // CPU use
  t += 1000;
  const row = sample().find(p => p.pid === process.pid);
  assert.ok(row.cpu > 0);
  assert.equal(row.self, true);
  assert.equal(row.idleMs, 0);
});

test('createFakeProc: the uptime goes on, the load follows running processes, the CPU time never goes back', async () => {
  const { createFakeProc } = await import('./procs.js');
  const f = createFakeProc({ upAt: 0, upValue: 100, cpus: 2, btime: 5 });
  const list = [{ pid: 1, start: 1, ticks: 500, state: 'R' }, { pid: 2, start: 1, ticks: 100, state: 'S' }];
  const a = f(list, 10_000);
  assert.match(a.uptime, /^110\.00 /);
  const b = f([{ pid: 2, start: 1, ticks: 150, state: 'S' }], 15 * 60_000);
  assert.equal(b.stat.split('\n')[0].split(/\s+/)[1], '650'); // the ended process keeps its 500 ticks
  assert.ok(+a.loadavg.split(' ')[0] > 0);
  assert.ok(+b.loadavg.split(' ')[0] < +a.loadavg.split(' ')[0]);
  assert.match(b.stat, /btime 5\n/);
});
