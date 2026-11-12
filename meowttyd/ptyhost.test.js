import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, existsSync, readFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { frame, reader, data, parseData, connect, ensureHost, keyBytes } from './ptyhost-client.mjs';

// The host is an arm64 binary (tools/ptyhost/build.sh): the tests that need it run only where it runs.
const HOST = fileURLToPath(new URL('./prebuilt/meowtty-ptyhost', import.meta.url));
// On another CPU the exec fails, and the shell fallback of execvp hides that error: the host's own bind message is the sign.
const hasHost = existsSync(HOST) && /^bind:/.test(spawnSync(HOST, ['/dev/null/x'], { timeout: 3000, encoding: 'utf8' }).stderr || '');
const skip = !hasHost && 'the meowtty-ptyhost binary does not run here';
const sleep = ms => new Promise(r => setTimeout(r, ms));
async function until(f, ms = 5000) { for (const end = Date.now() + ms; Date.now() < end; await sleep(30)) if (await f()) return true; return false; }
const sockPath = () => join(mkdtempSync(join(tmpdir(), 'ptyhost-')), 'h.sock');

test('frames split and join at any chunk size', () => {
  const got = [];
  const r = reader((t, p) => got.push([t, t === 'D' ? parseData(p) : p.toString()]));
  const all = Buffer.concat([frame('J', '{"op":"hello"}'), data('s1', 'héllo')]);
  for (const b of all) r(Buffer.from([b]));
  assert.deepEqual(got[0], ['J', '{"op":"hello"}']);
  assert.equal(got[1][1].id, 's1');
  assert.equal(got[1][1].bytes.toString(), 'héllo');
});

test('sessions live on after the process that started the host exits', { skip }, async () => {
  const sock = sockPath();
  const client = fileURLToPath(new URL('./ptyhost-client.mjs', import.meta.url));
  // A "meowttyd" in its own process: it starts the host and a session, then exits.
  const code = `import { ensureHost } from ${JSON.stringify(client)};
    const c = await ensureHost(${JSON.stringify(sock)});
    await c.request('spawn', { id: 'a', file: 'sh', args: ['-c', 'echo first; read x; echo got:$x; sleep 30'] });
    process.exit(0);`;
  const r = spawnSync(process.execPath, ['--input-type=module', '-e', code], { encoding: 'utf8' });
  assert.equal(r.status, 0, r.stderr);

  // A new "meowttyd": the session still runs, and a snapshot of its screen comes first.
  let out = '';
  const events = [];
  const c = await ensureHost(sock, { onData: (id, b) => { if (id === 'a') out += b; }, onEvent: m => events.push(m) });
  assert.equal(c.host.version, 4);
  const list = (await c.request('list')).list;
  assert.equal(list.length, 1);
  assert.equal(list[0].exit, null);
  await c.request('attach', { id: 'a' });
  assert.ok(await until(() => out.includes('first')), out);
  c.write('a', 'meow\r');
  assert.ok(await until(() => out.includes('got:meow')), out);

  // A second host on the same socket exits and leaves the first one.
  const pid = Number(readFileSync(`${sock}.pid`, 'utf8'));
  spawnSync(HOST, [sock], { timeout: 5000 });
  assert.equal(Number(readFileSync(`${sock}.pid`, 'utf8')), pid);

  // The end of a program is an event, and the session stays in the list until it is forgotten.
  await c.request('kill', { id: 'a' });
  assert.ok(await until(() => events.some(e => e.op === 'exit' && e.id === 'a')));
  assert.notEqual((await c.request('list')).list[0].exit, null);
  await c.request('forget', { id: 'a' });
  assert.equal((await c.request('list')).list.length, 0);
  await c.request('quit');
  assert.ok(await until(() => !existsSync(sock)));
});

test('quit refuses while a session runs, unless forced', { skip }, async () => {
  const sock = sockPath();
  const c = await ensureHost(sock);
  await c.request('spawn', { id: 'b', file: 'sleep', args: ['30'] });
  await assert.rejects(c.request('quit'), /1 sessions still run/);
  await c.request('quit', { force: true });
  assert.ok(await until(() => !existsSync(sock)));
});

test('a client that is gone does not stop the session', { skip }, async () => {
  const sock = sockPath();
  const a = await ensureHost(sock);
  await a.request('spawn', { id: 'c', file: 'sh', args: ['-c', 'i=0; while :; do i=$((i+1)); echo n$i; sleep 0.05; done'] });
  await a.request('attach', { id: 'c' });
  a.socket.destroy();
  await sleep(300);
  let out = '';
  const b = await connect(sock, { onData: (id, d) => { out += d; } });
  await b.request('attach', { id: 'c' });
  assert.ok(await until(() => /n\d+/.test(out)));
  assert.equal((await b.request('list')).list[0].exit, null);
  await b.request('quit', { force: true });
});

test('screen reads lines, history ranges, joined lines and styles', { skip }, async () => {
  const sock = sockPath();
  const c = await ensureHost(sock);
  // 30 numbered lines on a 20 x 5 screen: 25 go into the history. Then a line of 30 characters (it wraps) and a red word.
  await c.request('spawn', { id: 'd', file: 'sh', cols: 20, rows: 5, args: ['-c', 'for i in $(seq 1 30); do echo L$i; done; printf "%030d\\n" 0; printf "\\033[31mred\\033[0m"; sleep 30'] });
  await until(async () => (await c.request('screen', { id: 'd' })).lines.some(l => l.includes('red')));
  const s = await c.request('screen', { id: 'd' });
  assert.equal(s.rows, 5);
  assert.equal(s.cols, 20);
  assert.ok(s.history > 20, String(s.history));
  assert.equal(s.lines.at(-1), 'red');
  const top = await c.request('screen', { id: 'd', from: -s.history, to: -s.history + 1 });
  assert.deepEqual(top.lines, ['L1', 'L2']);
  const joined = await c.request('screen', { id: 'd', joined: true });
  assert.ok(joined.lines.includes('0'.repeat(30)), JSON.stringify(joined.lines));
  const styled = await c.request('screen', { id: 'd', styled: true });
  assert.match(styled.lines.at(-1), /\x1b\[(31|38;5;1)mred/);
  await c.request('quit', { force: true });
});

test('commands give the OSC 133 marks of each command', { skip }, async () => {
  const sock = sockPath();
  const c = await ensureHost(sock);
  // As bash does it: the prompt, the typed command and Enter, then C at the start of the next row.
  const script = 'printf "\\033]133;A\\007$ cmd\\n\\033]133;C\\007"; echo one; echo two; printf "\\033]133;D;3\\007"; printf "\\033]133;A\\007$ cmd\\n\\033]133;C\\007"; sleep 30';
  await c.request('spawn', { id: 'e', file: 'sh', args: ['-c', script] });
  assert.ok(await until(async () => (await c.request('commands', { id: 'e' })).list.length === 2));
  const { list } = await c.request('commands', { id: 'e' });
  assert.equal(list[0].running, false);
  assert.equal(list[0].exit, 3);
  const out = await c.request('screen', { id: 'e', from: list[0].start, to: list[0].end - 1 });
  assert.deepEqual(out.lines, ['one', 'two']);
  assert.equal(list[1].running, true);
  await c.request('quit', { force: true });
});

test('OSC 7501 states come out as events and in the list', { skip }, async () => {
  const sock = sockPath();
  const events = [];
  const c = await ensureHost(sock, { onEvent: m => events.push(m) });
  await c.request('spawn', { id: 'f', file: 'sh', args: ['-c', 'printf "\\033]7501;state=working:app=test\\007"; sleep 30'] });
  assert.ok(await until(() => events.some(e => e.op === 'status' && e.id === 'f')), JSON.stringify(events));
  const e = events.find(x => x.op === 'status');
  assert.equal(e.status.state, 'working');
  assert.equal((await c.request('list')).list[0].status.state, 'working');
  await c.request('quit', { force: true });
});

test('send-keys words become terminal bytes', () => {
  assert.equal(keyBytes(['/usage', 'Enter']), '/usage\r');
  assert.equal(keyBytes(['C-u', 'Up', 'BTab', 'Escape']), '\x15\x1b[A\x1b[Z\x1b');
  assert.equal(keyBytes(['M-x']), '\x1bx');
});

test('a respawn keeps the session, its name and its views; the title shows in the list', { skip }, async () => {
  const sock = sockPath();
  let out = '';
  const c = await ensureHost(sock, { onData: (id, b) => { if (id === 'r') out += b; } }, { host: HOST });
  await c.request('spawn', { id: 'r', name: 'claude', file: 'sh', args: ['-c', 'printf "\\033]0;first title\\007"; echo one; sleep 30'], cols: 60, rows: 20 });
  await c.request('attach', { id: 'r' });
  assert.ok(await until(() => out.includes('one')), out);
  let x = (await c.request('list')).list[0];
  assert.equal(x.name, 'claude');
  assert.equal(x.title, 'first title');
  const pid = x.pid;
  await assert.rejects(c.request('spawn', { id: 'r', file: 'sh', args: ['-c', 'true'] }), /session exists/);
  await c.request('spawn', { id: 'r', replace: true, file: 'sh', args: ['-c', 'echo two; stty size; sleep 30'] });
  assert.ok(await until(() => out.includes('20 60')), out); // the old size stays
  x = (await c.request('list')).list[0];
  assert.notEqual(x.pid, pid);
  assert.equal(x.name, 'claude');
  assert.equal(x.exit, null);
  await c.request('quit', { force: true });
  c.close();
});
