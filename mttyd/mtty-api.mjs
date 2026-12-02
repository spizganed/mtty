#!/usr/bin/env node
// mtty-api: the phone from a shell. The app does the work; mttyd passes the request.
//   mtty-api clipboard-get              print the Android clipboard (Android allows it only while mtty is in front)
//   mtty-api clipboard-set [text...]    set the Android clipboard; with no text it reads stdin
//   mtty-api toast <text...>            show a short message on the screen
//   mtty-api vibrate [ms]               vibrate (200 ms by default)
//   mtty-api battery                    print the battery as JSON: percent, charging, temperature
//   mtty-api open <url>                 open a link in the browser of the phone
//   mtty-api notify <title> [text...]   post a phone notification (for example when a long job ends)
//   mtty-api share <file>               send a file to another app through the Android share sheet
//   mtty-api share-text [text...]       send text through the share sheet; with no text it reads stdin
//   mtty-api network                    print the connection as JSON: connected, transport (wifi, cellular, vpn), internet, metered
//   mtty-api location                   print the location as JSON (allow Location for mtty in the Android settings first)
//   mtty-api dialog <question...>       ask Yes or No in a phone notification; prints yes or no
//   mtty-api dialog --text <question...>          ask for a typed answer; prints it
//   mtty-api dialog --choice a,b,c <question...>  ask for one of up to 3 options; prints it
//                                          dialog waits up to 5 minutes; no answer (or a swipe away) gives exit code 1
//   mtty-api mcp                        run these calls as an MCP server on stdio (mcp-phone.mjs)
// Exit code 0 on success, 1 when the app says no, 2 for a wrong command, 3 when mttyd or the app does not answer.
import { readFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { join, resolve } from 'node:path';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const { WebSocket } = require('ws');

const [cmd, ...rest] = process.argv.slice(2);
if (cmd === 'mcp') { await mcp(); } else { await cli(); }

/**
 * One call through mttyd to the app: {ok, text?, data?, error?}. [from] names the agent that asks; mttyd adds the chat
 * ($MTTY_SESSION), and the app shows both when the call asks the user or reads the location.
 */
function call(cmd, text, from) {
  let token;
  try { token = readFileSync(join(homedir(), '.config', 'mtty', 'token'), 'utf8').trim(); } catch {
    return Promise.resolve({ ok: false, code: 3, error: 'no token in ~/.config/mtty/token. Open mtty first.' });
  }
  let port = process.env.MTTY_PORT;
  if (!port) { try { port = readFileSync(join(homedir(), '.config', 'mtty/mttyd.port'), 'utf8').trim(); } catch {} }
  port = port || 8767;
  return new Promise(done => {
    const ws = new WebSocket(`ws://127.0.0.1:${port}/?token=${token}`);
    const end = r => { clearTimeout(timer); try { ws.close(); } catch {} done(r); };
    // location waits up to 8 s for a fix; dialog waits up to 5 minutes for the user.
    const timer = setTimeout(() => end({ ok: false, code: 3, error: 'the app did not answer' }), cmd === 'dialog' ? 320000 : cmd === 'delegate' ? 620000 : 20000);
    ws.on('open', () => ws.send(JSON.stringify({ t: 'api', cmd, text, from, session: process.env.MTTY_SESSION || '' })));
    ws.on('error', e => end({ ok: false, code: 3, error: `cannot reach mttyd on 127.0.0.1:${port}: ${e.message}` }));
    ws.on('message', raw => {
      let m;
      try { m = JSON.parse(raw.toString()); } catch { return; }
      if (m.t === 'api-res') end(m.ok ? m : { ...m, code: 1 });
    });
  });
}

/** The MCP server: one JSON-RPC message per line in, one answer per line out. */
async function mcp() {
  const { handle } = await import('./mcp-phone.mjs');
  const { createInterface } = await import('node:readline');
  const state = {};
  for await (const line of createInterface({ input: process.stdin })) {
    if (!line.trim()) continue;
    let msg;
    try { msg = JSON.parse(line); } catch { process.stdout.write(JSON.stringify({ jsonrpc: '2.0', id: null, error: { code: -32700, message: 'Parse error' } }) + '\n'); continue; }
    // A dialog waits for the user: other calls go on meanwhile.
    handle(msg, call, state).then(r => { if (r) process.stdout.write(JSON.stringify(r) + '\n'); });
  }
}

async function cli() {
const COMMANDS = ['clipboard-get', 'clipboard-set', 'toast', 'vibrate', 'battery', 'open', 'notify', 'share', 'share-text', 'network', 'location', 'dialog'];
if (!COMMANDS.includes(cmd)) {
  console.error(`usage: mtty-api ${COMMANDS.join(' | ')}`);
  process.exit(2);
}
let text = rest.join(' ');
if (['clipboard-set', 'share-text'].includes(cmd) && !rest.length) text = readFileSync(0, 'utf8').replace(/\n$/, '');
if (['toast', 'open', 'notify', 'share', 'share-text'].includes(cmd) && !text) { console.error(`mtty-api: ${cmd} needs a text`); process.exit(2); }
// notify: the first word group is the title, the rest the text, one line each.
if (cmd === 'notify') text = [rest[0], rest.slice(1).join(' ')].join('\n');
// dialog: the kind and the options go as JSON.
if (cmd === 'dialog') {
  const args = [...rest];
  let kind = 'confirm', options = [];
  if (args[0] === '--text') { kind = 'text'; args.shift(); }
  else if (args[0] === '--choice') { kind = 'choice'; args.shift(); options = String(args.shift() || '').split(',').map(x => x.trim()).filter(Boolean); }
  const question = args.join(' ');
  if (!question) { console.error('mtty-api: dialog needs a question'); process.exit(2); }
  if (kind === 'choice' && (options.length < 1 || options.length > 3)) { console.error('mtty-api: --choice takes 1 to 3 options, split by commas'); process.exit(2); }
  text = JSON.stringify({ kind, question, options });
}
// share: the app reads the file from the Linux system, so it needs the full path.
if (cmd === 'share') text = resolve(text);

const r = await call(cmd, text, '');
if (!r.ok) { console.error(`mtty-api: ${r.error}`); process.exit(r.code || 1); }
if (r.text != null) process.stdout.write(r.text.endsWith('\n') ? r.text : `${r.text}\n`);
else if (r.data) console.log(JSON.stringify(r.data, null, 2));
process.exit(0);
}
