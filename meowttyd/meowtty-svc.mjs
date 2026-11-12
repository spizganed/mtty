#!/usr/bin/env node
// meowtty-svc: the Services screen from a shell. It asks the app through meowttyd, which runs in the same Linux system.
// The list itself is ~/.config/meowtty/services.toml: an agent adds an entry there, and the app starts it.
//   meowtty-svc list [--json]                 the services, their state and their port
//   meowtty-svc status <id> [--json]          one service
//   meowtty-svc start|stop|restart <id>       do it now; the file does not change
//   meowtty-svc logs <id> [lines]             the last lines of its log (200 by default)
// Exit code 0 on success, 1 when the app says no, 3 when meowttyd does not answer.
import { readFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const { WebSocket } = require('ws');

const args = process.argv.slice(2);
const json = args.includes('--json');
const rest = args.filter(a => a !== '--json');
const cmd = rest[0];
const id = rest[1];
const lines = Number(rest[2] || 200);

function usage() {
  console.error('usage: meowtty-svc list [--json] | status <id> | start|stop|restart <id> | logs <id> [lines]');
}
if (!cmd) { usage(); process.exit(2); }

let token;
try { token = readFileSync(join(homedir(), '.config', 'meowtty', 'token'), 'utf8').trim(); } catch {
  console.error('meowtty-svc: no token in ~/.config/meowtty/token. Open MeowTTY first.');
  process.exit(3);
}
// The port file is for a shell that has no MEOWTTY_PORT (a service, a script, a plain login).
let port = process.env.MEOWTTY_PORT;
if (!port) { try { port = readFileSync(join(homedir(), '.config', 'meowtty/meowttyd.port'), 'utf8').trim(); } catch {} }
port = port || 8765;
const ws = new WebSocket(`ws://127.0.0.1:${port}/?token=${token}`);
const stop = code => { try { ws.close(); } catch {} process.exit(code); };
const timer = setTimeout(() => { console.error('meowtty-svc: the app did not answer'); stop(3); }, 25000); // the app waits for the service

ws.on('open', () => ws.send(JSON.stringify({ t: 'svc', cmd, id, lines })));
ws.on('error', e => { console.error(`meowtty-svc: cannot reach meowttyd on 127.0.0.1:${port}: ${e.message}`); stop(3); });
ws.on('message', raw => {
  let m;
  try { m = JSON.parse(raw.toString()); } catch { return; }
  if (m.t !== 'svc-res') return;
  clearTimeout(timer);
  if (!m.ok) { console.error(`meowtty-svc: ${m.error}`); stop(1); return; }
  if (json) { console.log(JSON.stringify(m.services ?? m.service ?? m, null, 2)); stop(0); return; }
  if (m.services) {
    const rows = m.services.map(s => [s.id, s.state, s.label, s.port ?? '']);
    const w = [0, 1, 2, 3].map(i => Math.max(...rows.map(r => String(r[i]).length), 4));
    for (const r of rows) console.log(r.map((c, i) => String(c).padEnd(w[i])).join('  ').trimEnd());
  } else if (m.service) {
    const s = m.service;
    console.log(`${s.id}: ${s.state}${s.port ? ` on 127.0.0.1:${s.port}` : ''}${s.error ? ` (${s.error})` : ''} — ${s.label}`);
  } else if (m.lines) {
    for (const l of m.lines) console.log(l);
  } else if (m.state) {
    console.log(`${id}: ${m.state}`);
  } else {
    console.log(JSON.stringify(m));
  }
  stop(0);
});
