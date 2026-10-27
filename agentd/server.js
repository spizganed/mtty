// agentd: runs agent harnesses in tmux and serves them to the app over a loopback WebSocket.
// Text frames are JSON messages. Binary frames are terminal bytes in both directions.
import { execFile } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { existsSync, mkdirSync, readdirSync, readFileSync, renameSync, statSync, watch, writeFileSync } from 'node:fs';
import { homedir } from 'node:os';
import { basename, join } from 'node:path';
import { createRequire } from 'node:module';
import { WebSocketServer } from 'ws';

const require = createRequire(import.meta.url);
const pty = require('node-pty');

const HOME = homedir();
const CONF = join(HOME, '.config', 'purrminal');
const PORT = Number(process.env.PURRMINAL_PORT || 8765);
const SOCK = 'purrminal'; // own tmux server: `tmux -L purrminal attach` from a shell
const MAX_UPLOAD = 20 * 1024 * 1024;
const PROJECTS = join(HOME, 'projects');
const TRASH = join(HOME, '.local', 'share', 'purrminal', 'trash');
const PROJECT_NAME = /^[\w][\w.-]{0,63}$/;
const REPO = /^[\w.-]+\/[\w.-]+$/;
const clients = new Set(); // reply functions of the open connections

// A harness is a tmux window name and the command it runs. harness.json in CONF overrides these.
const HARNESS = {
  claude: 'claude',
  opencodeGO: 'CLAUDE_CONFIG_DIR=$HOME/.claude-go claude', // Claude Code on OpenCode Go models
  shell: process.env.SHELL || 'bash',
  ...readJson(join(CONF, 'harness.json')),
};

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
const SPINNER = /^\S\s+\S[^\n]*…\s+\(\d+[smh]/mu;

async function busy(session) {
  try { return SPINNER.test(await tmux('capture-pane', '-p', '-t', session)); } catch { return false; }
}

const FMT = '#{session_name}\t#{session_path}\t#{window_name}\t#{pane_title}\t#{session_attached}';

async function sessions() {
  let out;
  try { out = await tmux('list-sessions', '-F', FMT); } catch { return []; } // no server yet
  return Promise.all(out.trim().split('\n').filter(Boolean).map(async line => {
    const [name, path, window, title, attached] = line.split('\t');
    return { name, path, window, title, busy: await busy(name), attached: attached !== '0' };
  }));
}

async function setup() {
  // The options apply to the whole tmux server; start it with a session that ends at once.
  await tmux('start-server', ';', 'set', '-g', 'status', 'off', ';', 'set', '-g', 'escape-time', '0', ';',
    'set', '-g', 'history-limit', '50000', ';', 'set', '-g', 'mouse', 'on', ';',
    'set', '-g', 'default-terminal', 'tmux-256color', ';', 'set', '-g', 'focus-events', 'on', ';', 'set', '-g', 'exit-empty', 'off').catch(() => {});
}

async function newSession({ name, cwd, harness = 'claude' }) {
  const cmd = HARNESS[harness];
  if (!cmd) throw new Error(`unknown harness: ${harness}`);
  const dir = cwd || HOME;
  const id = (name || basename(dir) || 'home').replace(/[^\w-]/g, '-');
  await tmux('new-session', '-d', '-s', id, '-c', dir, '-n', harness, cmd);
  return id;
}

async function selectWindow(session, harness) {
  const names = (await tmux('list-windows', '-t', session, '-F', '#{window_name}')).split('\n');
  if (!names.includes(harness)) {
    const cmd = HARNESS[harness];
    if (!cmd) throw new Error(`unknown harness: ${harness}`);
    const dir = (await tmux('display', '-p', '-t', session, '#{session_path}')).trim();
    await tmux('new-window', '-t', session, '-c', dir, '-n', harness, cmd);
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

function run(cmd, args, opts = {}) {
  return new Promise((resolve, reject) => {
    execFile(cmd, args, { maxBuffer: 8 * 1024 * 1024, ...opts }, (err, out, errOut) =>
      err ? reject(new Error(errOut.trim() || err.message)) : resolve(out));
  });
}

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

function serve(key) {
  const wss = new WebSocketServer({ host: '127.0.0.1', port: PORT });
  wss.on('connection', (ws, req) => {
    if (new URL(req.url, 'http://x').searchParams.get('token') !== key) return ws.close(4001, 'bad token');
    let term = null; // the PTY of `tmux attach` for this connection
    let session = null;
    let lastStatus = '';

    const reply = msg => ws.readyState === ws.OPEN && ws.send(JSON.stringify(msg));
    clients.add(reply);
    const detach = () => { if (term) { term.removeAllListeners?.(); term.kill(); term = null; } };

    const tick = setInterval(async () => {
      if (!session) return;
      const s = (await sessions()).find(x => x.name === session);
      const status = JSON.stringify(s || null);
      if (status !== lastStatus) { lastStatus = status; reply({ t: 'status', session: s || null }); }
    }, 1000);

    const handlers = {
      list: async () => reply({ t: 'sessions', list: await sessions(), harness: Object.keys(HARNESS) }),
      new: async m => reply({ t: 'created', session: await newSession(m) }),
      attach: async m => {
        detach();
        session = m.session;
        lastStatus = '';
        term = pty.spawn('tmux', ['-L', SOCK, 'attach', '-t', session], {
          name: 'xterm-256color', cols: m.cols || 80, rows: m.rows || 24, cwd: HOME, env: process.env,
        });
        const t = term;
        t.onData(d => ws.readyState === ws.OPEN && ws.send(Buffer.from(d, 'utf8'), { binary: true }));
        t.onExit(() => { if (term === t) { term = null; reply({ t: 'detached', session }); } });
      },
      resize: m => term?.resize(m.cols, m.rows),
      window: m => selectWindow(m.session || session, m.harness),
      send: m => send(m.session || session, m.text),
      stop: m => tmux('send-keys', '-t', m.session || session, 'Escape'),
      capture: async m => reply({
        t: 'capture',
        text: (await tmux('capture-pane', '-p', '-J', '-S', `-${m.lines || 2000}`, '-t', m.session || session)).trimEnd(),
      }),
      upload: async m => reply({ t: 'uploaded', path: await upload(m.session || session, m.name, m.data) }),
      projects: async () => reply({ t: 'projects', list: await projects() }),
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
      'project-trash': m => {
        const to = trashProject(m.name);
        reply({ t: 'trashed', name: m.name, to });
      },
      kill: async m => { await tmux('kill-session', '-t', m.session); reply({ t: 'killed', session: m.session }); },
    };

    ws.on('message', async (raw, isBinary) => {
      if (isBinary) return term?.write(raw.toString('utf8')); // keys from the terminal view
      let m;
      try { m = JSON.parse(raw); } catch { return reply({ t: 'error', error: 'bad json' }); }
      const h = handlers[m.t];
      if (!h) return reply({ t: 'error', id: m.id, error: `unknown message: ${m.t}` });
      try { await h(m); } catch (e) { reply({ t: 'error', id: m.id, error: e.message }); }
    });
    ws.on('close', () => { clients.delete(reply); clearInterval(tick); detach(); });
  });
  wss.on('listening', () => console.log(`agentd on ws://127.0.0.1:${PORT}, token in ${join(CONF, 'token')}`));
}

await setup();
watchProjects();
serve(token());
