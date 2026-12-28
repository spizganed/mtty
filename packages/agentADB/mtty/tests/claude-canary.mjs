// Canary: runs a real Claude Code through mttyd and checks the paths that the app depends on.
// Run it after every update of Claude Code: node tests/claude-canary.mjs [path to the mttyd folder]
// It copies the login of ~/.claude-b (or $CLAUDE_CANARY_CREDENTIALS) into an isolated HOME and deletes it at the end.
// It uses the model Haiku: a few small requests.
import { copyFileSync, existsSync, mkdirSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { execSync } from 'node:child_process';
import { resolve } from 'node:path';
import { startMttyd } from '../lib/mttyd.mjs';

const dir = resolve(process.argv[2] || `${process.env.HOME}/projects/mtty/mtty/mttyd`);
const cred = process.env.CLAUDE_CANARY_CREDENTIALS || `${process.env.HOME}/.claude-b/.credentials.json`;
const pause = ms => new Promise(r => setTimeout(r, ms));
const results = [];
const check = (name, ok, detail = '') => { results.push(ok); console.log(`${ok ? 'ok  ' : 'FAIL'} ${name}${ok ? '' : `: ${detail}`}`); };

const a = await startMttyd({ dir });
// Ctrl-C skips the `finally` below: the copy of the login must not stay.
for (const sig of ['SIGINT', 'SIGTERM', 'SIGHUP']) process.once(sig, () => { rmSync(`${a.home}/.claude/.credentials.json`, { force: true }); a.stop().finally(() => process.exit(130)); });
async function until(fn, ms = 60000) {
  for (let t = 0; t < ms; t += 700) { await pause(700); const v = await fn(); if (v) return v; }
  return null;
}
try {
  if (!existsSync(cred)) throw new Error(`no login at ${cred}`);
  mkdirSync(`${a.home}/.claude`, { recursive: true });
  copyFileSync(cred, `${a.home}/.claude/.credentials.json`);
  if (existsSync(`${process.env.HOME}/.claude.json`)) copyFileSync(`${process.env.HOME}/.claude.json`, `${a.home}/.claude.json`);
  const cwd = `${a.home}/projects/t1`;
  mkdirSync(cwd, { recursive: true });
  await a.ask({ t: 'new', name: 't1', cwd, harness: 'claude', mode: 'manual', model: 'haiku' }, 'created', 120000);
  await pause(20000);

  // 1. The slash commands come from Claude Code itself.
  const cmds = await a.ask({ t: 'commands', session: 't1' }, 'commands', 90000).catch(() => null);
  check('the command list has compact and clear', !!cmds && ['compact', 'clear'].every(n => cmds.list.some(c => c.name === n)), JSON.stringify(cmds?.list?.length));

  // 2. Chat only: a headless window answers, asks and shows its state.
  await a.ask({ t: 'new', name: 't2', cwd, harness: 'claude', mode: 'manual', model: 'haiku', headless: true }, 'created', 60000);
  const hs = async () => (await a.ask({ t: 'list' }, 'sessions')).list.find(x => x.name === 't2');
  check('a headless window is flagged', !!(await until(async () => (await hs())?.headless, 15000)));
  a.send({ t: 'send', session: 't2', text: `Run this bash command and say done: echo headless > ${cwd}/headless.txt` });
  const hperm = await until(async () => { const p = (await hs())?.prompt; return p?.kind === 'permission' ? p : null; });
  check('headless permission card', !!hperm, JSON.stringify(hperm));
  a.send({ t: 'answer', session: 't2', index: 0 });
  check('headless command ran', !!(await until(() => existsSync(`${cwd}/headless.txt`), 20000)));
  check('headless turn ends', !!(await until(async () => (await hs())?.busy === false, 40000)));

  // 2b. A first message with a picture larger than the pipe buffer (64 KiB) goes in before Claude Code reads its input.
  // Bug of 2026-11-26: mttyd gave up after 2 s, Claude Code got a cut line and stopped.
  // A slow SessionStart hook (like the hooks of a real setup) makes Claude Code read its input late.
  writeFileSync(`${a.home}/.claude/settings.json`, JSON.stringify({ hooks: { SessionStart: [{ hooks: [{ type: 'command', command: 'sleep 6' }] }] } }));
  await a.ask({ t: 'new', name: 't3', cwd, harness: 'claude', mode: 'manual', model: 'haiku', headless: true }, 'created', 60000);
  const png = `${cwd}/noise.png`;
  execSync(`python3 -c "import os,zlib,struct
w=h=420
raw=b''.join(b'\\0'+bytes(v for _ in range(w) for v in (200+os.urandom(1)[0]%56,os.urandom(1)[0]%40,os.urandom(1)[0]%40)) for _ in range(h))
c=lambda t,d:struct.pack('>I',len(d))+t+d+struct.pack('>I',zlib.crc32(t+d))
open('${png}','wb').write(b'\\x89PNG\\r\\n\\x1a\\n'+c(b'IHDR',struct.pack('>IIBBBBB',w,h,8,2,0,0,0))+c(b'IDAT',zlib.compress(raw))+c(b'IEND',b''))"`);
  a.send({ t: 'send', session: 't3', text: 'Which colour fills this picture? Answer with one word.', files: [png] });
  const stream = () => { const f = readdirSync(`${a.home}/.cache/mtty/status`).find(n => n.startsWith('t3.') && n.endsWith('.json.stream')); return f ? readFileSync(`${a.home}/.cache/mtty/status/${f}`, 'utf8') : ''; };
  check('a first message with a large picture gets an answer', !!(await until(() => /"type":"result"/.test(stream()) && /red/i.test(stream()), 90000)), stream().slice(-300));

  // 2c. The phone tools reach mttyd over HTTP (no node process for each chat) and name the chat of the call.
  const t4 = await a.ask({ t: 'new', name: 't4', cwd, harness: 'claude', mode: 'bypassPermissions', model: 'haiku', headless: true }, 'created', 60000);
  const call = a.wait(m => m.t === 'api' && m.cmd === 'battery', 120000).catch(() => null);
  a.send({ t: 'send', session: t4.session, text: 'Call the tool mcp__mtty__device once with what: battery, then say done.' });
  const got = await call;
  check('a phone tool call of Claude Code reaches mttyd with its chat', got?.session === t4.session, JSON.stringify(got));
  if (got) a.send({ t: 'api', req: got.req, ok: true, text: '80%' });

  // 3. The report has the screen and the version.
  const rep = await a.ask({ t: 'report', session: 't1' }, 'reported', 20000);
  check('the report names the version', /version \d+\.\d+\.\d+/.test(readFileSync(rep.path, 'utf8')));
} catch (e) { check('the canary ran', false, e.message); } finally {
  await pause(2000); // Claude Code stops writing into the HOME
  await a.stop().catch(e => console.log(`cleanup: ${e.message}`));
}
const bad = results.filter(r => !r).length;
console.log(`${results.length - bad} of ${results.length} passed`);
process.exit(bad ? 1 : 0);
