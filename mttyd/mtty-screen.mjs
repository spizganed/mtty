#!/usr/bin/env node
// mtty-screen: read the screen and the commands of a mtty session from a shell or an agent.
//   mtty-screen list [--json]                       the sessions
//   mtty-screen [show] [session] [--history N] [--json]   the screen (with --json: styled runs, cursor, modes)
//   mtty-screen last [session] [--json]             the output and exit code of the last command (shell sessions)
//   mtty-screen commands [session] [-n N] [--json]  the recent commands with their exit codes
// With no session, it reads the session this shell runs in. Exit code 0 on success, 1 on an error,
// 3 when mttyd does not answer. For "last", the exit code of the command when it is 1 to 125.
import { readFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';
import { execFileSync } from 'node:child_process';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const { WebSocket } = require('ws');

const args = process.argv.slice(2);
const json = args.includes('--json');
const opt = name => { const i = args.indexOf(name); return i >= 0 ? args[i + 1] : undefined; };
const words = args.filter((a, i) => !a.startsWith('-') && !['--history', '-n'].includes(args[i - 1]));
const commands = ['list', 'show', 'last', 'commands'];
const cmd = commands.includes(words[0]) ? words[0] : 'show';
let session = commands.includes(words[0]) ? words[1] : words[0];

function usage() {
  console.error('usage: mtty-screen list | [show] [session] [--history N] | last [session] | commands [session] [-n N]  (--json for data)');
}
if (args.includes('-h') || args.includes('--help')) { usage(); process.exit(0); }

// No session named: the session of this shell (a PTY host session names itself, a tmux one asks tmux).
if (!session && cmd !== 'list') session = process.env.MTTY_SESSION;
if (!session && cmd !== 'list') {
  try { session = execFileSync('tmux', ['display', '-p', '#S'], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] }).trim(); } catch {}
  if (!session) { console.error('mtty-screen: name a session (mtty-screen list shows them)'); process.exit(1); }
}

let token;
try { token = readFileSync(join(homedir(), '.config', 'mtty', 'token'), 'utf8').trim(); } catch {
  console.error('mtty-screen: no token in ~/.config/mtty/token. Open mtty first.');
  process.exit(3);
}
let port = process.env.MTTY_PORT;
if (!port) { try { port = readFileSync(join(homedir(), '.config', 'mtty/mttyd.port'), 'utf8').trim(); } catch {} }
port = port || 8767;
const ws = new WebSocket(`ws://127.0.0.1:${port}/?token=${token}`);
const stop = code => { try { ws.close(); } catch {} process.exit(code); };
const timer = setTimeout(() => { console.error('mtty-screen: mttyd did not answer'); stop(3); }, 8000);

const request = {
  list: { t: 'list' },
  show: { t: 'screen', session, history: Number(opt('--history') || 0) },
  // Two: in its own session, the newest command is this one, still running.
  last: { t: 'shell-commands', session, count: 2, outputs: 2 },
  commands: { t: 'shell-commands', session, count: Number(opt('-n') || 20), outputs: 0 },
}[cmd];
const answer = { list: 'sessions', show: 'screen', last: 'shell-commands', commands: 'shell-commands' }[cmd];

ws.on('open', () => ws.send(JSON.stringify(request)));
ws.on('error', e => { console.error(`mtty-screen: cannot reach mttyd on 127.0.0.1:${port}: ${e.message}`); stop(3); });
ws.on('message', raw => {
  let m;
  try { m = JSON.parse(raw.toString()); } catch { return; }
  if (m.t !== answer) return;
  clearTimeout(timer);
  if (m.error) { console.error(`mtty-screen: ${m.error}`); stop(1); return; }
  if (json) { console.log(JSON.stringify(cmd === 'list' ? m.list : cmd === 'show' ? m : m.list, null, 2)); stop(0); return; }
  if (cmd === 'list') {
    for (const s of m.list) console.log(`${s.name}\t${s.window}\t${s.path}`);
  } else if (cmd === 'show') {
    for (const l of m.lines) console.log(l.text);
  } else if (cmd === 'commands') {
    for (const c of m.list) console.log(`${c.running ? 'running' : `exit ${c.exit}`}\t${c.seconds ?? ''}s\t${c.cmd}`);
  } else {
    const done = m.list.filter(x => !x.running);
    const c = done[done.length - 1] ?? m.list[m.list.length - 1];
    if (!c) { console.error('mtty-screen: no command yet (only shell sessions of mtty log commands)'); stop(1); return; }
    if (c.output) console.log(c.output);
    console.error(`[${c.running ? 'still running' : `exit ${c.exit}`}] ${c.cmd}`);
    stop(!c.running && Number.isInteger(c.exit) ? Math.min(Math.max(c.exit, 0), 125) : 0);
    return;
  }
  stop(0);
});
