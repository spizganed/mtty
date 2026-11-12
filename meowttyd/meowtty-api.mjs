#!/usr/bin/env node
// meowtty-api: the phone from a shell. The app does the work; meowttyd passes the request.
//   meowtty-api clipboard-get              print the Android clipboard (Android allows it only while MeowTTY is in front)
//   meowtty-api clipboard-set [text...]    set the Android clipboard; with no text it reads stdin
//   meowtty-api toast <text...>            show a short message on the screen
//   meowtty-api vibrate [ms]               vibrate (200 ms by default)
//   meowtty-api battery                    print the battery as JSON: percent, charging, temperature
//   meowtty-api open <url>                 open a link in the browser of the phone
//   meowtty-api notify <title> [text...]   post a phone notification (for example when a long job ends)
//   meowtty-api share <file>               send a file to another app through the Android share sheet
//   meowtty-api share-text [text...]       send text through the share sheet; with no text it reads stdin
//   meowtty-api network                    print the connection as JSON: connected, transport (wifi, cellular, vpn), internet, metered
//   meowtty-api location                   print the location as JSON (allow Location for MeowTTY in the Android settings first)
//   meowtty-api dialog <question...>       ask Yes or No in a phone notification; prints yes or no
//   meowtty-api dialog --text <question...>          ask for a typed answer; prints it
//   meowtty-api dialog --choice a,b,c <question...>  ask for one of up to 3 options; prints it
//                                          dialog waits up to 5 minutes; no answer (or a swipe away) gives exit code 1
// Exit code 0 on success, 1 when the app says no, 2 for a wrong command, 3 when meowttyd or the app does not answer.
import { readFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { join, resolve } from 'node:path';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const { WebSocket } = require('ws');

const [cmd, ...rest] = process.argv.slice(2);
const COMMANDS = ['clipboard-get', 'clipboard-set', 'toast', 'vibrate', 'battery', 'open', 'notify', 'share', 'share-text', 'network', 'location', 'dialog'];
if (!COMMANDS.includes(cmd)) {
  console.error(`usage: meowtty-api ${COMMANDS.join(' | ')}`);
  process.exit(2);
}
let text = rest.join(' ');
if (['clipboard-set', 'share-text'].includes(cmd) && !rest.length) text = readFileSync(0, 'utf8').replace(/\n$/, '');
if (['toast', 'open', 'notify', 'share', 'share-text'].includes(cmd) && !text) { console.error(`meowtty-api: ${cmd} needs a text`); process.exit(2); }
// notify: the first word group is the title, the rest the text, one line each.
if (cmd === 'notify') text = [rest[0], rest.slice(1).join(' ')].join('\n');
// dialog: the kind and the options go as JSON.
if (cmd === 'dialog') {
  const args = [...rest];
  let kind = 'confirm', options = [];
  if (args[0] === '--text') { kind = 'text'; args.shift(); }
  else if (args[0] === '--choice') { kind = 'choice'; args.shift(); options = String(args.shift() || '').split(',').map(x => x.trim()).filter(Boolean); }
  const question = args.join(' ');
  if (!question) { console.error('meowtty-api: dialog needs a question'); process.exit(2); }
  if (kind === 'choice' && (options.length < 1 || options.length > 3)) { console.error('meowtty-api: --choice takes 1 to 3 options, split by commas'); process.exit(2); }
  text = JSON.stringify({ kind, question, options });
}
// share: the app reads the file from the Linux system, so it needs the full path.
if (cmd === 'share') text = resolve(text);

let token;
try { token = readFileSync(join(homedir(), '.config', 'meowtty', 'token'), 'utf8').trim(); } catch {
  console.error('meowtty-api: no token in ~/.config/meowtty/token. Open MeowTTY first.');
  process.exit(3);
}
let port = process.env.MEOWTTY_PORT;
if (!port) { try { port = readFileSync(join(homedir(), '.config', 'meowtty/meowttyd.port'), 'utf8').trim(); } catch {} }
port = port || 8765;
const ws = new WebSocket(`ws://127.0.0.1:${port}/?token=${token}`);
const stop = code => { try { ws.close(); } catch {} process.exit(code); };
// location waits up to 8 s for a fix; dialog waits up to 5 minutes for the user.
const timer = setTimeout(() => { console.error('meowtty-api: the app did not answer'); stop(3); }, cmd === 'dialog' ? 320000 : 20000);

ws.on('open', () => ws.send(JSON.stringify({ t: 'api', cmd, text })));
ws.on('error', e => { console.error(`meowtty-api: cannot reach meowttyd on 127.0.0.1:${port}: ${e.message}`); stop(3); });
ws.on('message', raw => {
  let m;
  try { m = JSON.parse(raw.toString()); } catch { return; }
  if (m.t !== 'api-res') return;
  clearTimeout(timer);
  if (!m.ok) { console.error(`meowtty-api: ${m.error}`); stop(1); return; }
  if (m.text != null) process.stdout.write(m.text.endsWith('\n') ? m.text : `${m.text}\n`);
  else if (m.data) console.log(JSON.stringify(m.data, null, 2));
  stop(0);
});
