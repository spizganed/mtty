// Starts an isolated mttyd and gives a small client for its WebSocket protocol.
// The mttyd gets a new empty HOME, its own port and its own tmux socket (MTTY_SOCK), so it never touches a real mttyd or its sessions.
import { spawn } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { createRequire } from 'node:module';

/** A second WebSocket connection to the same mttyd. */
export async function startSecond(client) {
  const token = readFileSync(join(client.home, '.config', 'mtty', 'token'), 'utf8').trim();
  const { WebSocket } = createRequire(import.meta.url)('ws');
  const ws = new WebSocket(`ws://127.0.0.1:${client.port}/?token=${token}`);
  await new Promise((resolve, reject) => { ws.on('open', resolve); ws.on('error', reject); });
  const waiters = [];
  ws.on('message', (raw, isBinary) => {
    if (isBinary) return;
    const m = JSON.parse(raw);
    for (const w of [...waiters]) if (w.test(m)) { waiters.splice(waiters.indexOf(w), 1); w.resolve(m); }
  });
  return {
    send: m => ws.send(JSON.stringify(m)),
    close: () => ws.close(),
    /** Waits for the next message that matches `test` (a function). */
    wait: (test, ms = 10000) => new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('timed out waiting for a message')), ms);
      waiters.push({ test, resolve: m => { clearTimeout(timer); resolve(m); } });
    }),
  };
}

// [files]: { path in the new home: text }, written before mttyd starts (a state file that a run before left, for example).
export async function startMttyd({ dir, port = 20000 + Math.floor(Math.random() * 20000), files = {} } = {}) {
  const home = mkdtempSync(join(tmpdir(), 'litterbox-'));
  for (const [path, text] of Object.entries(files)) { mkdirSync(dirname(join(home, path)), { recursive: true }); writeFileSync(join(home, path), text); }
  const sock = `litterbox-${port}`;
  // ~/bin of the new home comes first: a test can put a stand-in for an agent there.
  // MTTY_LINK_DIR: the Rust mttyd puts its mtty-* links there, not in the real /usr/local/bin of this system.
  const env = { ...process.env, HOME: home, PATH: `${home}/bin:${process.env.PATH}`, MTTY_PORT: String(port), MTTY_SOCK: sock, MTTY_LINK_DIR: `${home}/bin` };
  // MTTYD_BIN: the Rust mttyd binary in place of `node server.js`. It finds its shell hooks and helpers in MTTYD_DIR.
  // With no server.js (mtty 2.0 and later) the Rust binary of the repo is the default.
  const bin = process.env.MTTYD_BIN || (existsSync(join(dir, 'server.js')) ? null : join(dir, '..', 'mttyd-rs', 'target', 'debug', 'mttyd'));
  const child = bin ? spawn(bin, [], { cwd: dir, env: { ...env, MTTYD_DIR: dir }, stdio: ['ignore', 'pipe', 'pipe'] })
    : spawn('node', ['server.js'], { cwd: dir, env, stdio: ['ignore', 'pipe', 'pipe'] });
  let log = '';
  const gone = () => { child.kill('SIGKILL'); rmSync(home, { recursive: true, force: true }); };
  await new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error(`mttyd did not start:\n${log}`)), 20000);
    const on = d => { log += d; if (log.includes('mttyd on ws://')) { clearTimeout(timer); resolve(); } };
    child.stdout.on('data', on);
    child.stderr.on('data', on);
    child.on('exit', code => reject(new Error(`mttyd exited with ${code}:\n${log}`)));
  }).catch(e => { gone(); throw e; });
  const token = readFileSync(join(home, '.config', 'mtty', 'token'), 'utf8').trim();
  const { WebSocket } = createRequire(import.meta.url)('ws');

  const ws = new WebSocket(`ws://127.0.0.1:${port}/?token=${token}`);
  await new Promise((resolve, reject) => { ws.on('open', resolve); ws.on('error', reject); });
  const seen = []; // every JSON message, in order
  const waiters = [];
  ws.on('message', (raw, isBinary) => {
    if (isBinary) return;
    const m = JSON.parse(raw);
    seen.push(m);
    for (const w of [...waiters]) if (w.test(m)) { waiters.splice(waiters.indexOf(w), 1); w.resolve(m); }
  });

  const client = {
    home, port, seen, dir,
    send: m => ws.send(JSON.stringify(m)),
    /** Waits for the next message that matches `test` (a type string or a function). */
    wait(test, ms = 10000) {
      const fn = typeof test === 'string' ? m => m.t === test : test;
      return new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new Error(`timed out waiting for ${typeof test === 'string' ? test : 'a message'}`)), ms);
        waiters.push({ test: fn, resolve: m => { clearTimeout(timer); resolve(m); } });
      });
    },
    /** Sends a message and waits for the reply of type `reply`. Old messages of that type are dropped first. */
    ask(m, reply = m.t, ms = 10000) {
      for (let i = seen.length - 1; i >= 0; i--) if (seen[i].t === reply) seen.splice(i, 1);
      const p = client.wait(reply, ms);
      client.send(m);
      return p;
    },
    async stop() {
      ws.close();
      child.kill();
      spawn('tmux', ['-L', sock, 'kill-server'], { stdio: 'ignore' }); // only the socket of this run
      spawn('pkill', ['-f', `mtty-ptyhost ${home}/`], { stdio: 'ignore' }); // the PTY host of this run outlives mttyd
      await new Promise(r => setTimeout(r, 300));
      rmSync(home, { recursive: true, force: true });
    },
  };
  return client;
}
