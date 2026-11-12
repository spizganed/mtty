import test from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdtempSync, existsSync, readFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { frame, reader, data, parseData } from './ptyhost.mjs';
import { connect, ensureHost } from './ptyhost-client.mjs';

const hasPty = (() => { try { return !!import.meta.resolve('node-pty'); } catch { return false; } })();
const sleep = ms => new Promise(r => setTimeout(r, ms));
async function until(f, ms = 5000) { for (const end = Date.now() + ms; Date.now() < end; await sleep(30)) if (f()) return true; return false; }

test('frames split and join at any chunk size', () => {
  const got = [];
  const r = reader((t, p) => got.push([t, t === 'D' ? parseData(p) : p.toString()]));
  const all = Buffer.concat([frame('J', '{"op":"hello"}'), data('s1', 'héllo')]);
  for (const b of all) r(Buffer.from([b]));
  assert.deepEqual(got[0], ['J', '{"op":"hello"}']);
  assert.equal(got[1][1].id, 's1');
  assert.equal(got[1][1].bytes.toString(), 'héllo');
});

test('sessions live on after the process that started the host exits', { skip: !hasPty && 'node-pty is not installed' }, async () => {
  const sock = join(mkdtempSync(join(tmpdir(), 'ptyhost-')), 'h.sock');
  const client = fileURLToPath(new URL('./ptyhost-client.mjs', import.meta.url));
  // An "meowttyd" in its own process: it starts the host and a session, then exits.
  const code = `import { ensureHost } from ${JSON.stringify(client)};
    const c = await ensureHost(${JSON.stringify(sock)});
    await c.request('spawn', { id: 'a', file: 'sh', args: ['-c', 'echo first; read x; echo got:$x; sleep 30'] });
    process.exit(0);`;
  const r = spawnSync(process.execPath, ['--input-type=module', '-e', code], { encoding: 'utf8' });
  assert.equal(r.status, 0, r.stderr);

  // A new "meowttyd": the session still runs, and its output so far comes first.
  let out = '';
  const events = [];
  const c = await ensureHost(sock, { onData: (id, b) => { if (id === 'a') out += b; }, onEvent: m => events.push(m) });
  const list = (await c.request('list')).list;
  assert.equal(list.length, 1);
  assert.equal(list[0].exit, null);
  await c.request('attach', { id: 'a' });
  assert.ok(await until(() => out.includes('first')), out);
  c.write('a', 'meow\r');
  assert.ok(await until(() => out.includes('got:meow')), out);

  // A second host on the same socket exits and leaves the first one.
  const pid = Number(readFileSync(`${sock}.pid`, 'utf8'));
  spawnSync(process.execPath, [fileURLToPath(new URL('./ptyhost.mjs', import.meta.url)), sock], { timeout: 5000 });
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

test('quit refuses while a session runs, unless forced', { skip: !hasPty && 'node-pty is not installed' }, async () => {
  const sock = join(mkdtempSync(join(tmpdir(), 'ptyhost-')), 'h.sock');
  const c = await ensureHost(sock);
  await c.request('spawn', { id: 'b', file: 'sleep', args: ['30'] });
  await assert.rejects(c.request('quit'), /1 sessions still run/);
  await c.request('quit', { force: true });
  assert.ok(await until(() => !existsSync(sock)));
});

test('a client that is gone does not stop the session', { skip: !hasPty && 'node-pty is not installed' }, async () => {
  const sock = join(mkdtempSync(join(tmpdir(), 'ptyhost-')), 'h.sock');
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
