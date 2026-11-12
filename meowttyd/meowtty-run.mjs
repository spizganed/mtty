#!/usr/bin/env node
// meowtty-run: run a command in another installed Linux system, or copy files into this one. The app does the work.
//   meowtty-run list                              the installed systems
//   meowtty-run <system> <command...>             run a command with bash in that system (debian, ubuntu, arch)
//   meowtty-run copy <system> <everything|projects|logins>
//                                                 copy from that system into the one in use
// The output comes line by line. Exit code: that of the command; 3 when meowttyd or the app does not answer.
// Ctrl+C stops the command in the other system.
import { readFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const { WebSocket } = require('ws');

const [a, b, ...rest] = process.argv.slice(2);
let msg;
if (a === 'list') msg = { t: 'run', op: 'list' };
else if (a === 'copy' && b && rest[0]) msg = { t: 'run', op: 'copy', distro: b, what: rest[0] };
else if (a && a !== 'copy' && b) msg = { t: 'run', op: 'exec', distro: a, command: [b, ...rest].join(' ') };
else {
  console.error('usage: meowtty-run list | <system> <command...> | copy <system> <everything|projects|logins>');
  process.exit(2);
}

let token;
try { token = readFileSync(join(homedir(), '.config', 'meowtty', 'token'), 'utf8').trim(); } catch {
  console.error('meowtty-run: no token in ~/.config/meowtty/token. Open MeowTTY first.');
  process.exit(3);
}
let port = process.env.MEOWTTY_PORT;
if (!port) { try { port = readFileSync(join(homedir(), '.config', 'meowtty/meowttyd.port'), 'utf8').trim(); } catch {} }
port = port || 8765;
const ws = new WebSocket(`ws://127.0.0.1:${port}/?token=${token}`);
const stop = code => { try { ws.close(); } catch {} process.exit(code); };
process.on('SIGINT', () => stop(130)); // closing the link cancels the command in the app

ws.on('open', () => ws.send(JSON.stringify(msg)));
ws.on('error', e => { console.error(`meowtty-run: cannot reach meowttyd on 127.0.0.1:${port}: ${e.message}`); stop(3); });
ws.on('message', raw => {
  let m;
  try { m = JSON.parse(raw.toString()); } catch { return; }
  if (m.t !== 'run-res') return;
  if (m.line != null) console.log(m.line);
  if (m.done) {
    if (m.error) console.error(`meowtty-run: ${m.error}`);
    stop(m.code ?? 1);
  }
});
