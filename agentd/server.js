// agentd: runs agent harnesses in tmux and serves them to the app over a loopback WebSocket.
// Text frames are JSON messages. Binary frames are terminal bytes in both directions.
import { execFile, spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { appendFileSync, closeSync, copyFileSync, existsSync, lstatSync, mkdirSync, openSync, readdirSync, readFileSync, readSync, renameSync, rmSync, statSync, symlinkSync, watch, writeFileSync } from 'node:fs';
import { createServer } from 'node:net';
import { homedir, hostname } from 'node:os';
import { basename, dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createRequire } from 'node:module';
import { WebSocketServer } from 'ws';
import { startGoProxy } from './go-proxy.js';

const require = createRequire(import.meta.url);
const pty = require('node-pty');

const HOME = homedir();
const CONF = join(HOME, '.config', 'meowtty');
const PORT = Number(process.env.MEOWTTY_PORT || 8765);
const SOCK = process.env.MEOWTTY_SOCK || 'meowtty'; // own tmux server: `tmux -L meowtty attach` from a shell
const MAX_UPLOAD = 20 * 1024 * 1024;
const PROJECTS = join(HOME, 'projects');
const TRASH = join(HOME, '.local', 'share', 'meowtty', 'trash');

const MAX_FILE = 256 * 1024; // the Files viewer shows up to this much text

// Files screen: a folder listing (folders first) and a text file. A path starts at HOME unless it is absolute.
function listDir(path) {
  const dir = resolve(HOME, (path || '.').replace(/^~(?=\/|$)/, '.'));
  const entries = readdirSync(dir, { withFileTypes: true }).map(e => {
    let size = 0;
    try { size = statSync(join(dir, e.name)).size; } catch {} // a dangling link has no size
    return { name: e.name, dir: e.isDirectory() || (e.isSymbolicLink() && isDir(join(dir, e.name))), size };
  });
  entries.sort((a, b) => b.dir - a.dir || a.name.localeCompare(b.name));
  return { path: dir, parent: dir === '/' ? null : dirname(dir), entries };
}

function isDir(p) { try { return statSync(p).isDirectory(); } catch { return false; } }

function readTextFile(path) {
  const file = resolve(HOME, path);
  const size = statSync(file).size;
  const fd = openSync(file, 'r');
  const buf = Buffer.alloc(Math.min(size, MAX_FILE));
  try { readSync(fd, buf, 0, buf.length, 0); } finally { closeSync(fd); }
  if (buf.includes(0)) return { path: file, size, binary: true, text: '' };
  return { path: file, size, binary: false, truncated: size > MAX_FILE, text: buf.toString('utf8') };
}
const STATUS = join(HOME, '.cache', 'meowtty', 'status'); // status line JSON of each Claude Code window
const PROJECT_NAME = /^[\w][\w.-]{0,63}$/;
const REPO = /^[\w.-]+\/[\w.-]+$/;
const clients = new Set(); // reply functions of the open connections
const localStatsCache = new Map(); // model id -> {promptTps, genTps, rssMb, running}
const sessionReply = new Map(); // session name -> reply function of the attached connection

// Variables of the shell that started agentd. A window must start clean, as a new Termux session does:
// SSH_CONNECTION makes some rc files start a login menu, and CLAUDE* makes Claude Code think it is a child.
const STRIP_ENV = /^(SSH_\w+|CLAUDE\w*|CLAUDECODE|TMUX\w*)$/;
for (const k of Object.keys(process.env)) if (STRIP_ENV.test(k)) delete process.env[k];

const SHELLS = ['bash', 'fish', 'zsh', 'dash', 'sh'];

// A harness is a tmux window name and the command it runs. harness.json in CONF overrides these.
const PI_DIR = join(CONF, 'pi-agent'); // agent dir of the pi harness: its model config

const HARNESS = {
  claude: 'claude',
  opencodeGO: 'CLAUDE_CONFIG_DIR=$HOME/.claude-go claude', // Claude Code on OpenCode Go models
  openrouter: 'CLAUDE_CONFIG_DIR=$HOME/.claude-or claude', // Claude Code on OpenRouter models (its Anthropic-compatible API)
  shell: `PATH="$HOME/.local/share/meowtty/lfm3/node/bin:$HOME/.local/share/meowtty/pi/node_modules/.bin:$HOME/.opencode/bin:$HOME/.local/bin:$PATH" ${process.env.SHELL || 'bash'}`,
  ...readJson(join(CONF, 'harness.json')),
};

// A harness whose command runs Claude Code writes a transcript and a status line.
// What every agent must know about where it runs. Claude Code gets it in its system prompt; pi, OpenCode and Codex read it as AGENTS.md.
const ENV_NOTES = `You run inside MeowTTY, an Android app. The user is on their phone and reads your replies in a chat view on a small screen. They can also open your terminal.

Where you run
- You run on the phone of the user (Android, ARM64), in a Debian 13 userland under proot, inside the MeowTTY app. This is not a PC, a server or a cloud sandbox.
- You look like root, but you have no real root access. There is no systemd, no Docker and no kernel module. Programs built only for x86 do not run.
- Installed: git, gh, curl, node, npm, tmux and apt. Not installed: python3, a C compiler, make. Check with "command -v" first. "apt install" works for what you need.
- The projects are in ~/projects. Each session starts in one project folder: work there.
- The phone is the device under test too. If adb is installed, it sees this phone as emulator-5554. That is not an emulator: "adb install" installs on this phone and "adb shell" runs on it.
- File-heavy commands (git status in a big repo, find, a build) are slower here than on a PC. Prefer narrow paths.
- You have network access. Use the web_search and web_fetch tools (pi) or curl to reach the internet. Do not say that you are sandboxed or offline.

How the user sees you
- Your replies show as Markdown in the chat. Keep them short. Use fenced code blocks for code and commands. Avoid wide tables.
- To show an image file, put Markdown on its own line: ![short description](path). The path is absolute or relative to the working folder. PNG, JPEG, GIF and WebP work.
- The user may be away from the phone. Say what you did, and say what you need from them.
- If the user asks where you are or what you can do, answer from this text.

Other agents
- You can start other agents from the shell, for example "claude -p task", "pi -p task", "opencode run task" or "codex exec task", if that agent is installed and signed in. Use this to hand a part of the work to another model. Say in your reply what you started.
`;

// Added to the Claude Code system prompt.
const PROMPT = ENV_NOTES;

// The harness names in the order of the app's chips: the shell is last, a name from harness.json goes before it.
const HARNESS_ORDER = ['claude', 'opencode', 'opencodeGO', 'openrouter', 'pi', 'local', 'codex'];
const harnessList = () => Object.keys(HARNESS).sort((a, b) => {
  const rank = h => (h === 'shell' ? 99 : HARNESS_ORDER.includes(h) ? HARNESS_ORDER.indexOf(h) : 50);
  return rank(a) - rank(b);
});

const isPi = harness => /pi-coding-agent/.test(HARNESS[harness] || '');
const isClaude = harness => /\bclaude\b/.test(HARNESS[harness] || '');

// OpenCode keeps its sessions in SQLite. `opencode session export <id>` gives a JSON document we can turn into chat items.
const OC_TOOL_NAMES = { write: 'Write', bash: 'Bash', read: 'Read', edit: 'Edit', glob: 'Glob', grep: 'Grep', webfetch: 'WebFetch', websearch: 'WebSearch' };
function opencodeItems(data) {
  const items = [];
  for (const m of data.messages || []) {
    if (m.type === 'user') {
      if (m.text) items.push({ id: m.id, kind: 'user', text: String(m.text).replace(/^"|"$/g, ''), ts: m.time?.created });
    } else if (m.type === 'assistant') {
      for (const c of m.content || []) {
        if (c.type === 'text' && c.text?.trim()) items.push({ id: c.id || m.id, kind: 'text', text: c.text, ts: m.time?.created });
        else if (c.type === 'tool') {
          const input = c.state?.input || {};
          const fields = Object.fromEntries(Object.entries(input).map(([k, v]) => [k, typeof v === 'string' ? cut(v) : JSON.stringify(v)]));
          const name = OC_TOOL_NAMES[String(c.name || '').toLowerCase()] || (String(c.name || '').charAt(0).toUpperCase() + String(c.name || '').slice(1));
          items.push({ id: c.id, kind: 'tool', name, input: fields, ts: c.time?.created || m.time?.created });
          const resultText = (c.state?.content || []).map(x => x.text).filter(Boolean).join('\n');
          if (resultText) items.push({ id: `${c.id}.result`, kind: 'result', tool: c.id, error: c.state?.status !== 'completed', text: cut(resultText), images: [], ts: c.time?.completed || m.time?.completed });
        }
      }
    }
  }
  return items;
}

// agentd starts with a short PATH: OpenCode installs into ~/.opencode/bin.
const ocEnv = () => ({ ...process.env, PATH: `${HOME}/.opencode/bin:${process.env.PATH}` });
const ocState = new Map();
const ocResume = new Map(); // session.opencode -> the OpenCode chat id that the window resumed
const cxResume = new Map(); // session -> the Codex chat id that the window resumed
/** The model pill of an OpenCode window: the model OpenCode reports, or the one picked in the app until OpenCode reports another. */
/** The model that the prompt footer shows ("Build · GPT-6 Luna OpenCode Go"), for a window that has no message yet. */
function ocFooterModel(text) {
  const line = text.split('\n').find(l => /^\s*┃\s+(?:Build|Plan)\s+·\s+/.test(l));
  if (!line) return null;
  let name = line.replace(/^\s*┃\s+(?:Build|Plan)\s+·\s+/, '').trim();
  // With an effort set the footer reads "Claude Haiku 5.5 · high".
  let effort = null;
  const v = name.match(/\s+·\s+(none|low|medium|high|xhigh|max)$/);
  if (v) { effort = v[1]; name = name.slice(0, -v[0].length).trim(); }
  let label = null;
  for (const l of Object.values(OC_PROVIDER_LABEL).sort((a, b) => b.length - a.length)) {
    if (name.endsWith(` ${l}`)) { label = l; name = name.slice(0, -l.length - 1).trim(); break; }
  }
  const entry = [...ocModelNames].find(([id, n]) => n === name && (!label || OC_PROVIDER_LABEL[id.split('/')[0]] === label));
  return { modelId: entry?.[0] || null, model: name, effort };
}

function ocUsage(send, st, session, mdl, foot, info) {
  const c = ocChosen.get(session);
  const reported = mdl?.id ? JSON.stringify([mdl.providerID, mdl.id, mdl.variant]) : '';
  if (c) {
    c.base ??= reported;
    if (reported !== c.base) ocChosen.delete(session); // a new message used another model
  }
  const own = ocChosen.get(session);
  const id = own?.modelId || (mdl?.id ? `${mdl.providerID}/${mdl.id}` : foot?.modelId || null);
  const name = own?.model || (id && ocModelNames.get(id)) || (id && id.split('/').slice(1).join('/')) || foot?.model;
  if (!name) return;
  const t = info?.tokens;
  const usage = {
    // The cost is what OpenCode reports for the chat: 0 on a plan (OpenCode Go), dollars on a pay-as-you-go provider.
    cost: typeof info?.cost === 'number' ? info.cost : null,
    tokens: t ? (t.input || 0) + (t.output || 0) + (t.reasoning || 0) + (t.cache?.read || 0) + (t.cache?.write || 0) : null,
    fiveHour: null, sevenDay: null, context: null, modelId: id, model: name,
    effort: own ? own.effort : (mdl?.variant && mdl.variant !== 'default' ? mdl.variant : (mdl?.id ? null : foot?.effort || null)),
  };
  // Each connection (the app, a bubble) keeps its own last sent usage: the chat state of a session is shared, the connections are not.
  const sig = JSON.stringify(usage);
  const sent = st.sent ??= new WeakMap();
  if (sig !== sent.get(send)) { sent.set(send, sig); send({ t: 'usage', usage }); }
}

async function opencodeRead(send, session, cwd) {
  const key = `${session}.opencode`;
  let st = ocState.get(key);
  if (!st) { st = { inProgress: false, last: 0, sessionId: null }; ocState.set(key, st); }
  if (st.inProgress) return;
  if (Date.now() - st.last < 2000) return;
  st.inProgress = true;
  st.last = Date.now();
  try {
    if (!st.sessionId && ocResume.has(key)) st.sessionId = ocResume.get(key);
    if (!st.sessionId) {
      // Only a chat that began after this window did: an older chat of the folder is not this window's.
      try {
        const out = await run('opencode', ['session', 'list', '--format', 'json'], { cwd, env: ocEnv() });
        const since = (createdAt.get(session) || 0) - 5000;
        st.sessionId = JSON.parse(out).filter(x => x.created >= since && (!cwd || x.directory === cwd))
          .sort((x, y) => y.updated - x.updated)[0]?.id || null;
      } catch {
        const out = await run('opencode', ['session', 'list'], { cwd, env: ocEnv() });
        st.sessionId = (out || '').match(/\bses_[A-Za-z0-9]+/)?.[0] || null;
      }
    }
    if (!st.sessionId) { send({ t: 'chat', reset: true, items: [], available: true }); ocUsage(send, st, session, null, ocFooterModel(await screen(session))); return; }
    const out = await run('opencode', ['session', 'export', st.sessionId], { cwd, env: ocEnv() });
    const data = JSON.parse(out);
    const items = opencodeItems(data);
    send({ t: 'chat', reset: true, items: items.slice(-MAX_HISTORY), available: true });
    ocUsage(send, st, session, data.info?.model, undefined, data.info);
  } catch (e) {
    if (st.error !== e.message) { st.error = e.message; try { appendFileSync(join(CONF, 'errors.log'), `${new Date().toISOString()} opencode chat read failed for ${session}: ${e.message}\n`); } catch {} }
    st.sessionId = null;
  } finally {
    st.inProgress = false;
  }
}

// Claude Code gets one more status line command: it saves the status JSON for agentd, then runs the user's own command.
// The settings go in a file: Termux `grun` splits arguments at spaces, so inline JSON breaks.
const PERMISSION_MODES = ['manual', 'acceptEdits', 'plan', 'auto', 'bypassPermissions'];

// `mode` is the permission mode for the new window. `bypass` puts bypass permissions in the Shift+Tab cycle.
// The installed shells, for the shell choice in the app.
async function shells() {
  const found = await Promise.all(SHELLS.map(s => run('sh', ['-c', `command -v ${s}`]).then(() => s, () => null)));
  return found.filter(Boolean);
}

// When the agent ends, the window becomes a shell: the user can work in the userland by hand, and the terminal does not show [exited].
const withShell = (harness, cmd) => (harness === 'shell' ? cmd : `${cmd}; exec "\${SHELL:-bash}"`);

// `shell` picks the program of the shell harness; it must be one of SHELLS.
function harnessCommand(harness, { mode, bypass, shell, model, effort, resume } = {}) {
  const cmd = HARNESS[harness];
  if (harness === 'shell' && shell) {
    if (!SHELLS.includes(shell)) throw new Error(`unknown shell: ${shell}`);
    return shell;
  }
  if (harness === 'opencode') return opencodeCommand(model, effort, resume);
  if (harness === 'codex') return codexCommand(model, effort, mode, resume);
  if (resume && harness !== 'pi' && !isClaude(harness)) throw new Error('This harness cannot resume a chat yet');
  if (harness === 'local' && model) return localCommand(model);
  if (harness === 'pi' && (model || resume)) return piCommand(model, effort, !!resume);
  if (!isClaude(harness)) return cmd;
  // Claude Code refuses bypass permissions as root, and proot makes agentd root in the userland. IS_SANDBOX=1 tells it the root user is a sandbox.
  const sandbox = process.getuid?.() === 0 && (mode === 'bypassPermissions' || bypass) ? 'IS_SANDBOX=1 ' : '';
  if (mode && !PERMISSION_MODES.includes(mode)) throw new Error(`unknown permission mode: ${mode}`);
  if (model && !/^[\w./:-]{1,100}$/.test(model)) throw new Error('bad model name');
  if (effort && !EFFORTS.includes(effort)) throw new Error(`unknown effort: ${effort}`);
  if (resume && !/^[\w-]{8,64}$/.test(resume)) throw new Error('bad session id');
  const flags = [
    mode ? `--permission-mode ${mode}` : '', bypass ? '--allow-dangerously-skip-permissions' : '',
    model ? `--model ${model}` : '', effort ? `--effort ${effort}` : '',
    resume ? `--resume ${resume}` : '',
  ].filter(Boolean).join(' ');
  // A model that Claude Code does not know is taken for a 200K window. The real window goes in an env var.
  const window = harness === 'opencodeGO' && model ? goCache.list?.find(m => m.id === model && m.provider === 'opencode-go')?.context : null;
  const ctxEnv = window ? `CLAUDE_CODE_MAX_CONTEXT_TOKENS=${window} ` : '';
  if (harness !== 'claude') shareClaudeConfig(harness);
  const own = readJson(join(HOME, '.claude', 'settings.json')).statusLine?.command;
  const statusLine = { type: 'command', command: own ? `tee "$MEOWTTY_STATUS" | ${own}` : 'cat > "$MEOWTTY_STATUS"' };
  const file = join(CONF, 'claude-settings.json');
  mkdirSync(CONF, { recursive: true });
  // The Stop hook marks each finished turn, also one too short for the 1.5 s screen check to see.
  const hooks = { Stop: [{ hooks: [{ type: 'command', command: 'echo stop >> "$MEOWTTY_STATUS.events"' }] }] };
  writeFileSync(file, JSON.stringify({ statusLine, hooks }));
  const prompt = join(CONF, 'claude-prompt.md');
  writeFileSync(prompt, PROMPT);
  return `${sandbox}${ctxEnv}${cmd} --settings ${file} --append-system-prompt-file ${prompt}${flags ? ' ' + flags : ''}`;
}

const statusFile = (session, harness) => join(STATUS, `${session}.${harness}.json`);

// A new window starts with an empty status file: no old transcript, and the reader waits for the new one.
// pi sessions that a new window would delete are kept here, so History can resume them.
const PI_HISTORY = join(HOME, '.local', 'share', 'meowtty', 'pi-history');
const piFiles = dir => {
  const out = [];
  const walk = (d, depth) => {
    for (const f of safeList(d)) {
      const path = join(d, f);
      let st;
      try { st = statSync(path); } catch { continue; }
      if (st.isDirectory() && depth < 2) walk(path, depth + 1);
      else if (f.endsWith('.jsonl')) out.push(path);
    }
  };
  walk(dir, 0);
  return out;
};

// restore: the name of a kept pi session file. It goes into the new window's session folder.
function freshStatus(session, harness, restore) {
  mkdirSync(STATUS, { recursive: true });
  const f = statusFile(session, harness);
  writeFileSync(f, '{}');
  const files = piFiles(`${f}.pi`);
  if (files.length) {
    mkdirSync(PI_HISTORY, { recursive: true });
    for (const file of files) copyFileSync(file, join(PI_HISTORY, basename(file)));
  }
  rmSync(`${f}.pi`, { recursive: true, force: true });
  if (restore) {
    if (!/^[\w.-]+\.jsonl$/.test(restore)) throw new Error('bad session file');
    mkdirSync(`${f}.pi`, { recursive: true });
    copyFileSync(join(PI_HISTORY, restore), join(`${f}.pi`, restore));
  }
  piUsage.delete(`${f}.pisock`);
  return `MEOWTTY_STATUS=${f}`;
}

function readJson(path) {
  try { return JSON.parse(readFileSync(path, 'utf8')); } catch { return {}; }
}

function token() {
  const path = join(CONF, 'token');
  if (existsSync(path)) return readFileSync(path, 'utf8').trim();
  mkdirSync(CONF, { recursive: true });
  const t = randomBytes(24).toString('hex');
  writeFileSync(path, t + '\n', { mode: 0o600 });
  return t;
}

function tmux(...args) {
  return new Promise((resolve, reject) => {
    execFile('tmux', ['-L', SOCK, ...args], (err, out, errOut) =>
      err ? reject(new Error(errOut.trim() || err.message)) : resolve(out));
  });
}

function tmuxInput(input, ...args) {
  return new Promise((resolve, reject) => {
    const p = execFile('tmux', ['-L', SOCK, ...args], (err, _o, errOut) =>
      err ? reject(new Error(errOut.trim() || err.message)) : resolve());
    p.stdin.end(input);
  });
}

// While Claude Code works, its screen has a spinner line such as "✢ Thinking… (4s · ↓ 253 tokens".
// The title is no signal: it keeps ✳ while busy.
const SPINNER = /⠋|⠙|⠹|⠸|⠼|⠴|⠦|⠧|⠇|⠏|Working\.\.\.|Working \(\d+[ms]/u;

// The permission mode line at the foot of the Claude Code screen, such as "⏵⏵ auto mode on".
const MODES = { 'manual mode': 'manual', 'accept edits': 'acceptEdits', 'plan mode': 'plan', 'auto mode': 'auto', 'bypass permissions': 'bypassPermissions' };
const MODE_LINE = /(?:⏵⏵|⏸)\s+(manual mode|accept edits|plan mode|auto mode|bypass permissions) on/;
// Claude Code: "Enter to confirm". Codex: "Press enter to confirm or esc to cancel" and "Press esc to go back".
const PROMPT_FOOT = /enter to confirm|esc to cancel|esc to go back/i;
// The selected option: Claude Code marks it with ❯, Codex with › (and > on its sign-in menu).
const SELECTOR = '[❯›>]';

// Logo art and the banner on the screen: block characters, or lines of only dots and stars.
const ART = /[█▓▒░▀▄▌▐▖▗▘▝▚▞▙▛▜▟▮■▪]|^[\s.*·•]+$|^[.*·•\s]{3,}[^\w]*$|^Welcome to Claude Code/;

const indent = line => line.search(/\S/);

/**
 * A Claude Code choice on the screen: a permission, the folder trust, a question from the agent.
 * The options are the lines at one indent around the "❯" line, above a foot line such as "Esc to cancel".
 * Returns { question, detail, options, selected } or null.
 */
/** Joins the lines that the screen width cut: a line near the longest length goes on in the next one. */
function joinWrapped(list, width) {
  const out = [];
  list.forEach((l, i) => (i && list[i - 1].length >= width - 14 ? (out[out.length - 1] += ' ' + l) : out.push(l)));
  return out;
}

function parsePrompt(text) {
  const lines = text.split('\n').map(l => l.trimEnd());
  let foot = -1;
  for (let i = lines.length - 1; i >= 0 && foot < 0; i--) if (PROMPT_FOOT.test(lines[i])) foot = i;
  if (foot < 0) {
    // Some menus (the login and theme choices) have no foot line: a "❯ 1." or "❯ ✔" option marks them.
    let end = lines.length;
    while (end > 0 && !lines[end - 1].trim()) end--;
    for (let i = end - 1; i >= Math.max(0, end - 40); i--) if (new RegExp(`^\\s*${SELECTOR}\\s+(?:\\d+\\.|[✔✓])\\s+\\S`).test(lines[i])) { foot = end; break; }
    // A screen that waits for Enter (login done, security notes) gets one Continue button.
    const c = lines.findLastIndex(l => /Press Enter to continue/i.test(l));
    if (foot < 0 && c >= 0 && c >= end - 3) return continuePrompt(lines, c);
  }
  if (foot < 0) return null;
  let sel = -1;
  for (let i = foot - 1; i >= Math.max(0, foot - 40) && sel < 0; i--) if (new RegExp(`^\\s*${SELECTOR}\\s+\\S`).test(lines[i])) sel = i;
  if (sel < 0) return null;
  const mark = lines[sel].match(/[❯›>]\s*(?:[✔✓]\s*)?/);
  const col = lines[sel].search(/[❯›>]/) + mark[0].length;
  const isOption = l => l.trim() && (indent(l) === col || (/^\s*[❯›✔✓]/.test(l) && l.search(/[❯›✔✓]/) < col));
  // The first option above the selected line, then every option and its wrapped lines down to the foot.
  // Codex lines of text sit at the option indent: there only the numbered lines are options, and deeper lines continue them.
  const numbered = !lines[sel].includes('❯') && /^\s*[›>]\s*\d+\.\s/.test(lines[sel]);
  const isNumbered = l => /^\s*(?:[›>]\s*)?\d+\.\s/.test(l);
  const optionLine = l => (numbered ? isNumbered(l) : isOption(l));
  let top = sel;
  for (let i = sel - 1; i >= 0; i--) {
    if (optionLine(lines[i])) top = i;
    else if (numbered ? false : (!lines[i].trim() || indent(lines[i]) < col)) break;
  }
  const options = [];
  let selected = 0;
  for (let i = top; i < foot; i++) {
    const l = lines[i];
    if (!l.trim()) continue;
    if (optionLine(l)) {
      if (i === sel) selected = options.length;
      options.push(l.replace(/^\s*(?:[❯›>]\s*)?(?:[✔✓]\s*)?/, '').replace(/^\d+\.\s+/, '').replace(/\s+\([a-z]+\)$/, ''));
    } else if (numbered) {
      continue; // the description under a Codex option: the pane wraps it without the indent, so it is not kept
    } else if (indent(l) > col && options.length) {
      options[options.length - 1] += ' ' + l.trim();
    } else break;
  }
  // The question is the text line above the options; the detail is the text above it, up to a rule line.
  const above = [];
  for (let i = top - 1; i >= 0 && above.length < 12; i--) {
    const l = lines[i].trim().replace(/^│\s*|\s*│$/g, '');
    if (/^─{8,}/.test(l)) break;
    if (l && !/^╌{8,}/.test(l) && !ART.test(l)) above.unshift(l);
  }
  if (!options.length) return null;
  const para = joinWrapped(above, Math.max(0, ...lines.map(l => l.length)));
  const q = para.findLastIndex(l => /[?:]$/.test(l) || /^(Choose|Select|Pick)\b/.test(l));
  const question = q >= 0 ? para.splice(q, 1)[0] : '';
  return { question, detail: para.slice(-6).join('\n'), options, selected };
}

/** A screen that waits for Enter ("Press Enter to continue"): the text above it, and one Continue button. */
function continuePrompt(lines, c) {
  const own = lines[c].replace(/\s*Press Enter to continue.*$/i, '').trim();
  const raw = [];
  for (let i = c - 1; i >= 0 && raw.length < 24; i--) {
    const l = lines[i].trim();
    if (ART.test(l)) break;
    if (l) raw.unshift(l);
  }
  const text = joinWrapped(raw, Math.max(0, ...lines.map(l => l.length)));
  const head = own ? -1 : text.findIndex(l => /:$/.test(l));
  const question = own || (head >= 0 ? text[head] : '');
  const detail = (head >= 0 ? text.slice(head + 1) : text).join('\n');
  return { question, detail, options: ['Continue'], selected: 0 };
}

async function screen(session) {
  try { return await tmux('capture-pane', '-p', '-t', session); } catch { return ''; }
}

/**
 * The "What's new in 2.x" dialog that OpenCode 2 shows after an update. It covers the prompt until Esc: one Close button.
 * Returns a prompt with `escape: true` (the answer sends Esc, not Enter), or null.
 */
function opencodeNews(text) {
  const lines = text.split('\n');
  // A narrow window wraps the title: "esc" can sit on the next line.
  const i = lines.findIndex((l, k) => /What's new in [\d.]+(?:\s+esc)?\s*$/.test(l) && (/\sesc\s*$/.test(l) || lines[k + 1]?.trim() === 'esc'));
  if (i < 0) return null;
  const detail = [];
  for (let j = i + 1; j < lines.length && detail.length < 10; j++) {
    if (lines[j].includes('┃')) break; // the prompt box starts under the dialog text
    const t = lines[j].trim();
    if (t && t !== 'esc') detail.push(t);
  }
  return { question: lines[i].replace(/\s+esc\s*$/, '').trim(), detail: detail.join('\n'), options: ['Close'], selected: 0, escape: true };
}

// The Codex screen of an empty chat is a picture of dots, braille characters like a spinner. Codex says "Working (3s" while it works.
const CODEX_WORKING = /Working\.\.\.|Working \(\d+[ms]/;

function screenState(text, window) {
  const mode = text.match(MODE_LINE)?.[1];
  return { busy: (window === 'codex' ? CODEX_WORKING : SPINNER).test(text), prompt: parsePrompt(text) || opencodeNews(text), mode: mode ? MODES[mode] : null };
}

const FMT = '#{session_name}\t#{session_path}\t#{window_name}\t#{pane_title}\t#{session_attached}\t#{session_created}';
// When each window began, in ms: the Codex reader skips the rollouts of earlier windows.
const createdAt = new Map();

/**
 * The Claude Code sign-in: the OAuth link and, once it waits for it, the code prompt. The link is long and the
 * screen wraps it, so the joined capture (-J) gives it whole. Returns { url, code } or null.
 */
async function loginState(name, text) {
  if (/Finish signing in via your browser|Paste or type your API key/.test(text)) return codexLogin(name, text);
  if (!/Paste code here|Browser didn't open/.test(text)) return null;
  let joined = '';
  try { joined = await tmux('capture-pane', '-p', '-J', '-t', name); } catch { return null; }
  const url = loginUrl(joined);
  return url ? { url, code: /Paste code here/.test(joined) } : null;
}

/**
 * The Codex sign-in: the ChatGPT link, the device code page with its one-time code, or the API key box.
 * The ChatGPT page sends the browser back to 127.0.0.1 on this phone, so the sign-in ends by itself.
 */
async function codexLogin(name, text) {
  const title = 'Sign in to Codex';
  if (/Paste or type your API key/.test(text)) return { title, back: true, key: true, hint: 'Paste an OpenAI API key. Codex bills the usage to your API account.' };
  let joined = '';
  try { joined = await tmux('capture-pane', '-p', '-J', '-t', name); } catch { return null; }
  const device = joined.match(/https:\/\/auth\.openai\.com\/codex\/device/);
  if (device) {
    const code = joined.match(/^\s*([A-Z0-9]{4}-[A-Z0-9]{4,5})\s*$/m)?.[1];
    return { title, back: true, url: device[0], shown: code, hint: 'Open the page, sign in, then enter this code. It expires in 15 minutes.' };
  }
  const url = joined.match(/https:\/\/auth\.openai\.com\/oauth\/authorize\S*/)?.[0];
  return url ? { title, back: true, url, hint: 'Open the page and sign in. Codex finishes the sign-in by itself.' } : null;
}

/** The OAuth link. Claude Code wraps it with real line breaks: join the lines that follow, up to a blank line or text. */
function loginUrl(text) {
  const lines = text.split('\n');
  const i = lines.findIndex(l => /https:\/\/\S*oauth\/authorize/.test(l));
  if (i < 0) return null;
  let url = lines[i].trim().match(/https:\/\/\S*/)[0];
  for (let j = i + 1; j < lines.length; j++) {
    const t = lines[j].trim();
    if (!t || /\s/.test(t)) break;
    url += t;
  }
  return url;
}

// OpenCode accounts: `opencode auth login [target]` runs in a hidden window, and its prompts (made with clack) become cards in the app.
// A window whose name starts with "_" is not a session: sessions() skips it.
const OC_AUTH = '_ocauth';
const OC_PATH = 'export PATH="$HOME/.opencode/bin:$PATH"';

/** Starts `opencode auth <action> [target]` in the hidden window. */
async function ocAuthStart(action, target) {
  if (!['login', 'logout'].includes(action)) throw new Error('bad action');
  if (target && !/^[\w .+\-/:()]{1,80}$/.test(target)) throw new Error('bad target');
  await tmux('kill-session', '-t', OC_AUTH).catch(() => {});
  const cmd = `${OC_PATH}; opencode auth ${action}${target ? ` "${target}"` : ''}; echo "[exit $?]"; sleep 60`;
  await tmux('new-session', '-d', '-s', OC_AUTH, '-n', 'ocauth', '-x', '100', '-y', '40', '-c', HOME, 'sh', '-c', cmd);
}

/**
 * The state of the hidden window as one card: a choice, a text box (secret for a key), a link with a code, a result.
 * The joined capture (-J) gives a long link whole.
 */
function ocAuthState(text) {
  const lines = text.split('\n').map(l => l.replace(/\s+$/, ''));
  const exit = lines.findLast(l => /^\[exit \d+\]$/.test(l));
  const failure = lines.findLast(l => /^■\s+/.test(l));
  if (exit) {
    const ok = exit === '[exit 0]' && !failure;
    return { kind: ok ? 'done' : 'error', text: ok ? 'Connected' : (failure || 'The sign-in did not finish').replace(/^■\s+/, '') };
  }
  const q = lines.findLastIndex(l => /^◆\s+/.test(l));
  if (q >= 0) {
    const title = lines[q].replace(/^◆\s+/, '');
    const options = [];
    let selected = 0;
    for (const l of lines.slice(q + 1)) {
      const m = l.match(/^│\s+([●○◻◼])\s+(.*)$/);
      if (!m) continue;
      if (m[1] === '●' || m[1] === '◼') selected = options.length;
      options.push(m[2].trim());
    }
    if (options.length) return { kind: 'choice', title, options, selected };
    return { kind: 'text', title, secret: /key|token|secret|password/i.test(title) };
  }
  const url = lines.map(l => l.match(/https?:\/\/\S+/)?.[0]).find(Boolean);
  if (url) {
    const code = text.match(/Enter code:\s*([A-Z0-9-]{4,})/)?.[1];
    const hint = lines.find(l => /Complete authorization|Waiting for authorization/.test(l))?.replace(/^[●◇]\s+/, '');
    return { kind: 'link', url, code, hint: hint || null };
  }
  return { kind: 'wait' };
}

async function ocAuthRead() {
  let text = '';
  try { text = await tmux('capture-pane', '-p', '-J', '-t', OC_AUTH); } catch { return { kind: 'none' }; }
  return ocAuthState(text);
}

async function sessions() {
  let out;
  try { out = await tmux('list-sessions', '-F', FMT); } catch { return []; } // no server yet
  return Promise.all(out.trim().split('\n').filter(l => l && !l.startsWith(OC_AUTH)).map(async line => {
    const [name, path, window, title, attached, created] = line.split('\t');
    createdAt.set(name, Number(created) * 1000);
    const text = await screen(name);
    const sf = statusFile(name, window);
    let ready = true;
    if (window === 'pi' || window === 'local') ready = piConns.has(`${sf}.pisock`);
    else ready = true;
    // A shell sets the pane title to the host name: that says nothing, so the app shows the session name instead.
    return { name, path, window, title: title === hostname() || title === 'localhost' ? '' : title, ...screenState(text, window), ready, login: await loginState(name, text), attached: attached !== '0' };
  }));
}

async function setup() {
  // The options apply to the whole tmux server; start it with a session that ends at once.
  await tmux('start-server', ';', 'set', '-g', 'status', 'off', ';', 'set', '-g', 'escape-time', '0', ';',
    'set', '-g', 'history-limit', '50000', ';', 'set', '-g', 'mouse', 'on', ';',
    'set', '-g', 'default-terminal', 'tmux-256color', ';', 'set', '-g', 'focus-events', 'on', ';', 'set', '-g', 'extended-keys', 'on', ';', 'set', '-g', 'extended-keys-format', 'csi-u', ';', 'set', '-g', 'exit-empty', 'off').catch(() => {});
  // A tmux server from an older agentd can still hold the variables of an SSH login.
  const env = await tmux('show-environment', '-g').catch(() => '');
  for (const line of env.split('\n')) {
    const k = line.replace(/^-/, '').split('=')[0];
    if (STRIP_ENV.test(k)) await tmux('set-environment', '-g', '-u', k).catch(() => {});
  }
}

async function newSession({ name, cwd, harness = 'claude', mode, bypass, shell, model, effort, resume }) {
  const cmd = HARNESS[harness];
  if (!cmd) throw new Error(`unknown harness: ${harness}`);
  const dir = cwd || HOME;
  const id = (name || basename(dir) || 'home').replace(/[^\w-]/g, '-');
  const command = withShell(harness, harnessCommand(harness, { mode, bypass, shell, model, effort, resume }));
  const restore = harness === 'pi' ? resume : undefined;
  // The chat reader of a resumed window follows the chat that was resumed, not a newer one of the folder.
  if (harness === 'codex') { if (resume) cxResume.set(id, resume); else cxResume.delete(id); }
  if (harness === 'opencode') { if (resume) ocResume.set(`${id}.opencode`, resume); else ocResume.delete(`${id}.opencode`); }
  if (resume) {
    // The project may have a session already: the resumed chat gets a window in it.
    const have = await tmux('has-session', '-t', id).then(() => true, () => false);
    if (have) {
      const names = (await tmux('list-windows', '-t', id, '-F', '#{window_name}')).split('\n');
      if (names.includes(harness)) throw new Error(`This project has a ${harness} window open. Close it first.`);
      await tmux('new-window', '-t', id, '-c', dir, '-n', harness, '-e', freshStatus(id, harness, restore), command);
      return id;
    }
  }
  await tmux('new-session', '-d', '-s', id, '-c', dir, '-n', harness, '-e', freshStatus(id, harness, restore), command);
  return id;
}

// The first lines of a chat file hold its folder and its first message. Returns null when it has neither.
function chatHead(file, firstText, bytes = 65536) {
  let cwd = null, title = null, local = false;
  try {
    const fd = openSync(file, 'r');
    const buf = Buffer.alloc(bytes);
    const n = readSync(fd, buf, 0, buf.length, 0);
    closeSync(fd);
    for (const line of buf.toString('utf8', 0, n).split('\n')) {
      let e;
      try { e = JSON.parse(line); } catch { continue; }
      if (!cwd && (e.cwd || e.payload?.cwd)) cwd = e.cwd || e.payload.cwd;
      if (e.type === 'model_change' && /^local/.test(e.provider || '')) local = true;
      if (!title) {
        const text = firstText(e);
        if (text?.trim()) title = text.trim().replace(/\s+/g, ' ').slice(0, 120);
      }
      if (cwd && title) break;
    }
  } catch {}
  return title && cwd && !local ? { cwd, title } : null;
}

// A message can hold system reminders (the instructions and the memory of the project) around what the user typed. They are not the title.
const withoutReminders = text => text.replace(/<system-reminder>[\s\S]*?<\/system-reminder>/g, '').trim();
const claudeText = e => {
  if (e.type !== 'user' || e.isSidechain || e.isMeta) return null;
  const c = e.message?.content;
  return userText(withoutReminders(typeof c === 'string' ? c : (c || []).filter(x => x.type === 'text').map(x => x.text).join('\n')));
};
const codexText = e => {
  const p = e.type === 'response_item' ? e.payload : null;
  if (p?.type !== 'message' || p.role !== 'user') return null;
  const text = (p.content || []).map(c => c.text || '').join('\n').trim();
  return CODEX_HIDDEN.test(text) ? null : text;
};
const piText = e => {
  const m = e.type === 'message' ? e.message : null;
  if (m?.role !== 'user') return null;
  return typeof m.content === 'string' ? m.content : (m.content || []).filter(x => x.type === 'text').map(x => x.text).join('\n');
};

// The chats of this machine, newest first. Claude Code keeps them by config folder, pi in the kept session files.
function chatHistory(limit = 60) {
  const found = [];
  for (const [harness, base] of [['claude', '.claude'], ['opencodeGO', '.claude-go'], ['openrouter', '.claude-or']]) {
    const root = join(HOME, base, 'projects');
    for (const d of safeList(root)) {
      for (const f of safeList(join(root, d)).filter(f => f.endsWith('.jsonl'))) {
        const file = join(root, d, f);
        try { found.push({ file, harness, id: f.slice(0, -6), modified: statSync(file).mtimeMs, text: claudeText, bytes: 400_000 }); } catch {} // a chat that began with the reminders and a long paste has its first message late
      }
    }
  }
  const kept = new Map(); // a file name once: the live copy and the kept copy are the same chat
  for (const dir of [PI_HISTORY, ...safeList(STATUS).filter(f => f.endsWith('.pi')).map(f => join(STATUS, f))]) {
    for (const file of piFiles(dir)) {
      let modified;
      try { modified = statSync(file).mtimeMs; } catch { continue; }
      const old = kept.get(basename(file));
      if (!old || modified > old.modified) kept.set(basename(file), { file, harness: 'pi', id: basename(file), modified, text: piText });
    }
  }
  found.push(...kept.values());
  // Codex keeps one rollout file for each chat: sessions/Y/M/D/rollout-<time>-<id>.jsonl.
  const walk = (d, depth) => {
    for (const f of safeList(d)) {
      const path = join(d, f);
      let st;
      try { st = statSync(path); } catch { continue; }
      if (st.isDirectory() && depth < 3) walk(path, depth + 1);
      else {
        const id = f.match(/^rollout-.*?([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\.jsonl$/)?.[1];
        if (id) found.push({ file: path, harness: 'codex', id, modified: st.mtimeMs, text: codexText, bytes: 400_000 }); // the first message sits after about 85 KB of instructions
      }
    }
  };
  walk(join(HOME, '.codex', 'sessions'), 0);
  found.sort((a, b) => b.modified - a.modified);
  const list = [];
  for (const h of found) {
    if (list.length >= limit) break;
    const head = chatHead(h.file, h.text, h.bytes);
    if (head) list.push({ id: h.id, harness: h.harness, ...head, modified: h.modified });
  }
  return list;
}

// OpenCode keeps its chats in its own store: `opencode session list` names them.
async function withOpenCodeChats(list, limit = 60) {
  try {
    const out = await run('opencode', ['session', 'list', '--format', 'json'], { env: ocEnv() });
    const chats = JSON.parse(out).filter(x => /^ses_[A-Za-z0-9]+$/.test(x.id || '') && x.directory && x.title)
      .map(x => ({ id: x.id, harness: 'opencode', cwd: x.directory, title: String(x.title).replace(/\s+/g, ' ').slice(0, 120), modified: x.updated || x.created || 0 }));
    return [...list, ...chats].sort((a, b) => b.modified - a.modified).slice(0, limit);
  } catch { return list; }
}

async function selectWindow(session, harness, opts) {
  const names = (await tmux('list-windows', '-t', session, '-F', '#{window_name}')).split('\n');
  if (!names.includes(harness)) {
    if (!HARNESS[harness]) throw new Error(`unknown harness: ${harness}`);
    const dir = (await tmux('display', '-p', '-t', session, '#{session_path}')).trim();
    await tmux('new-window', '-t', session, '-c', dir, '-n', harness, '-e', freshStatus(session, harness), withShell(harness, harnessCommand(harness, opts)));
  }
  await tmux('select-window', '-t', `${session}:${harness}`);
}

// Bracketed paste (-p): many lines arrive as one paste, then Enter sends them.
async function send(session, text) {
  await tmuxInput(text, 'load-buffer', '-b', 'pm', '-');
  await tmux('paste-buffer', '-p', '-d', '-b', 'pm', '-t', session);
  await tmux('send-keys', '-t', session, 'Enter');
}

async function upload(session, name, b64) {
  const data = Buffer.from(b64, 'base64');
  if (data.length > MAX_UPLOAD) throw new Error('file too large');
  const dir = join((await tmux('display', '-p', '-t', session, '#{session_path}')).trim(), '.attach');
  mkdirSync(dir, { recursive: true });
  const file = basename(name).replace(/[^\w.-]/g, '_');
  writeFileSync(join(dir, file), data);
  return `.attach/${file}`;
}

// Reader: the Claude Code transcript JSONL as chat items for the app.
// An item is { id, kind: 'user' | 'text' | 'tool' | 'result', ... }. A result names its tool in `tool`.
const MAX_FIELD = 4000;
const cut = s => (s.length > MAX_FIELD ? s.slice(0, MAX_FIELD) + '\n…' : s);

function resultText(content) {
  if (typeof content === 'string') return content;
  if (!Array.isArray(content)) return '';
  return content.map(c => (c.type === 'text' ? c.text : `[${c.type}]`)).join('\n');
}

// A slash command in the transcript looks like <command-name>/effort</command-name><command-args>low</command-args>.
function userText(text) {
  const cmd = text.match(/<command-name>([^<]*)<\/command-name>/);
  if (cmd) return [cmd[1], text.match(/<command-args>([^<]*)<\/command-args>/)?.[1]].filter(Boolean).join(' ');
  if (text.startsWith('<')) return null; // command output and other tool frames
  return text;
}

// Image blocks stay in agentd. A chat item names one as "tx:<id>"; the app asks for it with `image`.
const MAX_IMAGES = 64;

function keepImage(images, id, block) {
  if (block.source?.type !== 'base64') return null;
  images.set(id, { mime: block.source.media_type, data: block.source.data });
  if (images.size > MAX_IMAGES) images.delete(images.keys().next().value);
  return `tx:${id}`;
}

function chatItems(line, images) {
  let e;
  try { e = JSON.parse(line); } catch { return []; }
  if ((e.type !== 'user' && e.type !== 'assistant') || e.isSidechain || e.isMeta) return [];
  const content = e.message?.content;
  const ts = e.timestamp ? Date.parse(e.timestamp) : undefined;
  if (typeof content === 'string') {
    const text = userText(content);
    return text ? [{ id: e.uuid, kind: 'user', text, ts }] : [];
  }
  if (!Array.isArray(content)) return [];
  const items = [];
  content.forEach((c, i) => {
    const id = `${e.uuid}.${i}`;
    if (c.type === 'text' && c.text.trim()) {
      // A failed API call is an assistant message that Claude Code marks (isApiErrorMessage) and writes as "API Error: ...".
      const failed = e.type === 'assistant' && (e.isApiErrorMessage || (e.message?.model === '<synthetic>' && /^API Error/.test(c.text)));
      if (e.type === 'assistant') items.push({ id, kind: failed ? 'error' : 'text', text: failed ? cut(c.text) : c.text });
      else { const text = userText(c.text); if (text) items.push({ id, kind: 'user', text }); }
    } else if (c.type === 'thinking' && e.type === 'assistant' && (c.thinking || '').trim()) {
      items.push({ id, kind: 'thinking', text: cut(c.thinking) });
    } else if (c.type === 'tool_use') {
      items.push({ id: c.id, kind: 'tool', name: c.name, input: Object.fromEntries(
        Object.entries(c.input || {}).map(([k, v]) => [k, typeof v === 'string' ? cut(v) : v])) });
    } else if (c.type === 'tool_result') {
      const pics = Array.isArray(c.content)
        ? c.content.map((b, j) => (b.type === 'image' ? keepImage(images, `${id}.${j}`, b) : null)).filter(Boolean) : [];
      items.push({ id, kind: 'result', tool: c.tool_use_id, error: !!c.is_error, text: cut(resultText(c.content)), images: pics });
    } else if (c.type === 'image' && e.type === 'user') {
      const src = keepImage(images, id, c);
      if (src) items.push({ id, kind: 'image', src });
    }
  });
  return ts == null ? items : items.map(x => ({ ...x, ts }));
}

// Reader: the pi session JSONL as chat items. pi names its tools bash, read, write and edit: the app knows the Claude Code names.
const PI_TOOLS = { bash: 'Bash', read: 'Read', write: 'Write', edit: 'Edit', find: 'Glob', grep: 'Grep', ls: 'LS' };

function piToolInput(name, a = {}) {
  const short = o => Object.fromEntries(Object.entries(o).map(([k, v]) => [k, typeof v === 'string' ? cut(v) : v]));
  if (name === 'read' || name === 'write') {
    const { path, ...rest } = a;
    return short({ file_path: path, ...rest });
  }
  return short(a);
}

function piItems(line) {
  let e;
  try { e = JSON.parse(line); } catch { return []; }
  const m = e.type === 'message' ? e.message : null;
  if (!m) return [];
  const ts = e.timestamp ? Date.parse(e.timestamp) : (m.timestamp ? Date.parse(m.timestamp) : undefined);
  const blocks = typeof m.content === 'string' ? [{ type: 'text', text: m.content }] : (m.content || []);
  if (m.role === 'user') {
    return blocks.filter(c => c.type === 'text' && c.text.trim()).map((c, i) => ({ id: `${e.id}.${i}`, kind: 'user', text: c.text, ts }));
  }
  if (m.role === 'toolResult') {
    const text = blocks.map(c => (c.type === 'text' ? c.text : `[${c.type}]`)).join('\n');
    return [{ id: e.id, kind: 'result', tool: m.toolCallId, error: !!m.isError, text: cut(text), images: [], ts }];
  }
  if (m.role !== 'assistant') return [];
  const items = [];
  blocks.forEach((c, i) => {
    if (c.type === 'text' && c.text.trim()) items.push({ id: `${e.id}.${i}`, kind: 'text', text: c.text, ts });
    else if (c.type === 'thinking' && (c.thinking || '').trim()) items.push({ id: `${e.id}.${i}`, kind: 'thinking', text: cut(c.thinking), ts });
    else if (c.type === 'toolCall' && c.name === 'edit' && Array.isArray(c.arguments?.edits)) {
      // One diff for each edit. The result belongs to the first one.
      c.arguments.edits.forEach((x, k) => items.push({ id: k ? `${c.id}.${k}` : c.id, kind: 'tool', name: 'Edit',
        input: { file_path: c.arguments.path, old_string: cut(x.oldText ?? ''), new_string: cut(x.newText ?? '') }, ts }));
    } else if (c.type === 'toolCall') {
      items.push({ id: c.id, kind: 'tool', name: PI_TOOLS[c.name] || c.name, input: piToolInput(c.name, c.arguments), ts });
    }
  });
  // A turn that failed (a model that OpenRouter no longer serves, a bad key, a rate limit) has no text: show the error.
  if (m.stopReason === 'error' && m.errorMessage) items.push({ id: `${e.id}.error`, kind: 'error', text: cut(m.errorMessage), ts });
  return items;
}

// The pi bridge extension (pi-bridge.ts) connects to a unix socket of the window and sends the agent events.
// agentd keeps the newest usage of each window here; the reader sends it to the app.
const piUsage = new Map(); // socket path -> usage message
const piCost = new Map(); // socket path -> { file, cost, tokens } of the chat file that the window follows
/** Adds the cost and the tokens of one assistant message of the pi chat file. A new file starts a new count. */
function piAddCost(sock, file, line) {
  let c = piCost.get(sock);
  if (!c || c.file !== file) { c = { file, cost: 0, tokens: 0 }; piCost.set(sock, c); }
  if (!line.includes('"usage"')) return;
  try {
    const m = JSON.parse(line).message;
    const u = m?.role === 'assistant' ? m.usage : null;
    if (!u) return;
    c.cost += typeof u.cost === 'number' ? u.cost : (u.cost?.total || 0);
    c.tokens += u.totalTokens || (u.input || 0) + (u.output || 0) + (u.cacheRead || 0) + (u.cacheWrite || 0);
  } catch {}
}
const piConns = new Map(); // socket path -> the connection of the pi extension, to send it requests
const piLiveText = new Map(); // socket path -> partial reply text
const piLivePending = new Map(); // socket path -> partial reply waiting to be sent
const piThinkText = new Map(); // socket path -> partial thinking text
const piThinkPending = new Map(); // socket path -> partial thinking waiting to be sent
const piSockets = new Set();
function piBridge(path) {
  if (piSockets.has(path)) return;
  piSockets.add(path);
  rmSync(path, { force: true });
  createServer(c => {
    piConns.set(path, c);
    let rest = '';
    c.on('data', d => {
      const lines = (rest + d).split('\n');
      rest = lines.pop();
      for (const line of lines) {
        let m;
        try { m = JSON.parse(line); } catch { continue; }
        const old = piUsage.get(path);
        const level = m.t === 'thinking' ? m.level : m.thinking;
        if (level && old?.effort !== level) piUsage.set(path, { ...(old || EMPTY_USAGE), effort: level });
        if (m.context && m.context.tokens != null) {
          piUsage.set(path, {
            fiveHour: null, sevenDay: null,
            context: { used_percentage: m.context.percent, total_input_tokens: m.context.tokens, context_window_size: m.context.contextWindow },
            model: m.model?.name || m.model?.id || null, modelId: m.model?.id || null, effort: level || piUsage.get(path)?.effort || null,
          });
        }
        if (m.t === 'agent_start') { piLiveText.set(path, ''); piThinkText.set(path, ''); }
        if (m.t === 'delta' && m.kind === 'thinking' && typeof m.delta === 'string') {
          const cur = (piThinkText.get(path) || '') + m.delta;
          piThinkText.set(path, cur);
          piThinkPending.set(path, cur);
          const session = path.split('/').pop().replace(/\.pisock$/, '').replace(/\.json$/, '').split('.')[0];
          const r = sessionReply.get(session);
          if (r) r({ t: 'chat', items: [{ id: 'live-think', kind: 'thinking', text: cur }] });
        } else if (m.t === 'delta' && typeof m.delta === 'string') {
          const cur = (piLiveText.get(path) || '') + m.delta;
          piLiveText.set(path, cur);
          piLivePending.set(path, cur);
          const base = path.split('/').pop().replace(/\.pisock$/, '').replace(/\.json$/, '');
          const session = base.split('.')[0];
          const r = sessionReply.get(session);
          const mid = piUsage.get(path)?.modelId;
          const st = mid ? localStatsCache.get(mid) : null;
          const speed = st && st.running ? st.genTps : null;
          if (r) r({ t: 'chat', items: [{ id: 'live', kind: 'text', text: cur, speed }] });
        }
        if (m.t === 'agent_end' || m.t === 'message_end') { piLiveText.delete(path); piLivePending.delete(path); piThinkText.delete(path); piThinkPending.delete(path); }
      }
    });
    c.on('error', () => {});
    c.on('close', () => { if (piConns.get(path) === c) piConns.delete(path); });
  }).listen(path);
}
const EMPTY_USAGE = { fiveHour: null, sevenDay: null, context: null, model: null, modelId: null, effort: null };

// A request to the pi extension of a window: { t: 'thinking', level }.
function piSend(path, message) {
  const c = piConns.get(path);
  if (!c || c.destroyed) throw new Error('pi is not ready: try again in a moment');
  c.write(JSON.stringify(message) + '\n');
}

// pi keeps the session of a window in the folder given by --session-dir: the newest .jsonl below it.
// Reader: the Codex rollout JSONL (~/.codex/sessions/Y/M/D/rollout-*.jsonl) as chat items. Codex names its tools exec_command, shell and apply_patch.
const CODEX_HIDDEN = /^\s*<(environment_context|user_instructions|turn_aborted|permissions)|^# AGENTS\.md/;
function codexCommandText(args) {
  let a = args;
  if (typeof a === 'string') { try { a = JSON.parse(a); } catch { return a; } }
  const c = a?.cmd ?? a?.command;
  return Array.isArray(c) ? c.join(' ').replace(/^(?:bash|sh) -lc /, '') : String(c ?? '');
}
// An apply_patch body as one Edit: the removed lines and the added lines.
function codexPatch(input) {
  const files = [...input.matchAll(/^\*\*\* (?:Update|Add|Delete) File: (.+)$/gm)].map(m => m[1]);
  const old = [], add = [];
  for (const l of input.split('\n')) {
    if (l.startsWith('+') && !l.startsWith('+++')) add.push(l.slice(1));
    else if (l.startsWith('-') && !l.startsWith('---')) old.push(l.slice(1));
  }
  return { file_path: files.join(', '), old_string: cut(old.join('\n')), new_string: cut(add.join('\n')) };
}
function codexItems(line) {
  let e;
  try { e = JSON.parse(line); } catch { return []; }
  const ts = e.timestamp ? Date.parse(e.timestamp) : undefined;
  const p = e.payload || {};
  if (e.type === 'event_msg' && p.type === 'error') return [{ id: `err.${ts}`, kind: 'error', text: cut(p.message || 'Codex reported an error'), ts }];
  if (e.type !== 'response_item') return [];
  const id = p.id || p.call_id || `${e.type}.${ts}`;
  if (p.type === 'message') {
    const text = (p.content || []).map(c => c.text || '').join('\n').trim();
    if (!text) return [];
    if (p.role === 'user') return CODEX_HIDDEN.test(text) ? [] : [{ id, kind: 'user', text, ts }];
    if (p.role === 'assistant') return [{ id, kind: 'text', text, ts }];
    return [];
  }
  if (p.type === 'reasoning') {
    const text = (p.summary || []).map(c => c.text || '').join('\n').trim();
    return text ? [{ id, kind: 'thinking', text: cut(text), ts }] : [];
  }
  if (p.type === 'function_call' || p.type === 'local_shell_call') {
    return [{ id: p.call_id || id, kind: 'tool', name: 'Bash', input: { command: cut(codexCommandText(p.arguments ?? p.action)) }, ts }];
  }
  if (p.type === 'custom_tool_call') {
    const input = String(p.input || '');
    if (p.name === 'apply_patch' || input.startsWith('*** Begin Patch')) return [{ id: p.call_id || id, kind: 'tool', name: 'Edit', input: codexPatch(input), ts }];
    // The "exec" tool takes a small script that calls tools.exec_command({ cmd: "..." }): show the command.
    const cmd = input.match(/\bcmd:\s*("(?:[^"\\]|\\.)*")/)?.[1];
    let command = input;
    if (cmd) { try { command = JSON.parse(cmd); } catch {} }
    return [{ id: p.call_id || id, kind: 'tool', name: 'Bash', input: { command: cut(command) }, ts }];
  }
  if (p.type === 'function_call_output' || p.type === 'custom_tool_call_output') {
    let out = p.output;
    if (Array.isArray(out)) out = out.map(c => c.text || '').join('');
    if (typeof out === 'string' && out.startsWith('Script completed')) out = out.replace(/^Script completed\nWall time [^\n]*\nOutput:\n/, '');
    if (typeof out === 'string') { try { const j = JSON.parse(out); if (j && typeof j === 'object' && 'output' in j) out = j.output; } catch {} }
    else if (out && typeof out === 'object') out = out.content ?? out.output ?? JSON.stringify(out);
    const text = String(out ?? '');
    return [{ id: `${p.call_id}.out`, kind: 'result', tool: p.call_id, error: /^(?:error|Exited \(status [1-9])/.test(text), text: cut(text), images: [], ts }];
  }
  return [];
}

// The rollout of one Codex window: the newest file for the folder that began after the window did.
function newestCodexSession(cwd, since) {
  const root = join(HOME, '.codex', 'sessions');
  let best = null;
  const walk = (d, depth) => {
    for (const f of safeList(d)) {
      const path = join(d, f);
      let st;
      try { st = statSync(path); } catch { continue; }
      if (st.isDirectory() && depth < 3) walk(path, depth + 1);
      else if (f.startsWith('rollout-') && f.endsWith('.jsonl') && st.mtimeMs >= since && (!best || st.mtimeMs > best.m)) {
        try {
          const first = JSON.parse(readFileSync(path, 'utf8').split('\n', 1)[0]);
          if (first.payload?.cwd === cwd) best = { path, m: st.mtimeMs };
        } catch {}
      }
    }
  };
  walk(root, 0);
  return best?.path || null;
}

// The rollout file of a Codex chat that a window resumed, found by the chat id in its name.
function codexResumeFile(id) {
  if (!id) return null;
  let found = null;
  const walk = (d, depth) => {
    for (const f of safeList(d)) {
      const path = join(d, f);
      if (f.endsWith(`${id}.jsonl`)) found = path;
      else if (!found && depth < 3) { try { if (statSync(path).isDirectory()) walk(path, depth + 1); } catch {} }
    }
  };
  walk(join(HOME, '.codex', 'sessions'), 0);
  return found;
}

// The model, effort and context use of a Codex window, from the last lines of its rollout.
function codexUsage(file) {
  let model = null, effort = null, window = null, used = null, rate = null;
  try {
    const lines = readFileSync(file, 'utf8').trimEnd().split('\n');
    for (let i = lines.length - 1; i >= 0 && (!model || used == null); i--) {
      const e = JSON.parse(lines[i]);
      if (!model && e.type === 'turn_context') { model = e.payload.model; effort = e.payload.effort || null; }
      if (used == null && e.type === 'event_msg' && e.payload?.type === 'token_count' && e.payload.info) {
        window = e.payload.info.model_context_window; used = e.payload.info.last_token_usage?.total_tokens ?? null;
        rate = e.payload.rate_limits || null;
      }
    }
  } catch {}
  if (!model) return null;
  const usage = { fiveHour: null, sevenDay: null, windows: [], model, modelId: model, effort,
    context: used != null && window ? { used_percentage: Math.min(100, (used / window) * 100), total_input_tokens: used, context_window_size: window } : null };
  // Codex names each limit by its window in minutes: 300 is 5 hours, 10080 is 7 days; a plan can have another (30 days on the free plan).
  for (const w of [rate?.primary, rate?.secondary]) {
    if (!w || w.used_percent == null) continue;
    const limit = { used_percentage: w.used_percent, resets_at: w.resets_at };
    if (w.window_minutes <= 360) usage.fiveHour = limit;
    else if (w.window_minutes === 10080) usage.sevenDay = limit;
    else usage.windows.push({ label: w.window_minutes % 1440 === 0 ? `${w.window_minutes / 1440} days` : `${Math.round(w.window_minutes / 60)} hours`, ...limit });
  }
  return usage;
}

function newestPiSession(dir) {
  let best = null;
  const walk = (d, depth) => {
    for (const f of safeList(d)) {
      const path = join(d, f);
      let st;
      try { st = statSync(path); } catch { continue; }
      if (st.isDirectory() && depth < 2) walk(path, depth + 1);
      else if (f.endsWith('.jsonl') && (!best || st.mtimeMs > best.m)) best = { path, m: st.mtimeMs };
    }
  };
  walk(dir, 0);
  return best?.path || null;
}

// Without a status file (a session from before agentd set one), the newest transcript of the folder.
function newestTranscript(cwd, configDir) {
  const dir = join(configDir, 'projects', cwd.replace(/[^a-zA-Z0-9]/g, '-'));
  try {
    return readdirSync(dir).filter(f => f.endsWith('.jsonl'))
      .map(f => ({ f: join(dir, f), m: statSync(join(dir, f)).mtimeMs }))
      .sort((a, b) => b.m - a.m)[0]?.f || null;
  } catch { return null; }
}

const CONFIG_DIR = harness => {
  const m = (HARNESS[harness] || '').match(/CLAUDE_CONFIG_DIR=(\S+)/);
  return m ? m[1].replace(/^\$HOME|^~/, HOME) : join(HOME, '.claude');
};

/**
 * The Claude Code variants with their own config folder (Go and OpenRouter models) share the user's instructions with the main
 * folder, ~/.claude: CLAUDE.md, skills, commands, agents, and the memory of each project. Each one is a link. Chats and settings stay apart.
 */
function shareClaudeConfig(harness) {
  const main = join(HOME, '.claude');
  const dir = CONFIG_DIR(harness);
  if (dir === main) return;
  const link = (from, to) => {
    try {
      if (!existsSync(from)) return;
      try { if (lstatSync(to)) return; } catch {} // already there: a link, or the user's own
      mkdirSync(dirname(to), { recursive: true });
      symlinkSync(from, to);
    } catch (e) { console.error(`share ${to}: ${e.message}`); }
  };
  for (const name of ['CLAUDE.md', 'skills', 'commands', 'agents']) link(join(main, name), join(dir, name));
  for (const slug of safeList(join(main, 'projects'))) link(join(main, 'projects', slug, 'memory'), join(dir, 'projects', slug, 'memory'));
}

const MAX_HISTORY = 400; // items sent on a reset

// Models: Claude Code aliases for `claude`, the OpenCode Go models on its Anthropic route for `opencodeGO`.
// The aliases follow the newest model. The pinned versions stay on one model until the id changes.
const CLAUDE_MODELS = [
  { id: 'opus', name: 'Opus' }, { id: 'sonnet', name: 'Sonnet' }, { id: 'haiku', name: 'Haiku' }, { id: 'fable', name: 'Fable' },
  { id: 'claude-opus-5-5', name: 'Opus 5.5' }, { id: 'claude-sonnet-5-5', name: 'Sonnet 5.5' },
  { id: 'claude-haiku-5-5', name: 'Haiku 5.5' }, { id: 'claude-fable-5-1', name: 'Fable 5.1' },
];
const EFFORTS = ['low', 'medium', 'high', 'xhigh', 'max'];
const GO_URL = 'https://opencode.ai/inference/go/anthropic';
const GO_CHAT_URL = 'https://opencode.ai/inference/go/openai/v1';
// Claude Code talks to the local proxy (go-proxy.js), which passes a request on to the Anthropic route or turns it into OpenAI chat.
const GO_PROXY_PORT = Number(process.env.MEOWTTY_PROXY_PORT || PORT + 100);
const GO_PROXY_URL = `http://127.0.0.1:${GO_PROXY_PORT}`;
const GO_DEFAULT = 'qwen3.8-max';
// Used when models.dev cannot be reached.
const GO_MODELS = [
  { id: 'qwen3.8-max', name: 'Qwen3.8 Max' }, { id: 'qwen3.8-flash', name: 'Qwen3.8 Flash' },
  { id: 'minimax-m3', name: 'MiniMax-M3' }, { id: 'claude-haiku-5-5', name: 'Claude Haiku 5.5' },
].map(m => ({ ...m, group: 'Go plan', note: '', usable: true, route: 'anthropic' }));
// Source: opencode.ai/go. Shown above the model list in Settings.
const GO_INFO = 'OpenCode Go costs $10 a month (Go Plus: $40). Each 5 hours the plan allows 20 % of the monthly use, each week 50 %. '
  + 'Free models need no plan and have their own limits. Prices are for one million tokens, from models.dev. '
  + 'Claude Code speaks the Anthropic format. Models on the Anthropic route run as they are. The models on the OpenAI route (DeepSeek, GLM, Kimi, MiMo and more) run through a proxy in agentd that translates; it is new, so tool calls can fail on some models.';
const OPENCODE_INFO = 'OpenCode installs on the first start. Free models need no account. Connect an account in Settings, OpenCode accounts, to use more models.';
let goCache = { at: 0, list: null };

// The live catalog from models.dev, the source OpenCode itself uses. Kept for 1 h.
// "Go plan": the models of the Go subscription. "Free": models with no price, also from the Zen catalog.
// `route`: 'anthropic' (the model speaks the Anthropic format) or 'chat' (OpenAI chat completions, through the proxy). `usable`: Claude Code can use the model.
// Models on other routes (OpenAI Responses, Google) stay unusable.
async function goModels() {
  if (goCache.list && Date.now() - goCache.at < 3600_000) return goCache.list;
  try {
    const r = await fetch('https://models.dev/api.json', { signal: AbortSignal.timeout(8000) });
    const api = await r.json();
    const note = m => [
      m.cost?.input === 0 && m.cost?.output === 0 ? 'free' : m.cost ? `$${m.cost.input} in · $${m.cost.output} out` : '',
      m.limit?.context ? `${Math.round(m.limit.context / 1000)}K context` : '',
    ].filter(Boolean).join(' · ');
    const isFree = m => m.cost?.input === 0 && m.cost?.output === 0;
    const all = new Map();
    for (const [id, m] of Object.entries(api['opencode-go']?.models || {})) {
      const npm = m.provider?.npm || api['opencode-go'].npm || '@ai-sdk/openai-compatible';
      const route = npm === '@ai-sdk/anthropic' ? 'anthropic' : npm === '@ai-sdk/openai-compatible' ? 'chat' : null;
      all.set(id, { id, name: m.name, group: isFree(m) ? 'Free' : 'Go plan', note: note(m), usable: !!route, route, context: m.limit?.context || null, provider: 'opencode-go' });
    }
    for (const [id, m] of Object.entries(api.opencode?.models || {})) {
      if (isFree(m) && !all.has(id)) all.set(id, { id, name: m.name, group: 'Free', note: note(m), usable: false, provider: 'opencode' });
    }
    const list = [...all.values()].sort((a, b) => (a.group === b.group ? 0 : a.group === 'Go plan' ? -1 : 1) || b.usable - a.usable);
    if (list.length) goCache = { at: Date.now(), list };
  } catch {}
  return goCache.list || GO_MODELS;
}

/** The route of a Go model for the proxy. A model the catalog does not know goes to the route its name suggests. */
async function goRoute(model) {
  const known = (await goModels()).find(m => m.provider === 'opencode-go' && m.id === model);
  return known?.route || (/^(claude|qwen|minimax)/.test(model) ? 'anthropic' : 'chat');
}

// OpenCode 2 installs from the dev branch of the project (it adds an `opencode2` shim). opencode.ai/install is the v1 branch.
const OPENCODE_INSTALL = 'curl -fsSL https://raw.githubusercontent.com/anomalyco/opencode/refs/heads/dev/install | bash';
// The OpenCode harness: OpenCode with its terminal screen (the mini view; version 1 has no `mini` command and starts the full screen). The script installs it on the first start (official script),
// loads the Go key from the key file, and sets the model through a config file. Free models need no key.
const OPENCODE_ENV = join(CONF, 'opencode.env');
const OPENCODE_SCRIPT = `set -e
export PATH="$HOME/.opencode/bin:$PATH"
if ! command -v opencode >/dev/null; then
  echo "Installing OpenCode."
  ${OPENCODE_INSTALL}
fi
C="$HOME/.config/meowtty"
[ -f "$C/opencode.env" ] && { set -a; . "$C/opencode.env"; set +a; }
case "$(opencode --version 2>/dev/null)" in 2.*) exec opencode mini "$@" ;; *) exec opencode "$@" ;; esac
`;

// The agents (harnesses) a person can install or remove. A fresh app ships none: the first-run card and Settings, Agents do it.
// pi uses its own install job (it is also the base of the Local AI models); the others run one shell script.
const NODE_DIR = '$HOME/.local/share/meowtty/lfm3';
// Debian and Ubuntu have no npm that works with new packages: use the official Node.js, shared with the pi install.
const NODE_SETUP = `if [ ! -x "${NODE_DIR}/node/bin/npm" ]; then
  echo "Downloading Node.js."
  NODE=$(curl -fsSL https://nodejs.org/dist/latest-v22.x/ | grep -o 'node-v22[0-9.]*-linux-arm64.tar.gz' | head -1)
  mkdir -p "${NODE_DIR}/node"
  curl -fsSL "https://nodejs.org/dist/latest-v22.x/$NODE" | tar -xz -C "${NODE_DIR}/node" --strip-components=1
fi
export PATH="${NODE_DIR}/node/bin:$PATH"`;
const CODEX_DIR = '$HOME/.local/share/meowtty/codex';
const AGENTS = {
  claude: {
    name: 'Claude Code', about: "Anthropic's coding agent. Needs a Claude plan or an API key.",
    check: 'test -x "$HOME/.local/bin/claude" || command -v claude',
    install: 'curl -fsSL https://claude.ai/install.sh | bash',
    remove: 'rm -rf "$HOME/.local/bin/claude" "$HOME/.local/share/claude"',
  },
  pi: {
    name: 'Pi', about: 'A light agent. The best fit for models on this phone and for cheap cloud models.',
    remove: 'rm -rf "$HOME/.local/share/meowtty/pi"',
  },
  opencode: {
    name: 'OpenCode', about: 'An open source agent. Free models need no account.',
    check: 'test -x "$HOME/.opencode/bin/opencode" || command -v opencode',
    install: OPENCODE_INSTALL,
    remove: 'rm -rf "$HOME/.opencode"',
  },
  codex: {
    name: 'Codex', about: "OpenAI's coding agent. Needs a ChatGPT plan or an API key.",
    check: `test -x "${CODEX_DIR}/bin/codex"`,
    install: `${NODE_SETUP}\nnpm install -g --prefix "${CODEX_DIR}" @openai/codex`,
    remove: `rm -rf "${CODEX_DIR}"`,
  },
};
const agentJob = {}; // id -> { what: 'install' | 'remove', line }
const agentError = {}; // id -> the last error line

async function agentList() {
  return Promise.all(Object.entries(AGENTS).map(async ([id, a]) => {
    const installed = id === 'pi' ? piInstalled() : (await capture('sh', ['-c', a.check])).code === 0;
    const job = id === 'pi' && piInstall ? { what: 'install', line: piInstall.line } : agentJob[id];
    return { id, name: a.name, about: a.about, installed, busy: job?.what || null, line: job?.line || '', error: agentError[id] || null };
  }));
}
const tellAgents = async () => { const list = await agentList(); for (const c of clients) c({ t: 'agents', list }); };

function agentRun(id, what) {
  const a = AGENTS[id];
  if (!a) throw new Error(`unknown agent: ${id}`);
  if (agentJob[id] || (id === 'pi' && piInstall)) return;
  delete agentError[id];
  if (id === 'pi' && what === 'install') { installPi(); const t = setInterval(() => { tellAgents(); if (!piInstall) clearInterval(t); }, 2000); return tellAgents(); }
  agentJob[id] = { what, line: 'Starting' };
  const p = spawn('sh', ['-c', `set -e\nexport PATH="$HOME/.local/bin:$PATH"\n${what === 'install' ? a.install : a.remove}`], { env: { ...process.env, NO_COLOR: '1' } });
  let last = '';
  const read = d => {
    const line = String(d).split(/[\r\n]+/).map(x => x.trim()).filter(Boolean).pop();
    if (line) { last = line; agentJob[id].line = line.slice(0, 120); tellAgents(); }
  };
  p.stdout.on('data', read);
  p.stderr.on('data', read);
  p.on('error', e => { delete agentJob[id]; agentError[id] = e.message; tellAgents(); });
  p.on('close', code => {
    delete agentJob[id];
    if (code !== 0) agentError[id] = last || `${what} failed`;
    tellAgents();
  });
  return tellAgents();
}

// Update everything in the Linux system: the distro packages, then each installed agent.
let sysUpdate = null; // { line } while a run is on
let sysError = null;
const tellSystem = () => { for (const c of clients) c({ t: 'system', running: !!sysUpdate, line: sysUpdate?.line || '', error: sysError }); };

async function systemUpdate() {
  if (sysUpdate) return;
  sysError = null;
  sysUpdate = { line: 'Starting' };
  tellSystem();
  const have = (await agentList()).filter(a => a.installed).map(a => a.id);
  const step = (label, cmd) => `echo "${label}"\n${cmd} || FAILED="$FAILED ${label}"`;
  const parts = [
    'export DEBIAN_FRONTEND=noninteractive PATH="$HOME/.local/bin:$HOME/.opencode/bin:$PATH"',
    'if command -v pacman >/dev/null; then',
    step('Updating the packages', 'pacman -Syu --noconfirm'),
    'else',
    step('Updating the package list', 'apt-get update'),
    step('Upgrading the packages', 'apt-get -y -o Dpkg::Options::=--force-confold full-upgrade'),
    'apt-get clean',
    'fi',
    have.includes('claude') ? step('Updating Claude Code', 'claude update') : '',
    have.includes('opencode') ? step('Updating OpenCode', OPENCODE_INSTALL) : '',
    have.includes('pi') ? step('Updating pi', `PATH="${NODE_DIR}/node/bin:$PATH" npm install --prefix "$HOME/.local/share/meowtty/pi" @mariozechner/pi-coding-agent@latest @mozilla/readability linkedom turndown`) : '',
    have.includes('codex') ? step('Updating Codex', `PATH="${NODE_DIR}/node/bin:$PATH" npm update -g --prefix "${CODEX_DIR}"`) : '',
    '[ -z "$FAILED" ] || { echo "Failed:$FAILED"; exit 1; }',
  ].filter(Boolean).join('\n');
  const p = spawn('sh', ['-c', parts], { env: { ...process.env, NO_COLOR: '1' } });
  let last = '';
  const read = d => {
    const line = String(d).split(/[\r\n]+/).map(x => x.trim()).filter(Boolean).pop();
    if (line) { last = line; sysUpdate.line = line.slice(0, 120); tellSystem(); }
  };
  p.stdout.on('data', read);
  p.stderr.on('data', read);
  p.on('error', e => { sysError = e.message; sysUpdate = null; tellSystem(); });
  p.on('close', code => {
    sysUpdate = null;
    sysError = code === 0 ? null : last || 'The update failed';
    tellSystem();
    tellAgents();
  });
}

// The Codex harness: OpenAI's Codex CLI with its own terminal screen. Settings, Agents installs it (npm, in our own folder); the script only starts it.
// Sign in from the chat screen (ChatGPT, device code or API key). The chat comes from the rollout file of the window.
const CODEX_SCRIPT = `set -e
D="$HOME/.local/share/meowtty/codex"
export PATH="$D/bin:$HOME/.local/share/meowtty/lfm3/node/bin:$PATH"
C="$HOME/.config/meowtty"
[ -f "$C/opencode.env" ] && { set -a; . "$C/opencode.env"; set +a; }
if ! command -v codex >/dev/null; then
  echo "Codex is not installed. Install it in Settings, Agents."
  exec "\${SHELL:-bash}"
fi
# Codex starts its own sandbox (bubblewrap) for each command. That does not run in the app's Linux system,
# which is a sandbox already: without this every command fails. No background server: it would outlive the window.
# Codex 0.165 knows two policies: on-request (ask when a command needs it) and never (no question).
FLAGS="-s danger-full-access -a \${MEOWTTY_CODEX_APPROVAL:-on-request}"
codex --help 2>&1 | grep -q -- --no-daemon && FLAGS="$FLAGS --no-daemon"
# "resume ID": the flags go after the subcommand.
if [ "$1" = resume ]; then shift; exec codex resume $FLAGS "$@"; fi
exec codex $FLAGS "$@"
`;

// Codex on an OpenCode Go model: OpenCode Go answers the Responses API for every model (it translates), which is what Codex speaks.
// The login of Codex (ChatGPT or an API key) stays untouched: the provider is set for this window only.
// Codex's own models and their effort levels: Codex keeps them in ~/.codex/models_cache.json (it fills it after a sign-in).
const CODEX_EFFORTS = ['low', 'medium', 'high', 'xhigh'];
const CODEX_ALL_EFFORTS = ['low', 'medium', 'high', 'xhigh', 'max', 'ultra'];
function codexOwnModels() {
  const cache = readJson(join(HOME, '.codex', 'models_cache.json'));
  return (cache.models || []).filter(m => m.visibility === 'list' && m.slug).map(m => ({
    id: m.slug, name: m.display_name || m.slug, group: 'Codex', note: '', usable: true,
    efforts: (m.supported_reasoning_levels || []).map(r => r.effort).filter(e => CODEX_ALL_EFFORTS.includes(e)),
  }));
}
// The permission mode of the app as a Codex approval policy. Only Bypass changes it: Codex has no stricter policy than on-request.
// The sandbox stays off (see CODEX_SCRIPT): the approval is the only guard.
const CODEX_APPROVAL = { bypassPermissions: 'never' };

function codexCommand(model, effort, mode, resume) {
  syncGoKey();
  if (effort && !CODEX_ALL_EFFORTS.includes(effort)) throw new Error(`unknown effort: ${effort}`);
  if (mode && !PERMISSION_MODES.includes(mode)) throw new Error(`unknown permission mode: ${mode}`);
  if (resume && !/^[0-9a-f-]{36}$/.test(resume)) throw new Error('bad session id');
  const approval = CODEX_APPROVAL[mode];
  const base = `${approval ? `MEOWTTY_CODEX_APPROVAL=${approval} ` : ''}sh ${join(CONF, 'codex.sh')}${resume ? ' resume' : ''}${effort ? ` -c 'model_reasoning_effort="${effort}"'` : ''}`;
  const id = resume ? ` ${resume}` : ''; // the session id goes last
  if (!model) return base + id;
  if (!/^[\w./:-]{1,80}$/.test(model)) throw new Error('bad model name');
  // One of Codex's own models: no provider change.
  if (codexOwnModels().some(m => m.id === model)) return `${base} -m ${model}${id}`;
  const provider = '{ name = "OpenCode Go", base_url = "https://opencode.ai/inference/go/openai/v1", env_key = "OPENCODE_API_KEY", wire_api = "responses" }';
  return `${base} -c model_provider=opencode-go -c 'model_providers.opencode-go=${provider}' -m ${model}${id}`;
}

// Switch the model and the effort of a running Codex window through its `/model` screens. "s" applies the choice for this session only.
const CODEX_LEVEL_LABEL = { low: 'Low', medium: 'Medium', high: 'High', xhigh: 'Extra high', max: 'Max', ultra: 'Ultra' };
const cxChosen = new Map(); // session -> the model and effort picked in the app, until a new turn reports its own
const cxLast = new Map(); // session -> the usage of the window that the app last saw
const cxSleep = ms => new Promise(r => setTimeout(r, ms));

/** The numbered options under the last `title` on the screen. `on` marks the highlighted one. */
function codexOptions(text, title) {
  const at = text.lastIndexOf(title);
  if (at < 0) return null;
  const out = [];
  for (const line of text.slice(at).split('\n').slice(1)) {
    const m = line.match(/^\s*([›>])?\s*(\d+)\.\s+(.+?)(?:\s{2,}|$)/);
    if (m) out.push({ n: +m[2], on: !!m[1], label: m[3].trim() });
  }
  return out;
}

async function codexWait(session, title) {
  for (let i = 0; i < 24; i++) {
    const text = await screen(session);
    if (text.includes(title)) return text;
    await cxSleep(250);
  }
  throw new Error('Codex did not open its list');
}

/** Moves the highlight to the option that `match` accepts and presses Enter. */
async function codexChoose(session, title, match, key = 'Enter') {
  const text = await codexWait(session, title);
  const opts = codexOptions(text, title) || [];
  const want = opts.findIndex(o => match(o.label));
  if (want < 0) throw new Error('Codex does not list that choice');
  const from = Math.max(0, opts.findIndex(o => o.on));
  for (let i = 0; i < Math.abs(want - from); i++) await tmux('send-keys', '-t', session, want > from ? 'Down' : 'Up');
  await cxSleep(150);
  // The level lists take "s" to apply the choice for this session only; Enter would save it as the default.
  if (key === 's') await tmux('send-keys', '-t', session, '-l', 's');
  else await tmux('send-keys', '-t', session, 'Enter');
  await cxSleep(400);
}

async function codexSwitch(session, modelId, effort) {
  if (effort && !CODEX_LEVEL_LABEL[effort]) throw new Error(`unknown effort: ${effort}`);
  const own = codexOwnModels();
  // With no model asked for, the effort applies to the model in use. Codex marks "(current)" on the model the window started with, not on a later pick.
  const inUse = modelId || cxChosen.get(session)?.modelId || cxLast.get(session)?.modelId;
  const model = inUse ? own.find(m => m.id === inUse) : null;
  if (modelId && !model) throw new Error('Codex lists only its own models here');
  if (screenState(await screen(session), 'codex').busy) throw new Error('Wait until Codex has finished its answer');
  await send(session, '/model');
  await codexChoose(session, 'Select Model and Effort', label => model ? label.replace(/\s*\(current\)$/, '') === model.name : /\(current\)$/.test(label));
  const title = 'Select Reasoning Level for';
  // A new model keeps the level in use when it has that level, else Codex's default for the model.
  const now = cxLast.get(session)?.effort;
  if (!effort && model && now && model.efforts.includes(now)) effort = now;
  let level = effort;
  if (effort === 'max' || effort === 'ultra') {
    await codexChoose(session, title, label => /^More reasoning/.test(label));
    await codexChoose(session, 'Advanced Reasoning', label => label === CODEX_LEVEL_LABEL[effort], 's');
  } else if (effort) {
    await codexChoose(session, title, label => label.replace(/\s*\(default\)$/, '') === CODEX_LEVEL_LABEL[effort], 's');
  } else {
    const opts = codexOptions(await codexWait(session, title), title) || [];
    const def = opts.find(o => /\(default\)$/.test(o.label))?.label.replace(/\s*\(default\)$/, '');
    level = Object.keys(CODEX_LEVEL_LABEL).find(k => CODEX_LEVEL_LABEL[k] === def) || null;
    await tmux('send-keys', '-t', session, '-l', 's');
  }
  for (let i = 0; i < 12; i++) {
    await cxSleep(250);
    if (/Model changed to/.test(await screen(session))) {
      cxChosen.set(session, { modelId: model?.id || null, effort: level || null, base: null });
      return;
    }
  }
  throw new Error('Codex did not take that choice');
}

// The reasoning levels of OpenCode ("variants"): `reasoningEffort` in the model options, or a thinking budget for Claude models.
const OC_EFFORTS = ['low', 'medium', 'high'];
const OC_BUDGET = { low: 2000, medium: 8000, high: 16000 };

// agentd writes the OpenCode config of the window: the model, and the effort as the model options.
function opencodeCommand(model, effort, resume) {
  if (model && !/^[\w./-]{1,80}$/.test(model)) throw new Error('bad model name');
  if (effort && !OC_EFFORTS.includes(effort)) throw new Error(`unknown effort: ${effort}`);
  if (resume && !/^ses_[A-Za-z0-9]+$/.test(resume)) throw new Error('bad session id');
  const tail = resume ? ` --session ${resume}` : '';
  if (!model) return `sh ${join(CONF, 'opencode.sh')}${tail}`;
  const config = { $schema: 'https://opencode.ai/config.json', model };
  if (effort) {
    const [provider, ...rest] = model.split('/');
    const id = rest.join('/');
    const options = id.startsWith('claude-') ? { thinking: { type: 'enabled', budgetTokens: OC_BUDGET[effort] } } : { reasoningEffort: effort };
    config.provider = { [provider]: { models: { [id]: { options } } } };
  }
  const file = join(CONF, 'opencode-run.json');
  mkdirSync(CONF, { recursive: true });
  writeFileSync(file, JSON.stringify(config) + '\n');
  return `OPENCODE_CONFIG=${file} sh ${join(CONF, 'opencode.sh')}${tail}`;
}

// The local harness: llama.cpp serves one model on its own port and pi runs against it.
// pi is light: its prompt is about 1,300 tokens. OpenCode sends 7,900 and Claude Code more, too much for a model of this size.
// `gpu` models use the Adreno GPU through OpenCL, only when agentd runs in Termux: the Linux userland cannot load the phone's GPU libraries.
// LFM3 is slower on the GPU than on the fast CPU cores; LFM2.5 is 3.7 times faster at reading the prompt.
// `sampling` holds the settings from the model card of the vendor (Liquid AI). Qwen3.5 and Gemma 4 have none yet: the server defaults apply.
const LOCAL_MODELS = {
  lfm3: {
    name: 'LFM3 1.7B', port: 8081, gpu: false, size: '1 GB', sampling: '--temp 0.1 --top-k 50 --repeat-penalty 1.1',
    file: 'LFM3-1.7B-QAD-Q4_0.gguf',
    url: 'https://huggingface.co/LiquidAI/LFM3-1.7B-GGUF/resolve/main/LFM3-1.7B-QAD-Q4_0.gguf',
  },
  'lfm2.5': {
    name: 'LFM2.5 1.2B', port: 8082, gpu: true, size: '0.7 GB', sampling: '--temp 0.1 --top-k 50 --repeat-penalty 1.05',
    file: 'LFM2.5-1.2B-Instruct-Q4_0.gguf',
    url: 'https://huggingface.co/LiquidAI/LFM2.5-1.2B-Instruct-GGUF/resolve/main/LFM2.5-1.2B-Instruct-Q4_0.gguf',
  },
  'lfm2.5-8b': {
    name: 'LFM2.5 8B A1B', port: 8083, gpu: false, size: '4.8 GB', sampling: '--temp 0.2 --top-k 80 --repeat-penalty 1.05',
    file: 'LFM2.5-8B-A1B-Q4_0.gguf',
    url: 'https://huggingface.co/LiquidAI/LFM2.5-8B-A1B-GGUF/resolve/main/LFM2.5-8B-A1B-Q4_0.gguf',
  },
  'granite4.2-3b': {
    name: 'Granite 4.2 3B', port: 8086, gpu: false, size: '2.1 GB', sampling: '--temp 1.0 --top-p 0.95 --chat-template-kwargs {"enable_thinking":false}',
    file: 'granite-4.2-3b-Q4_0.gguf',
    url: 'https://huggingface.co/ibm-granite/granite-4.2-3b-GGUF/resolve/main/granite-4.2-3b-Q4_0.gguf',
  },
  'granite4.2-8b': {
    name: 'Granite 4.2 8B (slow)', port: 8087, gpu: false, size: '5.1 GB', sampling: '--temp 1.0 --top-p 0.95 --chat-template-kwargs {"enable_thinking":false}',
    file: 'granite-4.2-8b-Q4_0.gguf',
    url: 'https://huggingface.co/ibm-granite/granite-4.2-8b-GGUF/resolve/main/granite-4.2-8b-Q4_0.gguf',
  },
  'qwen3.5-4b': {
    name: 'Qwen3.5 4B', port: 8084, gpu: false, size: '2.6 GB',
    file: 'Qwen3.5-4B-Q4_0.gguf',
    url: 'https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/resolve/main/Qwen3.5-4B-Q4_0.gguf',
  },
  // Uncensored Qwen3.5 (HauhauCS, refusals removed; the card claims no capability loss, with no numbers). Qwen3.5 mixes linear and full attention layers: its KV cache is small, so a 64K window is cheap. Thinking is off. NOT tested on the phone: speed and memory at 64K.
  'qwen3.5-2b-unc': {
    name: 'Qwen3.5 2B uncensored', port: 8088, gpu: false, size: '1.3 GB', ctx: 65536,
    sampling: '--temp 0.7 --top-p 0.8 --top-k 20 --chat-template-kwargs {"enable_thinking":false}',
    file: 'Qwen3.5-2B-Uncensored-HauhauCS-Aggressive-Q4_K_M.gguf',
    url: 'https://huggingface.co/HauhauCS/Qwen3.5-2B-Uncensored-HauhauCS-Aggressive/resolve/main/Qwen3.5-2B-Uncensored-HauhauCS-Aggressive-Q4_K_M.gguf',
  },
  'qwen3.5-4b-unc': {
    name: 'Qwen3.5 4B uncensored', port: 8089, gpu: false, size: '2.7 GB', ctx: 65536,
    sampling: '--temp 0.7 --top-p 0.8 --top-k 20 --chat-template-kwargs {"enable_thinking":false}',
    file: 'Qwen3.5-4B-Uncensored-HauhauCS-Aggressive-Q4_K_M.gguf',
    url: 'https://huggingface.co/HauhauCS/Qwen3.5-4B-Uncensored-HauhauCS-Aggressive/resolve/main/Qwen3.5-4B-Uncensored-HauhauCS-Aggressive-Q4_K_M.gguf',
  },
  'gemma4-e2b': {
    name: 'Gemma 4 E2B', port: 8085, gpu: false, size: '3.3 GB',
    file: 'gemma-4-E2B_q4_0-it.gguf',
    url: 'https://huggingface.co/google/gemma-4-E2B-it-qat-q4_0-gguf/resolve/main/gemma-4-E2B_q4_0-it.gguf',
  },
};
const LOCAL_ENTRIES = Object.entries(LOCAL_MODELS);

// The script builds llama.cpp, installs pi and loads the model on the first start, then starts the server if it does not run.
// Usage: local-lfm.sh <model> [install]. With `install` it stops before it starts the server. The model `pi` installs only pi.
const LOCAL_SCRIPT = `set -e
D="$HOME/.local/share/meowtty/lfm3"
mkdir -p "$D"
ONLYPI=0
case "$1" in
  pi) ONLYPI=1; FILE=""; URL=""; PORT=0; GPU=0; SIZE=""; CTX=32768; SAMPLING="" ;;
${LOCAL_ENTRIES.map(([id, m]) => `  ${id}) FILE="${m.file}"; URL="${m.url}"; PORT=${m.port}; GPU=${m.gpu ? 1 : 0}; SIZE="${m.size}"; CTX=${m.ctx || 32768}; SAMPLING="${(m.sampling || '').replace(/"/g, '\\"')}" ;;`).join('\n')}
  *) echo "unknown model: $1"; exit 1 ;;
esac
BD="$D/llama.cpp/build/bin"
BIN="$BD/llama"
GGUF="$D/$FILE"
TERMUX=0
case "$PREFIX" in */com.termux/*) TERMUX=1 ;; esac
if [ $ONLYPI = 0 ] && [ ! -x "$BIN" ]; then
  echo "First start: building llama.cpp. This takes several minutes."
  OPENCL=""
  if [ $TERMUX = 1 ]; then
    pkg install -y cmake clang make git opencl-headers ocl-icd
    OPENCL="-DGGML_OPENCL=ON -DGGML_OPENCL_USE_ADRENO_KERNELS=ON"
  elif command -v apt-get >/dev/null; then apt-get -y install --no-install-recommends cmake g++ make git
  else pacman -S --noconfirm --needed cmake gcc make git; fi
  [ -d "$D/llama.cpp" ] || git clone --depth 1 https://github.com/ggml-org/llama.cpp "$D/llama.cpp"
  cmake -S "$D/llama.cpp" -B "$D/llama.cpp/build" -DCMAKE_BUILD_TYPE=Release -DLLAMA_CURL=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF $OPENCL
  cmake --build "$D/llama.cpp/build" --target llama-app -j 4
fi
if [ ! -d "$HOME/.local/share/meowtty/pi/node_modules/@mariozechner/pi-coding-agent" ] || [ ! -d "$HOME/.local/share/meowtty/pi/node_modules/turndown" ]; then
  echo "Installing pi."
  if [ $TERMUX = 0 ]; then
    # The npm of Debian and Ubuntu fails with a newer Node.js: use the official Node.js, which brings its own npm.
    if [ ! -x "$D/node/bin/npm" ]; then
      echo "Downloading Node.js."
      NODE=$(curl -fsSL https://nodejs.org/dist/latest-v22.x/ | grep -o 'node-v22[0-9.]*-linux-arm64.tar.gz' | head -1)
      mkdir -p "$D/node"
      curl -fsSL "https://nodejs.org/dist/latest-v22.x/$NODE" | tar -xz -C "$D/node" --strip-components=1
    fi
    export PATH="$D/node/bin:$PATH"
  fi
  mkdir -p "$HOME/.local/share/meowtty/pi"
  npm install --prefix "$HOME/.local/share/meowtty/pi" @mariozechner/pi-coding-agent @mozilla/readability linkedom turndown >"$D/npm.log" 2>&1 || {
    echo "pi install failed: $(grep 'npm ERR!' "$D/npm.log" | grep -v 'ERR! *$' | head -3 | cut -c9- | tr '\\n' ' ')"
    exit 1
  }
fi
[ $ONLYPI = 1 ] && exit 0
if [ ! -f "$GGUF" ]; then
  echo "Downloading the model ($SIZE)."
  curl -fL -C - -o "$GGUF.part" "$URL"
  mv "$GGUF.part" "$GGUF"
fi
[ "$2" = install ] && exit 0
if ! curl -sf http://127.0.0.1:$PORT/health >/dev/null; then
  # One model at a time: the other servers hold memory.
  for a in ${LOCAL_ENTRIES.map(([id]) => id).join(' ')}; do [ "$a" = "$1" ] || pkill -f -- "--alias $a " 2>/dev/null || true; done
  # The build's own libraries must come first: an older llama.cpp in the system library path crashes the server.
  export LD_LIBRARY_PATH="$BD"
  GPUARGS=""
  if [ $TERMUX = 1 ] && [ $GPU = 1 ]; then
    export LD_LIBRARY_PATH="$BD:/vendor/lib64:/system/lib64"
    GPUARGS="-ngl 99"
  fi
  # Pin to the fast cores (clock at least 80% of the top clock) and use all of them: the slow cores halve the speed, and 4 threads read the prompt 30% faster than 3.
  TOP=$(cat /sys/devices/system/cpu/cpu[0-9]*/cpufreq/cpuinfo_max_freq 2>/dev/null | sort -n | tail -1)
  CORES=""; N=0
  if [ -n "$TOP" ]; then
    for c in /sys/devices/system/cpu/cpu[0-9]*; do
      [ "$(cat $c/cpufreq/cpuinfo_max_freq 2>/dev/null || echo 0)" -ge $((TOP * 8 / 10)) ] && { CORES="$CORES,\${c##*cpu}"; N=$((N + 1)); }
    done
  fi
  PIN=""; THREADS=4
  if [ $N -gt 1 ] && command -v taskset >/dev/null; then PIN="taskset -c \${CORES#,}"; THREADS=$N; fi
  nohup $PIN "$BIN" serve -m "$GGUF" --alias "$1" --jinja -c $CTX -t $THREADS -fa on --metrics $SAMPLING $GPUARGS --host 127.0.0.1 --port $PORT >"$D/server-$1.log" 2>&1 &
  for i in $(seq 120); do curl -sf http://127.0.0.1:$PORT/health >/dev/null && break; sleep 1; done
fi
`;

// The web tools extension: it lives in the pi folder so that it finds the packages installed there.
const PI_WEB = '$HOME/.local/share/meowtty/pi/meowtty-web.ts';
const PI_CLI = '$HOME/.local/share/meowtty/pi/node_modules/@mariozechner/pi-coding-agent/dist/cli.js';

// The window command of the local harness for one model.
function localCommand(model = 'lfm3') {
  if (!LOCAL_MODELS[model]) throw new Error(`unknown local model: ${model}`);
  return `(PI_CODING_AGENT_DIR=${PI_DIR} node ${PI_CLI} update >/dev/null 2>&1 &) ; sh ${join(CONF, 'local-lfm.sh')} ${model} && MEOWTTY_PI_SOCK="$MEOWTTY_STATUS.pisock" PI_CODING_AGENT_DIR=${PI_DIR} node ${PI_CLI} -e ${join(CONF, 'pi-bridge.ts')} -e ${PI_WEB} --provider local-${model} --model ${model} --thinking off --session-dir "$MEOWTTY_STATUS.pi"`;
}

// The pi config of the local harness: one OpenAI-compatible provider for each model, the llama.cpp server.
function setupLocal() {
  mkdirSync(PI_DIR, { recursive: true });
  writeFileSync(join(CONF, 'local-lfm.sh'), LOCAL_SCRIPT);
  copyFileSync(fileURLToPath(new URL('./pi-bridge.ts', import.meta.url)), join(CONF, 'pi-bridge.ts'));
  const piHome = join(HOME, '.local', 'share', 'meowtty', 'pi');
  mkdirSync(piHome, { recursive: true });
  copyFileSync(fileURLToPath(new URL('./meowtty-web.ts', import.meta.url)), join(piHome, 'meowtty-web.ts'));
  writeFileSync(join(PI_DIR, 'AGENTS.md'), ENV_NOTES); // pi reads AGENTS.md in its agent folder for every session
  mkdirSync(join(HOME, '.config', 'opencode'), { recursive: true });
  writeFileSync(join(HOME, '.config', 'opencode', 'AGENTS.md'), ENV_NOTES);
  mkdirSync(join(HOME, '.codex'), { recursive: true });
  writeFileSync(join(HOME, '.codex', 'AGENTS.md'), ENV_NOTES); // Codex reads ~/.codex/AGENTS.md as its global instructions
  writeFileSync(join(PI_DIR, 'models.json'), JSON.stringify({
    $schema: 'https://pi.dev/schemas/models.schema.json',
    providers: Object.fromEntries(LOCAL_ENTRIES.map(([id, m]) => [`local-${id}`, {
      baseUrl: `http://127.0.0.1:${m.port}/v1`,
      api: 'openai-completions',
      apiKey: 'local',
      models: [{ id, name: m.name, contextWindow: m.ctx || 32768, maxTokens: 4096 }],
    }])),
  }, null, 2) + '\n');
}
setupLocal();
writeFileSync(join(CONF, 'opencode.sh'), OPENCODE_SCRIPT);
writeFileSync(join(CONF, 'codex.sh'), CODEX_SCRIPT);
HARNESS.opencode ??= opencodeCommand();
HARNESS.codex ??= `sh ${join(CONF, 'codex.sh')}`;
HARNESS.local ??= localCommand(); // harness.json can override it
HARNESS.pi ??= piCommand();

// The optional Local AI download: llama.cpp, pi and a model. The app starts it from Settings and shows the last output line.
const LOCAL_DIR = join(HOME, '.local', 'share', 'meowtty');
const localReady = model => ['lfm3/llama.cpp/build/bin/llama', 'pi/node_modules/@mariozechner/pi-coding-agent', `lfm3/${LOCAL_MODELS[model].file}`]
  .every(f => existsSync(join(LOCAL_DIR, f)));
// Accounts for the git hosts: GitHub through gh, GitLab through glab. Both CLIs come with the userland packages.
const GIT_HOSTS = {
  github: { name: 'GitHub', host: 'github.com', cli: 'gh' },
  gitlab: { name: 'GitLab', host: 'gitlab.com', cli: 'glab' },
};
const acct = { github: { state: 'idle' }, gitlab: { state: 'idle' } }; // state: idle, waiting (device code), working, installing
const acctProc = {}; // the running login process of a host

// Runs a command and collects its output, also when it fails. input goes to stdin.
function capture(cmd, args, { input, env } = {}) {
  return new Promise(resolve => {
    const p = spawn(cmd, args, { env: { ...process.env, NO_COLOR: '1', GH_NO_UPDATE_NOTIFIER: '1', ...env } });
    let text = '';
    p.stdout.on('data', d => { text += d; });
    p.stderr.on('data', d => { text += d; });
    p.on('error', e => resolve({ code: 127, text: String(e.message) }));
    p.on('close', code => resolve({ code, text: text.trim() }));
    p.stdin.on('error', () => {});
    p.stdin.end(input ?? '');
  });
}

async function accountList() {
  return Promise.all(Object.entries(GIT_HOSTS).map(async ([id, h]) => {
    const installed = (await capture('sh', ['-c', `command -v ${h.cli}`])).code === 0;
    let user = null;
    if (installed) {
      const r = await capture(h.cli, ['auth', 'status', '--hostname', h.host]);
      if (r.code === 0) user = r.text.match(/Logged in to \S+ (?:account|as) (\S+)/)?.[1] || 'connected';
      if (id === 'gitlab' && user) await gitlabHttps();
    }
    const { state, code, url, error } = acct[id];
    return { id, name: h.name, host: h.host, installed, user, state: installed ? state : state === 'installing' ? state : 'idle', code: code || null, url: url || null, error: error || null };
  }));
}

const tellAccounts = async () => { const list = await accountList(); for (const c of clients) c({ t: 'accounts', list }); };

// After a login: git uses the CLI as its credential helper, and a new install gets a git identity.
async function afterLogin(id) {
  if (id === 'github') {
    await capture('gh', ['auth', 'setup-git', '--hostname', 'github.com']);
    const have = async key => (await capture('git', ['config', '--global', key])).text;
    if (!(await have('user.name'))) {
      const n = await capture('gh', ['api', 'user', '--jq', '.name // .login']);
      if (n.code === 0 && n.text) await capture('git', ['config', '--global', 'user.name', n.text]);
    }
    if (!(await have('user.email'))) {
      const e = await capture('gh', ['api', 'user', '--jq', '"\\(.id)+\\(.login)@users.noreply.github.com"']);
      if (e.code === 0 && e.text) await capture('git', ['config', '--global', 'user.email', e.text]);
    }
  } else {
    await capture('git', ['config', '--global', '--replace-all', 'credential.https://gitlab.com.helper', '!glab auth git-credential']);
    await gitlabHttps();
  }
}

// glab clones with ssh unless told otherwise. A phone has no ssh key and many networks block port 22: use https.
async function gitlabHttps() {
  const now = await capture('glab', ['config', 'get', 'git_protocol', '--host', 'gitlab.com']);
  if (now.text.trim() !== 'https') await capture('glab', ['config', 'set', 'git_protocol', 'https', '--host', 'gitlab.com']);
}

// GitHub: the device flow. gh prints a one-time code; the user types it at github.com/login/device. The code reaches the app at once.
function githubLogin() {
  const st = acct.github;
  if (st.state === 'waiting' || st.state === 'working') return;
  Object.assign(st, { state: 'waiting', code: null, url: 'https://github.com/login/device', error: null });
  const p = spawn('gh', ['auth', 'login', '--hostname', 'github.com', '--git-protocol', 'https', '--web', '--insecure-storage', '--scopes', 'repo,read:org,workflow,gist'],
    { env: { ...process.env, BROWSER: 'true', NO_COLOR: '1', GH_NO_UPDATE_NOTIFIER: '1' } });
  acctProc.github = p;
  let text = '';
  const read = d => {
    text += d;
    const code = text.match(/one-time code: ([A-Z0-9]{4}-[A-Z0-9]{4})/i)?.[1];
    if (code && st.code !== code) { st.code = code; tellAccounts(); }
  };
  p.stdout.on('data', read);
  p.stderr.on('data', read);
  p.stdin.on('error', () => {});
  p.stdin.write('\n'); // "Press Enter to open github.com in your browser"
  p.on('error', e => { Object.assign(st, { state: 'idle', code: null, error: e.message }); tellAccounts(); });
  p.on('close', async code => {
    if (acctProc.github === p) delete acctProc.github;
    const wasCancelled = st.state === 'idle';
    if (code === 0) { await afterLogin('github'); Object.assign(st, { state: 'idle', code: null, error: null }); }
    else if (!wasCancelled) Object.assign(st, { state: 'idle', code: null, error: text.trim().split('\n').pop() || 'Sign-in failed' });
    tellAccounts();
  });
  tellAccounts();
}

// A token login: both hosts. The token goes to the CLI on stdin, never on a command line.
async function tokenLogin(id, token) {
  const h = GIT_HOSTS[id];
  if (!h) throw new Error(`unknown host: ${id}`);
  if (typeof token !== 'string' || token.length < 8 || /\s/.test(token)) throw new Error('That is not a token');
  const st = acct[id];
  Object.assign(st, { state: 'working', code: null, error: null });
  tellAccounts();
  const args = id === 'github'
    ? ['auth', 'login', '--hostname', h.host, '--git-protocol', 'https', '--with-token', '--insecure-storage']
    : ['auth', 'login', '--hostname', h.host, '--stdin'];
  const r = await capture(h.cli, args, { input: token + '\n' });
  // glab keeps a token without a check: ask the host, and remove a token that does not work.
  const ok = r.code === 0 && (await capture(h.cli, ['auth', 'status', '--hostname', h.host])).code === 0;
  if (ok) { await afterLogin(id); Object.assign(st, { state: 'idle', error: null }); }
  else {
    if (r.code === 0) await capture(h.cli, ['auth', 'logout', '--hostname', h.host], { input: 'y\n' });
    Object.assign(st, { state: 'idle', error: r.code === 0 ? 'That token did not work. Check the token and its scopes.' : r.text.split('\n').pop() || 'Sign-in failed' });
  }
  tellAccounts();
}

async function accountLogout(id) {
  const h = GIT_HOSTS[id];
  if (!h) throw new Error(`unknown host: ${id}`);
  const p = acctProc[id];
  if (p) { acct[id].state = 'idle'; p.kill(); }
  Object.assign(acct[id], { state: 'idle', code: null, error: null });
  const signedIn = async () => (await capture(h.cli, ['auth', 'status', '--hostname', h.host])).code === 0;
  const out = await capture(h.cli, ['auth', 'logout', '--hostname', h.host], { input: 'y\n' });
  // glab can keep a token that its logout did not remove: clear it in the config, then ask again.
  if (await signedIn() && id === 'gitlab') await capture('glab', ['config', 'set', 'token', '', '--host', h.host]);
  if (await signedIn()) acct[id].error = out.text.split('\n').pop() || 'Could not sign out';
  tellAccounts();
}

// gh and glab come with the packages of a new userland. An older userland gets them from here.
async function installGitCli() {
  for (const st of Object.values(acct)) Object.assign(st, { state: 'installing', error: null });
  tellAccounts();
  const script = (await capture('sh', ['-c', 'command -v pacman'])).code === 0
    ? 'pacman -S --noconfirm --needed github-cli glab'
    : 'apt-get update && apt-get -y install --no-install-recommends gh glab';
  const r = await capture('sh', ['-c', script]);
  for (const st of Object.values(acct)) Object.assign(st, { state: 'idle', error: r.code === 0 ? null : (r.text.split('\n').pop() || 'Install failed') });
  tellAccounts();
}

const readyModels = () => LOCAL_ENTRIES.filter(([id]) => localReady(id));
const localInstalls = new Map(); // model -> { line } of a running install

// A `local` message: the model, with its name and size for the Settings row.
const localMsg = (model, state, line) => ({ model, name: LOCAL_MODELS[model].name, size: LOCAL_MODELS[model].size, gpu: LOCAL_MODELS[model].gpu, state, line });
const localStatus = model => (localInstalls.has(model)
  ? localMsg(model, 'installing', localInstalls.get(model).line)
  : localMsg(model, localReady(model) ? 'ready' : 'none'));
const tellLocal = msg => { for (const c of clients) c({ t: 'local', ...msg }); };

// The live stats of one model: the average speeds from the llama.cpp /metrics page and the memory of the server process.
async function localStats(model) {
  const serves = p => {
    try { return readFileSync(`/proc/${p}/cmdline`, 'latin1').includes(`--alias\0${model}\0`); } catch { return false; }
  };
  const pid = readdirSync('/proc').find(p => /^\d+$/.test(p) && serves(p));
  if (!pid) return { model, running: false };
  const stats = { model, running: true, promptTps: 0, genTps: 0, busy: 0, rssMb: 0 };
  try {
    const rss = readFileSync(`/proc/${pid}/status`, 'utf8').match(/VmRSS:\s+(\d+) kB/);
    stats.rssMb = rss ? Math.round(rss[1] / 1024) : 0;
    const text = await (await fetch(`http://127.0.0.1:${LOCAL_MODELS[model].port}/metrics`, { signal: AbortSignal.timeout(1000) })).text();
    const get = name => Number(text.match(new RegExp(`^llamacpp:${name}\\s+(\\S+)`, 'm'))?.[1]) || 0;
    stats.promptTps = get('prompt_tokens_seconds');
    stats.genTps = get('predicted_tokens_seconds');
    stats.busy = get('requests_processing');
  } catch {}
  return stats;
}

// Runs the install script for [model] ("pi" installs only pi). [job.line] holds the last output line; [onLine] and [onDone] tell the app.
function runInstall(model, job, onLine, onDone) {
  const p = spawn('sh', [join(CONF, 'local-lfm.sh'), model, 'install'], { stdio: ['ignore', 'pipe', 'pipe'] });
  const onData = d => {
    // Progress bars use carriage returns: the last non-empty piece is the current line.
    const line = d.toString().split(/[\r\n]+/).map(l => l.trim()).filter(Boolean).pop();
    if (!line) return;
    job.line = line.slice(0, 160);
    onLine();
  };
  p.stdout.on('data', onData);
  p.stderr.on('data', onData);
  p.on('close', onDone);
}

function installLocal(model) {
  if (!LOCAL_MODELS[model] || localInstalls.has(model)) return;
  const job = { line: 'Starting' };
  localInstalls.set(model, job);
  runInstall(model, job, () => tellLocal(localStatus(model)), code => {
    localInstalls.delete(model);
    tellLocal(code === 0 && localReady(model) ? localMsg(model, 'ready') : localMsg(model, 'failed', job.line));
  });
}

// The pi harness for cloud providers: pi, its keys and its model list. The keys are in the auth.json of the pi agent dir.
const PI_PROVIDERS = [
  { id: 'opencode-go', name: 'OpenCode Go' }, { id: 'deepseek', name: 'DeepSeek' }, { id: 'openrouter', name: 'OpenRouter' },
  { id: 'anthropic', name: 'Anthropic (API key)' }, { id: 'openai', name: 'OpenAI' }, { id: 'google', name: 'Google Gemini' },
];
const piAuthPath = () => join(PI_DIR, 'auth.json');
const piInstalled = () => existsSync(join(LOCAL_DIR, 'pi/node_modules/@mariozechner/pi-coding-agent'));
let piInstall = null; // { line } of a running pi install

function piStatus() {
  const keys = readJson(piAuthPath());
  return {
    t: 'pi-providers', installed: piInstalled(), installing: !!piInstall, line: piInstall?.line || '',
    list: PI_PROVIDERS.map(p => ({ id: p.id, name: p.name, hasKey: !!keys[p.id]?.key })),
  };
}
const tellPi = () => { for (const c of clients) c(piStatus()); };

function savePiKey(provider, key) {
  if (!PI_PROVIDERS.some(p => p.id === provider)) throw new Error(`unknown provider: ${provider}`);
  if (key && !/^\S{8,300}$/.test(key)) throw new Error('The key has no spaces and 8 to 300 characters');
  mkdirSync(PI_DIR, { recursive: true });
  const keys = readJson(piAuthPath());
  if (key) keys[provider] = { type: 'api_key', key }; else delete keys[provider];
  writeFileSync(piAuthPath(), JSON.stringify(keys, null, 2) + '\n', { mode: 0o600 });
  if (provider === 'opencode-go' && key) syncGoKey();
}

function installPi() {
  if (piInstall || piInstalled()) return;
  piInstall = { line: 'Starting' };
  runInstall('pi', piInstall, tellPi, () => { piInstall = null; tellPi(); });
}

// The models of the providers that have a key, from `pi --list-models`. A model id is "provider/model".
function piModels() {
  return new Promise(resolve => {
    execFile('sh', ['-c', `PI_CODING_AGENT_DIR=${PI_DIR} node ${PI_CLI} --list-models`], { timeout: 30000 }, (_err, out, errOut) => {
      // pi prints the table on stderr.
      const list = String(out || errOut || '').split('\n').slice(1).map(l => l.trim().split(/\s+/))
        .filter(c => c.length >= 2 && !c[0].startsWith('local-'))
        .map(c => ({ id: `${c[0]}/${c[1]}`, name: c[1], group: PI_PROVIDERS.find(p => p.id === c[0])?.name || c[0], note: c[2] ? `${c[2]} context` : '' }));
      resolve(list);
    });
  });
}

// The window command of the pi harness. [model] is "provider/model".
// pi thinking levels. The level applies to models that can reason; pi ignores it for the others.
const PI_EFFORTS = ['off', 'minimal', 'low', 'medium', 'high', 'xhigh'];

function piCommand(model, effort, resume) {
  if (model && !/^[\w./:-]{1,120}$/.test(model)) throw new Error('bad model name');
  if (effort && !PI_EFFORTS.includes(effort)) throw new Error(`unknown effort: ${effort}`);
  return `(PI_CODING_AGENT_DIR=${PI_DIR} node ${PI_CLI} update >/dev/null 2>&1 &) ; MEOWTTY_PI_SOCK="$MEOWTTY_STATUS.pisock" PI_CODING_AGENT_DIR=${PI_DIR} node ${PI_CLI} -e ${join(CONF, 'pi-bridge.ts')} -e ${PI_WEB}${model ? ` --model ${model}` : ''}${effort ? ` --thinking ${effort}` : ''} --session-dir "$MEOWTTY_STATUS.pi"${resume ? ' -c' : ''}`;
}

const goSettingsPath = () => join(CONFIG_DIR('opencodeGO'), 'settings.json');
// The OpenCode Go key is read from three places: Claude Code's settings (opencodeGO), pi's auth.json and opencode.env (OpenCode and Codex).
// Any of them counts. Saving one fills the others, and agentd copies an existing key into the missing ones at startup.
function goKey() {
  const fromEnv = (() => { try { return readFileSync(OPENCODE_ENV, 'utf8').match(/^OPENCODE_API_KEY=(\S+)$/m)?.[1]; } catch { return null; } })();
  return readJson(goSettingsPath()).env?.ANTHROPIC_AUTH_TOKEN || readJson(piAuthPath())['opencode-go']?.key || fromEnv || null;
}
function syncGoKey() {
  const key = goKey();
  if (!key) return;
  const current = (() => { try { return readFileSync(OPENCODE_ENV, 'utf8'); } catch { return ''; } })();
  if (!current.includes(`OPENCODE_API_KEY=${key}`)) { mkdirSync(CONF, { recursive: true }); writeFileSync(OPENCODE_ENV, `OPENCODE_API_KEY=${key}\n`, { mode: 0o600 }); }
  if (!readJson(goSettingsPath()).env?.ANTHROPIC_AUTH_TOKEN) saveGoKey(key);
}
const goReady = () => !!goKey();
// A key saved before the proxy points at the Go route directly: point it at the proxy.
function ensureGoProxyUrl() {
  const settings = readJson(goSettingsPath());
  if (!settings.env?.ANTHROPIC_AUTH_TOKEN || settings.env.ANTHROPIC_BASE_URL === GO_PROXY_URL) return;
  settings.env.ANTHROPIC_BASE_URL = GO_PROXY_URL;
  writeFileSync(goSettingsPath(), JSON.stringify(settings, null, 2) + '\n', { mode: 0o600 });
}

// The Go key goes into the Claude Code settings of the opencodeGO config dir, never to the app.
function saveGoKey(key) {
  if (!/^\S{10,300}$/.test(key || '')) throw new Error('The key has no spaces and 10 to 300 characters');
  const path = goSettingsPath();
  mkdirSync(CONFIG_DIR('opencodeGO'), { recursive: true });
  const settings = readJson(path);
  settings.env = {
    ANTHROPIC_MODEL: GO_DEFAULT,
    ANTHROPIC_DEFAULT_HAIKU_MODEL: 'claude-haiku-5-5', // background tasks
    ...settings.env,
    ANTHROPIC_BASE_URL: GO_PROXY_URL,
    ANTHROPIC_AUTH_TOKEN: key,
    CLAUDE_CODE_DISABLE_EXPERIMENTAL_BETAS: '1', // non-Claude models refuse the Claude beta options
  };
  writeFileSync(path, JSON.stringify(settings, null, 2) + '\n', { mode: 0o600 });
  mkdirSync(CONF, { recursive: true });
  writeFileSync(OPENCODE_ENV, `OPENCODE_API_KEY=${key}\n`, { mode: 0o600 });
}

// OpenRouter: Claude Code talks to its Anthropic-compatible API. One key serves this and the pi provider `openrouter`.
const OR_URL = 'https://openrouter.ai/api';
const orSettingsPath = () => join(CONFIG_DIR('openrouter'), 'settings.json');
const orReady = () => !!readJson(orSettingsPath()).env?.ANTHROPIC_AUTH_TOKEN;

function saveOrKey(key) {
  if (key && !/^\S{10,300}$/.test(key)) throw new Error('The key has no spaces and 10 to 300 characters');
  mkdirSync(CONFIG_DIR('openrouter'), { recursive: true });
  const settings = readJson(orSettingsPath());
  if (key) {
    settings.env = {
      ...settings.env,
      ANTHROPIC_BASE_URL: OR_URL,
      ANTHROPIC_AUTH_TOKEN: key,
      ANTHROPIC_API_KEY: '', // OpenRouter asks for an empty API key next to the token
      CLAUDE_CODE_DISABLE_EXPERIMENTAL_BETAS: '1', // other models refuse the Claude beta options
    };
  } else delete settings.env;
  writeFileSync(orSettingsPath(), JSON.stringify(settings, null, 2) + '\n', { mode: 0o600 });
  savePiKey('openrouter', key);
}

// The free models that can call tools (Claude Code needs tool calls), without NVIDIA (the user rates them low), plus the
// cheap Liquid 24B. The coding models come first, then the biggest context. Cached for an hour.
const OR_SKIP = /^nvidia\//;
const OR_FIRST = ['poolside/laguna-s-2.1:free', 'cohere/north-mini-code:free', 'poolside/laguna-xs-2.1:free', 'liquid/lfm-2.5-2.6b:free', 'google/gemma-4-31b-it:free'];
const OR_CHEAP = ['liquid/lfm-2.5-24b-a2b'];
let orCache = { at: 0, list: [] };
async function orModels() {
  if (Date.now() - orCache.at < 3600e3 && orCache.list.length) return orCache.list;
  try {
    const res = await fetch('https://openrouter.ai/api/v1/models', { signal: AbortSignal.timeout(15000) });
    const data = (await res.json()).data || [];
    const rank = id => { const r = OR_FIRST.indexOf(id); return r < 0 ? OR_FIRST.length : r; };
    const ok = m => (m.supported_parameters || []).includes('tools') && !OR_SKIP.test(m.id);
    const free = m => Number(m.pricing?.prompt) === 0 && Number(m.pricing?.completion) === 0;
    const row = (m, group, note) => ({ id: m.id, name: m.name.replace(/\s*\(free\)$/i, ''), group, note, usable: true });
    const ctx = m => (m.context_length ? `${Math.round(m.context_length / 1000)}K context` : '');
    const list = [
      ...data.filter(m => ok(m) && free(m)).sort((a, b) => rank(a.id) - rank(b.id) || (b.context_length || 0) - (a.context_length || 0))
        .slice(0, 30).map(m => row(m, 'Free', ctx(m))),
      ...data.filter(m => ok(m) && !free(m) && OR_CHEAP.includes(m.id))
        .map(m => ({ ...row(m, 'Cheap', `$${(Number(m.pricing.prompt) * 1e6).toFixed(2)} per million tokens in · ${ctx(m)}`), name: `${m.name} (paid)` })),
    ];
    orCache = { at: Date.now(), list };
  } catch {}
  return orCache.list;
}

// The models OpenCode can use with the accounts that are connected: `opencode models`, one "provider/model" id on each line.
// It is slow (seconds), so the answer is kept for 2 minutes; a finished sign-in clears it.
let ocModelCache = { at: 0, ids: null };
const ocModelIds = async () => {
  if (ocModelCache.ids && Date.now() - ocModelCache.at < 120_000) return ocModelCache.ids;
  try {
    const out = await run('sh', ['-c', `${OC_PATH}; opencode models 2>/dev/null`], { timeout: 45_000 });
    const ids = out.split('\n').map(l => l.trim()).filter(l => /^[\w.-]+\/\S+$/.test(l));
    if (ids.length) ocModelCache = { at: Date.now(), ids };
  } catch {}
  return ocModelCache.ids;
};
const OC_GROUPS = { 'opencode-go': 'Go plan', opencode: 'OpenCode Zen' };
// The name each provider shows in the OpenCode screen, after the model in the prompt footer.
const OC_PROVIDER_LABEL = { 'opencode-go': 'OpenCode Go', opencode: 'OpenCode' };
// The effort levels of OpenCode are "variants". Not every model has them.
const OC_VARIANTS = ['none', 'low', 'medium', 'high', 'xhigh', 'max'];
const ocModelNames = new Map(); // "provider/model" -> the name on the screen
const ocChosen = new Map(); // session -> the model and effort picked in the app, until OpenCode reports its own
const ocSleep = ms => new Promise(r => setTimeout(r, ms));

/** Opens one of the OpenCode lists (`/models`, `/variants`) in the window and waits until its title shows. */
async function ocOpenList(session, command, title) {
  let now = await screen(session);
  if (now.includes(title)) return; // the list is open already
  if (/Select (?:model|variant|agent)\s+esc/.test(now)) {
    // Another list is open: close it first, or the command would be typed into its search box.
    await tmux('send-keys', '-t', session, 'Escape');
    await ocSleep(400);
    now = await screen(session);
  }
  if (screenState(now).busy) throw new Error('Wait until OpenCode has finished its answer');
  await send(session, command);
  for (let i = 0; i < 24; i++) {
    await ocSleep(250);
    const text = await screen(session);
    if (text.includes(title)) return;
    if (/No variants available/.test(text)) {
      await tmux('send-keys', '-t', session, 'Escape');
      throw new Error('This model has no effort levels');
    }
  }
  throw new Error('OpenCode did not open its list');
}

/** Types [query] into the search box of the open list and takes the first match. [down] takes a later one. */
async function ocPick(session, query, down = 0) {
  await tmux('send-keys', '-t', session, '-l', query);
  await ocSleep(500);
  for (let i = 0; i < down; i++) await tmux('send-keys', '-t', session, 'Down');
  await tmux('send-keys', '-t', session, 'Enter');
  await ocSleep(600);
}

async function ocSwitchModel(session, id) {
  const [provider, ...rest] = id.split('/');
  const name = ocModelNames.get(id) || rest.join('/');
  const label = OC_PROVIDER_LABEL[provider];
  // The footer of the prompt names the model and its provider. A model name can exist under two providers: if the
  // first match has the other provider, the second match is the one.
  for (const down of [0, 1]) {
    await ocOpenList(session, '/models', 'Select model');
    await ocPick(session, name, down);
    const text = await screen(session);
    const foot = text.split('\n').find(l => /^\s*┃\s+(?:Build|Plan)\b/.test(l)) || '';
    if (foot.includes(name) && (!label || foot.includes(label))) {
      ocChosen.set(session, { modelId: id, model: name, effort: null });
      // OpenCode may open its variant list after a model with variants: the effort has its own control, so close it.
      if ((await screen(session)).includes('Select variant')) await tmux('send-keys', '-t', session, 'Escape');
      return;
    }
  }
  throw new Error('OpenCode did not take that model');
}

async function ocSwitchEffort(session, level) {
  if (level !== 'default' && !OC_VARIANTS.includes(level)) throw new Error(`unknown effort: ${level}`);
  await ocOpenList(session, '/variants', 'Select variant');
  await ocPick(session, level);
  const c = ocChosen.get(session);
  if (c) c.effort = level === 'default' ? null : level;
  else ocChosen.set(session, { modelId: null, model: null, effort: level === 'default' ? null : level });
}

async function modelList(harness) {
  if (harness === 'opencode') {
    const ids = await ocModelIds();
    if (ids) {
      // Names and notes come from the public model list when it knows the model.
      const known = new Map((await goModels()).filter(m => m.provider).map(m => [`${m.provider}/${m.id}`, m]));
      const list = ids.map(id => {
        const m = known.get(id);
        const [provider, ...rest] = id.split('/');
        ocModelNames.set(id, m?.name || rest.join('/'));
        return { id, name: m?.name || rest.join('/'), group: m?.group === 'Free' ? 'Free' : (OC_GROUPS[provider] || provider), note: m?.note || '', usable: true, provider };
      }).sort((a, b) => (a.group === b.group ? 0 : a.group === 'Free' ? -1 : b.group === 'Free' ? 1 : a.group.localeCompare(b.group)));
      return { list, efforts: ['default', ...OC_VARIANTS], ready: true, info: 'The models of the accounts you connected, and the free models. Connect more in Settings, OpenCode accounts.' };
    }
    const list = (await goModels()).filter(m => m.provider).map(m => ({ ...m, id: `${m.provider}/${m.id}`, usable: true }));
    return { list, efforts: OC_EFFORTS, ready: goReady(), info: OPENCODE_INFO };
  }
  if (harness === 'opencodeGO') return { list: await goModels(), efforts: EFFORTS, ready: goReady(), info: GO_INFO };
  if (harness === 'codex') {
    const go = goReady() ? (await goModels()).filter(m => m.group !== 'Free').map(m => ({ ...m, usable: true })) : [];
    return { list: [...codexOwnModels(), ...go], efforts: CODEX_EFFORTS, ready: true, info: 'Codex models need your Codex sign-in. OpenCode Go models run in Codex (OpenCode translates them) and need a Go key.' };
  }
  if (harness === 'openrouter') return { list: orReady() ? await orModels() : [], efforts: EFFORTS, ready: orReady(), info: 'Free OpenRouter models that can call tools. Set the OpenRouter key in Settings.' };
  if (harness === 'pi') {
    const list = piInstalled() ? await piModels() : [];
    return { list, efforts: PI_EFFORTS, ready: list.length > 0, info: 'Set a key for a provider in Settings, section Pi providers.' };
  }
  if (harness === 'local') return { list: readyModels().map(([id, m]) => ({ id, name: `${m.name}${m.gpu ? ' (GPU in Termux)' : ''}` })), efforts: PI_EFFORTS, ready: readyModels().length > 0 };
  if (isClaude(harness)) return { list: CLAUDE_MODELS, efforts: EFFORTS, ready: true };
  return { list: [], efforts: [], ready: true };
}

// `/model` also saves the model as the default for new sessions, as in the terminal.
async function switchModel(session, model) {
  if (!/^[\w./:-]{1,100}$/.test(model || '')) throw new Error('bad model name');
  const window = (await tmux('display-message', '-p', '-t', session, '#{window_name}')).trim();
  if (window === 'opencode') return ocSwitchModel(session, model);
  if (window === 'codex') return codexSwitch(session, model, null);
  return send(session, `/model ${model}`);
}

// Follows one window: its transcript (new lines only) and its status JSON. Calls send with app messages.
function reader(send, images) {
  let key = '', file, offset = 0, rest = '', statusMtime = 0, sentUsage;
  let statusTranscript; // transcript_path from the status JSON: the file exists only after the first message. Undefined: no status file.
  return function check(session, harness, cwd) {
    const pi = isPi(harness);
    const oc = harness === 'opencode';
    const cx = harness === 'codex';
    if (!session || !(pi || isClaude(harness) || oc || cx)) {
      if (key !== '-') { key = '-'; file = null; send({ t: 'chat', reset: true, items: [], available: false }); send({ t: 'usage', usage: null }); }
      return;
    }
    if (oc) {
      // A new OpenCode window shows no usage or model of the window before it.
      if (key !== `${session}.${harness}`) {
        key = `${session}.${harness}`;
        ocState.get(key)?.sent?.delete(send);
        send({ t: 'usage', usage: null }); send({ t: 'chat', reset: true, items: [], available: true });
      }
      opencodeRead(send, session, cwd);
      return;
    }
    if (cx) {
      const k2 = `${session}.codex`;
      if (k2 !== key) { key = k2; file = undefined; sentUsage = undefined; send({ t: 'usage', usage: null }); }
      const want = codexResumeFile(cxResume.get(session)) || newestCodexSession(cwd, (createdAt.get(session) || 0) - 5000);
      if (want) {
        let usage = codexUsage(want);
        // The model picked in the app shows until a new turn reports its own.
        const c = cxChosen.get(session);
        if (c && usage) {
          const reported = `${usage.modelId}|${usage.effort}`;
          c.base ??= reported;
          if (reported !== c.base) cxChosen.delete(session);
          else usage = { ...usage, ...(c.modelId ? { modelId: c.modelId, model: c.modelId } : {}), effort: c.effort ?? usage.effort };
        }
        const sig = JSON.stringify(usage);
        if (usage) cxLast.set(session, usage);
        if (usage && sig !== sentUsage) { sentUsage = sig; send({ t: 'usage', usage }); }
      }
      return follow(want, codexItems);
    }
    const k = `${session}.${harness}`;
    if (k !== key) { key = k; file = undefined; statusMtime = 0; statusTranscript = undefined; sentUsage = undefined; send({ t: 'usage', usage: null }); }

    let status = null;
    const sf = statusFile(session, harness);
    if (pi) {
      piBridge(`${sf}.pisock`);
      const base = piUsage.get(`${sf}.pisock`);
      const spent = piCost.get(`${sf}.pisock`);
      const usage = base && spent ? { ...base, cost: spent.cost, tokens: spent.tokens } : base;
      const sig = JSON.stringify(usage);
      if (usage && sig !== sentUsage) { sentUsage = sig; send({ t: 'usage', usage }); }
      const pending = piLivePending.get(`${sf}.pisock`);
      const thinking = piThinkPending.get(`${sf}.pisock`);
      if (thinking != null) send({ t: 'chat', items: [{ id: 'live-think', kind: 'thinking', text: thinking }] });
      if (pending != null) send({ t: 'chat', items: [{ id: 'live', kind: 'text', text: pending }] });
      const piFile = newestPiSession(`${sf}.pi`);
      return follow(piFile, line => { piAddCost(`${sf}.pisock`, piFile, line); return piItems(line); });
    }
    try {
      const m = statSync(sf).mtimeMs;
      if (m !== statusMtime) { statusMtime = m; status = readJson(sf); }
    } catch {}
    if (status) statusTranscript = status.transcript_path || null;
    if (status?.model) {
      send({ t: 'usage', usage: {
        fiveHour: status.rate_limits?.five_hour || null,
        sevenDay: status.rate_limits?.seven_day || null,
        context: status.context_window || null,
        model: status.model?.display_name || null,
        modelId: status.model?.id || null,
        effort: status.model?.id?.startsWith('claude-') ? status.effort?.level || null : null, // other models ignore it
      } });
    }

    return follow(statusTranscript !== undefined
      ? (statusTranscript && existsSync(statusTranscript) ? statusTranscript : null)
      : (file && existsSync(file) ? file : newestTranscript(cwd, CONFIG_DIR(harness))), line => chatItems(line, images));
  };

  // Sends the new items of [want], or all of them after a change of file.
  function follow(want, parse) {
    if (want !== file) {
      file = want; offset = 0; rest = '';
      const items = file ? readNew(parse) : [];
      send({ t: 'chat', reset: true, items: items.slice(-MAX_HISTORY), available: true });
      return;
    }
    if (!file) return;
    const items = readNew(parse);
    if (items.length) send({ t: 'chat', items });
  }

  // Reads the bytes after offset. A part line waits for the next check.
  function readNew(parse) {
    let size;
    try { size = statSync(file).size; } catch { return []; }
    if (size < offset) { offset = 0; rest = ''; }
    if (size === offset) return [];
    const fd = openSync(file, 'r');
    const buf = Buffer.alloc(size - offset);
    try { readSync(fd, buf, 0, buf.length, offset); } finally { closeSync(fd); }
    offset = size;
    const lines = (rest + buf.toString('utf8')).split('\n');
    rest = lines.pop();
    return lines.flatMap(parse);
  }
}

// Slash commands for the chat box hints: the Claude Code built-ins, then skills and command files.
const BUILTIN = [
  ['clear', 'Start a new conversation'], ['compact', 'Summarise the conversation to free context'],
  ['context', 'Show the context use'], ['model', 'Change the model'], ['effort', 'Change the effort level'],
  ['usage', 'Show the plan usage limits'], ['cost', 'Show the cost of this session'], ['resume', 'Open an earlier conversation'],
  ['rewind', 'Go back to an earlier point'], ['init', 'Write a CLAUDE.md for this project'], ['review', 'Review a pull request'],
  ['memory', 'Edit the memory files'], ['config', 'Open the settings'], ['status', 'Show the version, model and account'],
  ['agents', 'Manage subagents'], ['mcp', 'Manage MCP servers'], ['permissions', 'Manage tool permissions'],
  ['hooks', 'Manage hooks'], ['export', 'Export the conversation'], ['add-dir', 'Add a working folder'],
  ['doctor', 'Check the installation'], ['login', 'Sign in'], ['logout', 'Sign out'], ['help', 'Show help'],
].map(([name, description]) => ({ name, description }));

// The description line from the frontmatter of a SKILL.md or command file.
function described(path) {
  try {
    const m = readFileSync(path, 'utf8').match(/^---\n([\s\S]*?)\n---/);
    return m?.[1].match(/^description:\s*(.*)$/m)?.[1].replace(/^["']|["']$/g, '') || '';
  } catch { return ''; }
}

// pi built-ins (from the pi README) and OpenCode built-ins. Their windows take these, not the Claude Code ones.
const PI_COMMANDS = [
  ['model', 'Switch models'], ['settings', 'Thinking level, theme, message delivery'], ['resume', 'Pick from previous sessions'],
  ['new', 'Start a new session'], ['name', 'Set the session name'], ['session', 'Show session info'],
  ['tree', 'Jump to any point and continue from there'], ['fork', 'New session from an earlier message'],
  ['clone', 'Copy the current branch into a new session'], ['compact', 'Summarise the context to free space'],
  ['copy', 'Copy the last reply'], ['export', 'Export the session to HTML'], ['share', 'Upload as a private gist'],
  ['reload', 'Reload extensions, skills and prompts'], ['hotkeys', 'Show the keyboard shortcuts'],
  ['login', 'Sign in'], ['logout', 'Sign out'], ['quit', 'Quit pi'],
].map(([name, description]) => ({ name, description }));
const OPENCODE_COMMANDS = [
  ['models', 'Change the model'], ['new', 'Start a new session'], ['sessions', 'Open an earlier session'],
  ['compact', 'Summarise the session to free context'], ['undo', 'Undo the last message and file changes'],
  ['redo', 'Redo an undone message'], ['share', 'Share the session'], ['unshare', 'Stop sharing'],
  ['export', 'Export the session'], ['init', 'Write an AGENTS.md for this project'], ['details', 'Show or hide tool details'],
  ['thinking', 'Show or hide the thinking'], ['themes', 'Change the theme'], ['connect', 'Add a provider'],
  ['editor', 'Write the message in an editor'], ['help', 'Show help'], ['exit', 'Quit OpenCode'],
].map(([name, description]) => ({ name, description }));

// The slash commands of the window in front. A shell has none.
function commands(cwd, harness) {
  if (isPi(harness)) return PI_COMMANDS;
  if (harness === 'opencode') return OPENCODE_COMMANDS;
  if (harness === 'shell' || harness === 'codex') return [];
  const list = [...BUILTIN];
  const dirs = [join(HOME, '.claude'), ...(cwd ? [join(cwd, '.claude')] : [])];
  for (const d of dirs) {
    for (const name of safeList(join(d, 'skills'))) {
      const f = join(d, 'skills', name, 'SKILL.md');
      if (existsSync(f)) list.push({ name, description: described(f) });
    }
    for (const f of safeList(join(d, 'commands')).filter(f => f.endsWith('.md'))) {
      list.push({ name: f.slice(0, -3), description: described(join(d, 'commands', f)) });
    }
  }
  return list;
}

function safeList(dir) {
  try { return readdirSync(dir); } catch { return []; }
}

const sessionPath = async s => (await tmux('display', '-p', '-t', s, '#{session_path}')).trim();

const IMAGE_TYPES = { png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg', gif: 'image/gif', webp: 'image/webp', bmp: 'image/bmp' };
const MAX_IMAGE = 15 * 1024 * 1024;

// An image from the transcript ("tx:<id>"), or an image file named in a reply, relative to the session folder.
async function image(src, images, session) {
  if (src?.startsWith('tx:')) {
    const img = images.get(src.slice(3));
    if (!img) throw new Error('image no longer in memory');
    return img;
  }
  const mime = IMAGE_TYPES[(src || '').split('.').pop().toLowerCase()];
  if (!mime) throw new Error('not an image file');
  const path = src.startsWith('/') ? src : join(session ? await sessionPath(session) : HOME, src.replace(/^~\//, HOME + '/'));
  const file = src.startsWith('~/') ? join(HOME, src.slice(2)) : path;
  if (statSync(file).size > MAX_IMAGE) throw new Error('image larger than 15 MB');
  return { mime, data: readFileSync(file).toString('base64') };
}

// Picks option `index` of the choice on the screen: arrow keys from the selected option, then Enter.
async function answer(session, index) {
  const text = await screen(session);
  const prompt = parsePrompt(text) || opencodeNews(text);
  if (!prompt) throw new Error('no question on the screen');
  if (prompt.escape) return tmux('send-keys', '-t', session, 'Escape');
  if (!(index >= 0 && index < prompt.options.length)) throw new Error('no such option');
  const moves = index - prompt.selected;
  for (let i = 0; i < Math.abs(moves); i++) await tmux('send-keys', '-t', session, moves > 0 ? 'Down' : 'Up');
  await tmux('send-keys', '-t', session, 'Enter');
}

// Presses Shift+Tab until the screen shows the wanted permission mode. The cycle has at most 5 modes.
async function setMode(session, mode) {
  if (!PERMISSION_MODES.includes(mode)) throw new Error(`unknown permission mode: ${mode}`);
  for (let i = 0; i < 6; i++) {
    if (screenState(await screen(session)).mode === mode) return;
    await tmux('send-keys', '-t', session, 'BTab');
    await new Promise(r => setTimeout(r, 300));
  }
  throw new Error(mode === 'bypassPermissions'
    ? 'Bypass permissions is not in the cycle. Turn on "Allow bypass permissions" in Settings, then start a new window.'
    : `The session has no ${mode} mode`);
}

// Alerts for the app notifications: a session that finished its work, or one that waits for an answer.
// "Finished" comes from the Stop hook, which adds a line to `<status file>.events`.
function watchSessions() {
  const last = new Map(); // session name -> { events, prompt, busy }
  let shape = null;
  // The first look runs at once: a session that starts before the first timer tick is a change too.
  sessions().then(all => { if (shape === null) shape = all.map(s => `${s.name}:${s.window}`).sort().join(','); }, () => {});
  setInterval(async () => {
    const all = await sessions();
    // A session that another client started or ended (an agent, another device) must reach every open app.
    const now = all.map(s => `${s.name}:${s.window}`).sort().join(',');
    if (shape !== null && now !== shape && clients.size) for (const reply of clients) reply({ t: 'sessions', list: all, harness: harnessList() });
    shape = now;
    for (const s of all) {
      const was = last.get(s.name) || { events: -1, prompt: '', busy: false };
      let events = 0;
      try { events = statSync(statusFile(s.name, s.window) + '.events').size; } catch {}
      const prompt = s.prompt ? JSON.stringify([s.prompt.question, s.prompt.options]) : '';
      // Codex has no Stop hook: its screen going from busy to idle is the end of a turn.
      const codexDone = s.window === 'codex' && was.busy && !s.busy && !s.prompt;
      if ((was.events >= 0 && events > was.events && !s.prompt) || codexDone) {
        alert({ session: s.name, kind: 'done', title: s.title.replace(/^[^\p{L}\p{N}]+\s*/u, ''), text: `${s.window} finished in ${basename(s.path)}` });
      }
      if (prompt && prompt !== was.prompt) {
        alert({ session: s.name, kind: 'waiting', title: s.prompt.question || 'A question', text: `${s.window} waits in ${basename(s.path)}` });
      }
      last.set(s.name, { events, prompt, busy: s.busy });
    }
  }, 1500);
}

// Plan limits from the endpoint of Claude Code's /usage, with the user's own Claude login on this device.
// The status line has the limits only from the last reply; this shows use from other devices too.
const USAGE_URL = 'https://api.anthropic.com/api/oauth/usage';
let limits = null;

async function planLimits() {
  const oauth = readJson(join(HOME, '.claude', '.credentials.json')).claudeAiOauth;
  if (!oauth?.accessToken || oauth.expiresAt < Date.now()) return null; // Claude Code renews it while it runs
  const r = await fetch(USAGE_URL, {
    headers: { Authorization: `Bearer ${oauth.accessToken}`, 'anthropic-beta': 'oauth-2025-04-20', 'User-Agent': 'meowtty-agentd' },
    signal: AbortSignal.timeout(10_000),
  });
  if (!r.ok) return null;
  const u = await r.json();
  const limit = x => x && { used_percentage: x.utilization, resets_at: Math.floor(Date.parse(x.resets_at) / 1000) };
  return { fiveHour: limit(u.five_hour), sevenDay: limit(u.seven_day) };
}

// Every 30 s while an app is connected. Returns the check, so a new connection gets fresh limits at once.
function watchLimits() {
  const check = async () => {
    if (!clients.size) return;
    try {
      const l = await planLimits();
      if (l) { limits = l; for (const reply of clients) reply({ t: 'limits', ...l }); }
    } catch {} // offline: keep the last limits
  };
  setInterval(check, 30_000);
  return check;
}

function alert(a) {
  for (const reply of clients) reply({ t: 'alert', ...a });
}

function run(cmd, args, opts = {}) {
  return new Promise((resolve, reject) => {
    execFile(cmd, args, { maxBuffer: 8 * 1024 * 1024, ...opts }, (err, out, errOut) =>
      err ? reject(new Error(errOut.trim() || err.message)) : resolve(out));
  });
}

// A model server runs only while a window uses it. Two empty checks in a row stop it: the server starts before its window does.
const idleLocal = new Map();
const alive = async pattern => { try { await run('pgrep', ['-f', '--', pattern]); return true; } catch { return false; } };
async function reapLocal(force) {
  for (const [id] of LOCAL_ENTRIES) {
    if (!(await alive(`--alias ${id} `))) { idleLocal.delete(id); continue; }
    if (await alive(`--provider local-${id} `)) { idleLocal.delete(id); continue; }
    if (force || idleLocal.get(id)) { idleLocal.delete(id); run('pkill', ['-f', '--', `--alias ${id} `]).catch(() => {}); } else idleLocal.set(id, true);
  }
}
// OpenCode starts a background service of its own. It stops when no window runs OpenCode.
async function reapOpenCode(force) {
  let list = '';
  try { list = await run('pgrep', ['-af', 'opencode']); } catch { idleLocal.delete('opencode'); return; }
  const lines = list.split('\n').filter(l => l && !/pgrep/.test(l));
  if (!lines.some(l => /opencode serve --service/.test(l))) return idleLocal.delete('opencode');
  if (lines.some(l => !/opencode serve --service/.test(l))) return idleLocal.delete('opencode');
  if (force || idleLocal.get('opencode')) { idleLocal.delete('opencode'); run('opencode', ['service', 'stop'], { env: ocEnv() }).catch(() => {}); } else idleLocal.set('opencode', true);
}
const reapAll = force => Promise.all([reapLocal(force), reapOpenCode(force)]).catch(() => {});
setInterval(() => reapAll(), 15_000).unref();

// Branch and the count of changed files, from one `git status` call.
async function gitState(path) {
  if (!existsSync(join(path, '.git'))) return null;
  try {
    const lines = (await run('git', ['-C', path, 'status', '--porcelain=v1', '-b'])).split('\n').filter(Boolean);
    const branch = lines[0].replace(/^## /, '').split('...')[0].replace(/^No commits yet on /, '');
    return { branch, changed: lines.length - 1 };
  } catch { return null; }
}

async function projects() {
  mkdirSync(PROJECTS, { recursive: true });
  const dirs = readdirSync(PROJECTS, { withFileTypes: true }).filter(d => d.isDirectory() && !d.name.startsWith('.'));
  const list = await Promise.all(dirs.map(async d => {
    const path = join(PROJECTS, d.name);
    return { name: d.name, path, git: await gitState(path), modified: statSync(path).mtimeMs };
  }));
  return list.sort((a, b) => b.modified - a.modified);
}

// A folder made or removed in ~/projects, by the app or by an agent, reaches every open app.
function watchProjects() {
  mkdirSync(PROJECTS, { recursive: true });
  let timer = null;
  watch(PROJECTS, () => {
    clearTimeout(timer);
    timer = setTimeout(async () => {
      const list = await projects();
      for (const reply of clients) reply({ t: 'projects', list });
    }, 300);
  });
}

function projectPath(name) {
  if (!PROJECT_NAME.test(name || '')) throw new Error('A project name uses letters, digits, ".", "_" and "-" only');
  return join(PROJECTS, name);
}

// Trash moves the folder out of ~/projects. Nothing is deleted.
function trashProject(name) {
  const path = projectPath(name);
  if (!existsSync(path)) throw new Error(`no project ${name}`);
  mkdirSync(TRASH, { recursive: true });
  const to = join(TRASH, `${name}-${new Date().toISOString().replace(/[:.]/g, '-')}`);
  renameSync(path, to);
  return to;
}

function serve(key, checkLimits) {
  const wss = new WebSocketServer({ host: '127.0.0.1', port: PORT });
  wss.on('connection', (ws, req) => {
    if (new URL(req.url, 'http://x').searchParams.get('token') !== key) return ws.close(4001, 'bad token');
    let term = null; // the PTY of `tmux attach` for this connection
    let session = null;
    let lastStatus = '';
    let window = null; // the active window of the attached session, from the last status
    let cwd = null;

    const reply = msg => ws.readyState === ws.OPEN && ws.send(JSON.stringify(msg));
    clients.add(reply);
    if (limits) reply({ t: 'limits', ...limits });
    checkLimits();
    const detach = () => { if (term) { term.removeAllListeners?.(); term.kill(); term = null; } if (session) sessionReply.delete(session); };

    const tick = setInterval(async () => {
      if (!session) return;
      const s = (await sessions()).find(x => x.name === session);
      window = s?.window || null;
      cwd = s?.path || null;
      const status = JSON.stringify(s || null);
      if (status !== lastStatus) { lastStatus = status; reply({ t: 'status', session: s || null }); }
    }, 1000);

    // The transcript changes fast while Claude works: check it more often than the session status.
    const images = new Map(); // image blocks of this connection's transcript, by id
    const readChat = reader(reply, images);
    const chatTick = setInterval(() => { if (session && window) readChat(session, window, cwd); }, 200);

    const handlers = {
      list: async () => reply({ t: 'sessions', list: await sessions(), harness: harnessList() }),
      new: async m => reply({ t: 'created', session: await newSession(m) }),
      attach: async m => {
        detach();
        session = m.session;
        if (session) sessionReply.set(session, reply);
        lastStatus = '';
        window = null;
        term = pty.spawn('tmux', ['-L', SOCK, 'attach', '-t', session], {
          name: 'xterm-256color', cols: m.cols || 80, rows: m.rows || 24, cwd: HOME, env: process.env,
        });
        const t = term;
        t.onData(d => ws.readyState === ws.OPEN && ws.send(Buffer.from(d, 'utf8'), { binary: true }));
        t.onExit(() => { if (term === t) { term = null; reply({ t: 'detached', session }); } });
      },
      resize: m => term?.resize(m.cols, m.rows),
      window: m => selectWindow(m.session || session, m.harness, m),
      answer: m => answer(m.session || session, m.index),
      back: m => tmux('send-keys', '-t', m.session || session, 'Escape'), // a screen that has a Back: the Codex sign-in
      mode: m => setMode(m.session || session, m.mode),
      send: m => send(m.session || session, m.text),
      stop: m => tmux('send-keys', '-t', m.session || session, 'Escape'),
      capture: async m => reply({
        t: 'capture',
        text: (await tmux('capture-pane', '-p', '-J', '-S', `-${m.lines || 2000}`, '-t', m.session || session)).trimEnd(),
      }),
      upload: async m => reply({ t: 'uploaded', path: await upload(m.session || session, m.name, m.data) }),
      projects: async () => reply({ t: 'projects', list: await projects() }),
      history: async () => reply({ t: 'history', list: await withOpenCodeChats(chatHistory()) }),
      repos: async () => reply({
        t: 'repos',
        list: JSON.parse(await run('gh', ['repo', 'list', '--limit', '200', '--json', 'nameWithOwner,isPrivate,description,updatedAt'])),
      }),
      'project-clone': async m => {
        if (!REPO.test(m.repo || '')) throw new Error('A repo is owner/name');
        const path = projectPath(m.repo.split('/')[1]);
        if (existsSync(path)) throw new Error(`${basename(path)} exists already`);
        await run('gh', ['repo', 'clone', m.repo, path]);
        reply({ t: 'cloned', name: basename(path) });
      },
      'project-new': async m => {
        const path = projectPath(m.name);
        if (existsSync(path)) throw new Error(`${m.name} exists already`);
        mkdirSync(path);
        await run('git', ['init', '-q', '-b', 'main', path]);
      },
      ls: m => reply({ t: 'dir', ...listDir(m.path) }),
      cat: m => reply({ t: 'file', ...readTextFile(m.path) }),
      // Resolves a path that an agent named in a reply (relative to the session folder, ~ or absolute, with an optional :line).
      open: m => {
        const raw = String(m.path || '').replace(/:\d+(?::\d+)?$/, '');
        const base = m.cwd ? resolve(HOME, m.cwd) : HOME;
        const full = raw.startsWith('~/') ? join(HOME, raw.slice(2)) : raw === '~' ? HOME : resolve(base, raw);
        let st;
        try { st = statSync(full); } catch { throw new Error(`${raw} does not exist`); }
        reply({ t: 'opened', path: full, dir: st.isDirectory() });
      },
      'project-trash': m => {
        const to = trashProject(m.name);
        reply({ t: 'trashed', name: m.name, to });
      },
      commands: async () => reply({ t: 'commands', list: commands(session ? await sessionPath(session) : null, window) }),
      image: async m => {
        try { reply({ t: 'image', src: m.src, ...(await image(m.src, images, session)) }); }
        catch (e) { reply({ t: 'image', src: m.src, error: e.message }); }
      },
      'local-status': () => LOCAL_ENTRIES.forEach(([id]) => reply({ t: 'local', ...localStatus(id) })),
      'local-stats': async () => { for (const [id] of readyModels()) { const st = await localStats(id); localStatsCache.set(id, st); reply({ t: 'local-stats', ...st }); } },
      agents: async () => reply({ t: 'agents', list: await agentList() }),
      system: () => reply({ t: 'system', running: !!sysUpdate, line: sysUpdate?.line || '', error: sysError }),
      'system-update': () => { systemUpdate(); },
      'agent-install': m => agentRun(m.id, 'install'),
      'oc-auth-start': async m => { await ocAuthStart(m.action || 'login', m.target || ''); await new Promise(r => setTimeout(r, 1500)); reply({ t: 'ocauth-state', ...(await ocAuthRead()) }); },
      'oc-auth-state': async () => {
        const st = await ocAuthRead();
        if (st.kind === 'done') ocModelCache = { at: 0, ids: null };
        reply({ t: 'ocauth-state', ...st });
      },
      'oc-auth-choose': async m => {
        const st = await ocAuthRead();
        if (st.kind !== 'choice' || !(m.index >= 0 && m.index < st.options.length)) throw new Error('no such option');
        const moves = m.index - st.selected;
        for (let i = 0; i < Math.abs(moves); i++) await tmux('send-keys', '-t', OC_AUTH, moves > 0 ? 'Down' : 'Up');
        await tmux('send-keys', '-t', OC_AUTH, 'Enter');
      },
      'oc-auth-text': async m => {
        await tmux('send-keys', '-t', OC_AUTH, '-l', String(m.text ?? '').slice(0, 4000));
        await tmux('send-keys', '-t', OC_AUTH, 'Enter');
      },
      'oc-auth-cancel': async () => { await tmux('kill-session', '-t', OC_AUTH).catch(() => {}); },
      'oc-auth-list': async () => {
        let out = '';
        try { out = await run('sh', ['-c', `${OC_PATH}; opencode auth list 2>&1`], { timeout: 20000 }); } catch (e) { out = String(e.message || ''); }
        reply({ t: 'ocauth-list', lines: out.split('\n').map(l => l.replace(/\x1b\[[0-9;]*m/g, '').replace(/^[│◇◆└┌●○\s]+/, '').trim()).filter(Boolean).slice(0, 40) });
      },
      'agent-remove': m => agentRun(m.id, 'remove'),
      accounts: async () => reply({ t: 'accounts', list: await accountList() }),
      'account-login': m => { if (m.id !== 'github') throw new Error('Only GitHub has a browser code'); githubLogin(); },
      'account-token': m => tokenLogin(m.id, m.token),
      'account-logout': m => accountLogout(m.id),
      'account-cancel': m => { acct[m.id].state = 'idle'; acctProc[m.id]?.kill(); Object.assign(acct[m.id], { code: null }); return tellAccounts(); },
      'account-install': () => { installGitCli(); },
      'pi-status': () => reply(piStatus()),
      'pi-install': () => { installPi(); reply(piStatus()); },
      'pi-key': m => { savePiKey(m.provider, m.key); tellPi(); },
      'local-install': m => { installLocal(m.model); reply({ t: 'local', ...localStatus(m.model) }); },
      shells: async () => reply({ t: 'shells', list: await shells() }),
      models: async m => reply({ t: 'models', harness: m.harness, ...(await modelList(m.harness)) }),
      model: m => switchModel(m.session || session, m.model),
      effort: async m => {
        const win = (await tmux('display-message', '-p', '-t', m.session || session, '#{window_name}')).trim();
        if (win === 'opencode') return ocSwitchEffort(m.session || session, m.level);
        if (win === 'codex') return codexSwitch(m.session || session, null, m.level);
        if (isPi(window)) {
          if (!PI_EFFORTS.includes(m.level)) throw new Error(`unknown thinking level: ${m.level}`);
          return piSend(`${statusFile(m.session || session, window)}.pisock`, { t: 'thinking', level: m.level });
        }
        if (!EFFORTS.includes(m.level)) throw new Error(`unknown effort: ${m.level}`);
        return send(m.session || session, `/effort ${m.level}`);
      },
      'openrouter-key': async m => {
        saveOrKey(m.key || '');
        reply({ t: 'models', harness: 'openrouter', ...(await modelList('openrouter')) });
        tellPi();
      },
      'go-key': async m => {
        saveGoKey(m.key);
        for (const h of ['opencodeGO', 'opencode']) reply({ t: 'models', harness: h, ...(await modelList(h)) });
      },
      kill: async m => { await tmux('kill-session', '-t', m.session); reply({ t: 'killed', session: m.session }); setTimeout(() => reapAll(true), 1500); },
    };

    ws.on('message', async (raw, isBinary) => {
      if (isBinary) return term?.write(raw.toString('utf8')); // keys from the terminal view
      let m;
      try { m = JSON.parse(raw); } catch { return reply({ t: 'error', error: 'bad json' }); }
      const h = handlers[m.t];
      if (!h) return reply({ t: 'error', id: m.id, error: `unknown message: ${m.t}` });
      try { await h(m); } catch (e) { reply({ t: 'error', id: m.id, error: e.message }); }
    });
    ws.on('close', () => { clients.delete(reply); clearInterval(tick); clearInterval(chatTick); detach(); });
  });
  wss.on('listening', () => console.log(`agentd on ws://127.0.0.1:${PORT}, token in ${join(CONF, 'token')}`));
}

await setup();
syncGoKey();
ensureGoProxyUrl();
startGoProxy({ port: GO_PROXY_PORT, anthropicUrl: GO_URL, chatUrl: GO_CHAT_URL, routeOf: goRoute, log: m => console.error(m) });
watchProjects();
watchSessions();
serve(token(), watchLimits());
