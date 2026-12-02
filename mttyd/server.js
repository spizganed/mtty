// mttyd: runs agent harnesses in tmux and serves them to the app over a loopback WebSocket.
// Text frames are JSON messages. Binary frames are terminal bytes in both directions.
import { execFile, spawn } from 'node:child_process';
import { createHash, randomBytes, randomUUID, timingSafeEqual } from 'node:crypto';
import { appendFileSync, chmodSync, closeSync, copyFileSync, cpSync, existsSync, fstatSync, lstatSync, mkdirSync, openSync, readdirSync, readFileSync, readSync, statfsSync, writeSync, ftruncateSync, realpathSync, renameSync, rmSync, statSync, symlinkSync, watch, writeFileSync } from 'node:fs';
import { createServer } from 'node:net';
import { createServer as createHttpServer } from 'node:http';
import { handle as phoneMcpHandle } from './mcp-phone.mjs';
import { cpus, homedir, hostname, tmpdir, totalmem } from 'node:os';
import { basename, dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createRequire } from 'node:module';
import { DatabaseSync } from 'node:sqlite';
import { addWorkspace, branchInfo, findRepos, loadWorkspaces, removeWorkspace, useBranch } from './workspaces.js';
import { WebSocketServer } from 'ws';
import { parseStyled, rowText } from './screen.js';
import { permissionCard } from './permission.js';
import { localCommand as slashAnswer, LOCAL_COMMANDS } from './local-commands.js';
import { SLASH as CODEX_SLASH } from './codex-bridge.mjs';
import { SLASH as OPENCODE_SLASH } from './opencode-bridge.mjs';
import { SLASH as AGY_SLASH } from './acp-bridge.mjs';
import { agySubagentSteps } from './agy-subagents.js';
import { delegateIdsIn, delegateSteps, findDelegate, listDelegates, stopDelegate } from './delegates.js';
import { controlRequest, jsonLine, permissionAnswer, cronTools, plainError, streamParser, userMessage } from './headless.js';
import { limitInfo, outputLog, loginScreenState, agyQuotaState, agyUsageJson, agyTranscript, ART, hermesGatewayNote, plainTitle, queuedNotice, queuedPrompt, subagentResult, taskNotice, CODEX_HIDDEN, ghostSuggestion, OC_PROVIDER_LABEL, SELECTOR, codexDone, codexItems, codexSpawnId, codexUsage, cut, indent, inputBox, ocAuthState, ocFooterModel, opencodeItems, opencodeNews, acpModelLabel, parsePiModelTable, parsePrompt, retryLine } from './parsers.js';
import { HEADLESS_NOTE, agyTerminalCommand, createHarnesses } from './harness.js';
import { createStorage } from './storage.js';
import { firstVersion, isNewer } from './storageinfo.js';
import { createTail, mergeByTime, runFailure } from './transcript.js';
import { connect as hostConnect, ensureHost, keyBytes } from './ptyhost-client.mjs';
import { envNotes, REACT_NOTES, TOOLS as NOTE_TOOLS, withBlock } from './notes.js';
import { projectIcon } from './projecticon.js';
import { claudeSeedUsage, claudeStatusUsage, codexShownUsage, headlessUsage, headlessWorking, piShownUsage, prettyModel, scopedWindows, seedLimits } from './usage.js';
import { fetchPlanUsage, overlayUsage, pickLimits, pollStep, statusSampleAt } from './planusage.js';
import { labelsIn, stepCount, updateScript } from './system-update.js';
import { createHuggingFace, hfEntry, hfModelId, hfParse } from './huggingface.js';
import { createLinkGate, createSessionStores, drainDue, pipeFresh, queueFileData, queuesFromFile, createSendChain, createCidMatcher, createDurableMaps } from './sessionstate.js';
import { resolveNamed } from './openpath.js';
import { closePipe, pipeReady, writePipe } from './fifo.js';
import * as gitWork from './git.js';
import { searchFiles } from './grepfiles.js';
import { configRequest } from './agent-config.mjs';
import { mcpRequest } from './mcp.mjs';
import { COMMAND_ONLY_AGENTS, isSkillFile, listSkills, setCommandOnly } from './skills.mjs';
import { createSentStore, IMAGE_MIME, withSentImages } from './attachments.js';
import { toolInput, toolName, withSubagentMarks } from './tools.js';
import { subagentStats } from './subagent-stats.js';
import { lineMessage, searchLines, snippet } from './search.js';
import { Worker } from 'node:worker_threads';
import { TMP_AGE_CLOSED, TMP_AGE_IDLE } from './tmpclean.js';
import { accumulate, createRecorder, newMinute, sampleOf, series as metricSeries, summary as metricSummary } from './metrics.js';
import { monitorEventLoopDelay } from 'node:perf_hooks';
import { createFakeProc, createTable, lower, memInfo, plan as procPlan, smallCores, stop as stopProc } from './procs.js';
import { TITLE_KINDS, needsTitle, parseTitle, titlePrompt } from './titles.js';
import { addUsage, lastDays, mergeDays, sumFacets, usageReader, dayOf } from './usagehistory.js';
import { cleanSchedule, isDue, nextRun } from './schedules.js';
import { createVoice } from './voice.js';
import { ensureFastNode } from './fastnode.js';
import { open as openFile } from 'node:fs/promises';
import { acpListedChats, agyLast, claudeLast, codexLast, firstCodexRollout, firstOpencodeChat, hermesFollow, opencodeLast, piLast, uniqueChats, claudeLastReply, claudeTurnOrigin, codexLastReply, agyFolders, agyTime } from './stores.js';
import { claudeProcesses, externalChats, procStart } from './external.js';
import { capsOf, isUnsupported, need, partOf } from './agents.js';
import { agentInstalled } from './installed.js';
import { createBusyHold, dialogGone, liveStep, hasDialogFoot, notifyStale, screenState as screenStateOf } from './livestate.js';
import { lastContext, estimate as estimateTokens } from './chatsize.js';
import { writeAtomic } from './atomic.js';
import { StringDecoder } from 'node:string_decoder';
import { entryOf, readOpen, saveOpen, toRestore } from './opensessions.js';
import { createFeed } from './chatfeed.js';

// The output of mttyd goes to files/logs/mttyd.log of the app (docs/LOGS.md). Each line gets the time, the level and the part,
// as the other logs of the app: "<UTC time> <I|W|E> mttyd: <text>". A stack keeps its own lines.
for (const [name, level] of [['log', 'I'], ['info', 'I'], ['warn', 'W'], ['error', 'E']]) {
  const write = console[name].bind(console);
  console[name] = (...args) => write(`${new Date().toISOString()} ${level} mttyd:`, ...args);
}
// node prints an ExperimentalWarning for node:sqlite at each start: noise in the log. Other warnings stay, as W lines.
process.removeAllListeners('warning');
process.on('warning', w => { if (w.name !== 'ExperimentalWarning') console.warn(w.stack || String(w)); });

// The key that makes a view the latest tmux client (see the start of the tmux server). An unused function key code.
const LATEST_KEY = '\x1b[9001~';

const require = createRequire(import.meta.url);
const pty = require('node-pty');

const HOME = homedir();
const CONF = join(HOME, '.config', 'mtty');
const PORT = Number(process.env.MTTY_PORT || 8767);
const SOCK = process.env.MTTY_SOCK || 'mtty'; // own tmux server: `tmux -L mtty attach` from a shell
const MAX_UPLOAD = 20 * 1024 * 1024;
const PROJECTS = join(HOME, 'projects');
const TRASH = join(HOME, '.local', 'share', 'mtty', 'trash');

const MAX_FILE = 1024 * 1024; // the Files viewer shows up to this much text: it draws lines lazily

// Files screen: a folder listing (folders first) and a text file. A path starts at HOME unless it is absolute.
function listDir(path) {
  const dir = resolve(HOME, (path || '.').replace(/^~(?=\/|$)/, '.'));
  const entries = readdirSync(dir, { withFileTypes: true }).map(e => {
    let size = 0, mtime = 0;
    try { const st = statSync(join(dir, e.name)); size = st.size; mtime = Math.round(st.mtimeMs); } catch {} // a dangling link has no size
    return { name: e.name, dir: e.isDirectory() || (e.isSymbolicLink() && isDir(join(dir, e.name))), size, mtime };
  });
  entries.sort((a, b) => b.dir - a.dir || a.name.localeCompare(b.name));
  return { path: dir, parent: dir === '/' ? null : dirname(dir), entries };
}

function isDir(p) { try { return statSync(p).isDirectory(); } catch { return false; } }

/** A path of the app: absolute, or from HOME (with or without ~). */
const homePath = p => resolve(HOME, String(p || '.').replace(/^~(?=\/|$)/, '.'));

/** A path of a reply is absolute, from the home folder (~/...), or relative to the folder of the session. */
async function filePath(p, session) {
  if (p.startsWith('/')) return p;
  if (p.startsWith('~/')) return join(HOME, p.slice(2));
  return join(session ? await sessionPath(session) : HOME, p);
}

async function readTextFile(path, session) {
  const file = await filePath(String(path || ''), session);
  const stat = statSync(file);
  if (!stat.isFile()) throw new Error(`${file} is not a file`); // a pipe would block the open
  const size = stat.size;
  const fd = openSync(file, 'r');
  const buf = Buffer.alloc(Math.min(size, MAX_FILE));
  try { readSync(fd, buf, 0, buf.length, 0); } finally { closeSync(fd); }
  const mtime = Math.round(stat.mtimeMs);
  if (buf.includes(0)) return { path: file, size, mtime, binary: true, text: '' };
  const text = buf.toString('utf8');
  // utf8 false: the bytes are not valid UTF-8 (or the cut split a character); the editor refuses such a file, its save would damage it.
  return { path: file, size, mtime, binary: false, truncated: size > MAX_FILE, utf8: Buffer.from(text, 'utf8').equals(buf), text };
}

/**
 * Saves the text of the file editor. [mtime] is the time of the file as the editor loaded it: a file that changed since
 * (an agent wrote it) is refused, so the save does not throw away the other change. The write goes to a temp file first.
 */
function saveTextFile(path, text, mtime) {
  // A link: write the file that it names, and keep the link.
  const file = realpathSync(homePath(path));
  const stat = statSync(file);
  if (!stat.isFile()) throw new Error(`${file} is not a file`);
  if (mtime && Math.round(stat.mtimeMs) !== mtime) throw new Error('The file changed after you opened it. Open it again, then edit.');
  if (typeof text !== 'string' || Buffer.byteLength(text) > MAX_FILE) throw new Error('The text is too long to save here.');
  const tmp = `${file}.mtty-save`;
  writeFileSync(tmp, text, { mode: stat.mode & 0o7777 });
  renameSync(tmp, file);
  return { path: file, mtime: Math.round(statSync(file).mtimeMs) };
}
const STATUS = join(HOME, '.cache', 'mtty', 'status'); // status line JSON of each Claude Code window
const PROJECT_NAME = /^[\w][\w.-]{0,63}$/;
const REPO = /^\w[\w.-]*\/[\w.-]+$/; // no leading "-": the name goes to gh as an argument
// The Maps of per-session state come from one place, so a session that ends is forgotten in one call.
const sessionStores = createSessionStores();
// Per-session state that must live on after a restart of mttyd (Android kills it): the sent message ids, the last prompt,
// the limit waits, the first message of a new chat and the models picked in the app.
const durable = createDurableMaps(join(CONF, 'session-state.json'), { read: readJson, write: writeAtomic });
// The file system for resolveNamed: the open of a path that an agent named in a reply.
const OPEN_FS = {
  exists: p => existsSync(p),
  list: d => safeList(d),
  isDir: p => { try { return statSync(p).isDirectory(); } catch { return false; } },
};
const clients = new Set(); // reply functions of the open connections

// The services CLI talks to the app through this connection: a request goes to the app, and its answer comes back.
const svcWait = new Map(); // request id -> the connection that waits for the answer
let svcSeq = 0;
const apiWait = new Map(); // mtty-api: request id -> the connection that waits for the answer
let apiSeq = 0;
const runWait = new Map(); // mtty-run: request id -> the connection that reads the output
let runSeq = 0;
const localStatsCache = new Map(); // model id -> {promptTps, genTps, rssMb, running}
// session name -> the reply functions of every connection that shows it: the app and its bubbles can show one session at once.
const sessionReply = new Map();
const toSession = (session, msg) => { for (const r of sessionReply.get(session) || []) r(msg); };

// Variables of the shell that started mttyd. A window must start clean, as a new login does:
// SSH_CONNECTION makes some rc files start a login menu, and CLAUDE* makes Claude Code think it is a child.
// The variables of one window (its status file, its pi socket, the options of its bridge) never reach mttyd from the
// shell that started it, so no other window gets them. MTTY_PORT stays: it names this mttyd.
const STRIP_ENV = /^(SSH_\w+|CLAUDE\w*|CLAUDECODE|TMUX\w*|MTTY_(STATUS|SESSION|PI_SOCK|TRANSCRIPT_DIR|CODEX_\w+|AGY_\w+|OPENCODE_\w+))$/;
// The variables that the Bash tool of a Claude Code window loses (claudeCommand): the status of the window and the entry point.
const SCRUB_ENV = 'MTTY_STATUS MTTY_PI_SOCK CLAUDE_CODE_ENTRYPOINT';
for (const k of Object.keys(process.env)) if (STRIP_ENV.test(k)) delete process.env[k];

// The shell of the user's own windows: fish (default) or bash. Agents always run their commands in bash ($SHELL stays bash).
const SHELLS = ['fish', 'bash'];
// Root in fastroot is a sandbox: IS_SANDBOX=1 lets Claude Code run bypass permissions there, also from a shell window.
// A hard link on this file system is a symlink to a hidden `.l2s.*` file with an absolute path. A rename of the folder breaks it.
// uv does this with its cache (Hermes: "unable to read METADATA"), so uv copies files: UV_LINK_MODE=copy for mttyd and all it starts.
process.env.UV_LINK_MODE ??= 'copy';
// pnpm links files from its store the same way: its store broke ("failed to import ... No such file"). pnpm copies files too.
process.env.pnpm_config_package_import_method ??= 'copy';
const SHELL_ENV = (process.getuid?.() === 0 ? 'IS_SANDBOX=1 ' : '') + 'UV_LINK_MODE=copy pnpm_config_package_import_method=copy ';
const SHELL_PATH = SHELL_ENV + 'PATH="/usr/games:$HOME/.local/share/mtty/lfm3/node/bin:$HOME/.opencode/bin:$HOME/.local/bin:$PATH"';

// A harness is a tmux window name and the command it runs. harness.json in CONF overrides these.
const PI_DIR = join(CONF, 'pi-agent'); // agent dir of pi: its settings, and the keys (auth.json) of pi and Oh My Pi
// Agent dir of Oh My Pi. pi and Oh My Pi run side by side: each writes its own settings into its own folder.
// The files of mtty (AGENTS.md, models.json, auth.json) go into both folders (toPiDirs).
const OMP_DIR = join(CONF, 'omp-agent');
/** Writes one file of mtty into the agent folders of pi and Oh My Pi. */
function toPiDirs(name, text, mode) {
  for (const d of [PI_DIR, OMP_DIR]) { mkdirSync(d, { recursive: true }); writeFileSync(join(d, name), text, mode ? { mode } : undefined); }
}

const HARNESS = {
  claude: 'claude',
  openrouter: 'CLAUDE_CONFIG_DIR=$HOME/.claude-or claude', // Claude Code on OpenRouter models (its Anthropic-compatible API)
  shell: 'shell', // placeholder: harnessCommand builds the real command with userShell()
  hermes: 'hermes', // Hermes Agent (Nous Research): the terminal, or chat only over ACP (acp-bridge.mjs)
  cursor: 'cursor-agent', // Cursor CLI: the terminal, or chat only over ACP (`cursor-agent acp`)
  grok: 'grok', // Grok Build (xAI): the terminal, or chat only over ACP (`grok agent stdio`)
  deepseek: 'dsh', // DeepSeek Harness: chat only over ACP (`dsh --profile acp`). It has no terminal interface.
  antigravity: 'sh "$HOME/.config/mtty/agy.sh"', // Google Antigravity CLI in a terminal window (chat only runs acp-bridge.mjs). The script uses the Google Gemini key of Oh My Pi, if any.
  ...readJson(join(CONF, 'harness.json')),
};

// Claude Code accounts. The main one is ~/.claude. Each other one has its own config folder and login and runs as the harness claude_<id>.
const CLAUDE_ACCOUNTS = join(CONF, 'claude-accounts.json');
const claudeAccounts = () => readJson(CLAUDE_ACCOUNTS).accounts || [];
const accountHarness = id => `claude_${id}`;
for (const a of claudeAccounts()) HARNESS[accountHarness(a.id)] = `CLAUDE_CONFIG_DIR=${a.dir} claude`;

// A harness whose command runs Claude Code writes a transcript and a status line.
// What every agent must know about where it runs. Claude Code gets it in its system prompt; pi, OpenCode and Codex read it as AGENTS.md.
// The notes for the agents (notes.js) need the facts of this system. Read at each session start: a module or a tool can come later.
function noteFacts() {
  const os = (() => { try { return readFileSync('/etc/os-release', 'utf8'); } catch { return ''; } })();
  const distro = os.match(/^PRETTY_NAME="?([^"\n]+)/m)?.[1] || '';
  const dirs = [join(HOME, '.local', 'bin'), ...(process.env.PATH || '').split(':').filter(Boolean)];
  const tools = new Set(NOTE_TOOLS.filter(t => dirs.some(d => existsSync(join(d, t)))));
  const sdk = process.env.ANDROID_HOME || join(HOME, 'android-sdk');
  // Settings, Appearance: agents may offer to make an icon for a project that has none (off by default).
  return { distro, tools, androidBuilds: existsSync(join(sdk, 'cmdline-tools', 'latest', 'bin', 'sdkmanager')), iconOffer: existsSync(join(CONF, 'project-icons')) };
}
const reactionsOn = () => existsSync(join(CONF, 'reactions'));
/** The notes of the agents that read one file for all sessions. Claude Code gets its own file for each start (claudeHarnessCommand). */
function writeAgentNotes() {
  try {
    const f = noteFacts();
    toPiDirs('AGENTS.md', envNotes(f, 'pi')); // pi and Oh My Pi read AGENTS.md in their agent folder for every session
    mkdirSync(join(HOME, '.config', 'opencode'), { recursive: true });
    writeFileSync(join(HOME, '.config', 'opencode', 'AGENTS.md'), envNotes(f, 'opencode'));
    mkdirSync(join(HOME, '.codex'), { recursive: true });
    writeFileSync(join(HOME, '.codex', 'AGENTS.md'), envNotes(f, 'codex')); // Codex reads ~/.codex/AGENTS.md as its global instructions
    // Antigravity reads ~/.gemini/AGENTS.md and GEMINI.md as global rules; Hermes reads ~/.hermes/SOUL.md in each session. The user
    // can edit both: the notes go in a marked block. SOUL.md only when Hermes made it: its installer writes the default persona.
    mkdirSync(join(HOME, '.gemini'), { recursive: true });
    for (const file of [join(HOME, '.gemini', 'AGENTS.md'), join(HOME, '.hermes', 'SOUL.md')]) {
      const hermes = file.includes('.hermes');
      if (hermes && !existsSync(file)) continue;
      const old = existsSync(file) ? readFileSync(file, 'utf8') : '';
      const next = withBlock(old, envNotes(f, hermes ? 'hermes' : 'antigravity'));
      if (next !== old) writeFileSync(file, next);
    }
  } catch (e) { logError('agent notes', e); }
}
/** One line in ~/.config/mtty/errors.log (Settings shows the count of the last day). */
function logError(what, e) {
  // The first frame outside node: names the caller of an fs call that failed.
  const at = String(e?.stack || '').split('\n').find(l => /^\s+at /.test(l) && !l.includes('node:'))?.trim();
  const text = `${what}: ${String(e?.message || e).split('\n')[0].slice(0, 300)}${at ? ` (${at.slice(0, 200)})` : ''}`;
  console.error(text);
  try { appendFileSync(join(CONF, 'errors.log'), `${new Date().toISOString()} ${text}\n`); } catch {}
}
/** A refusal that the user sees in the app (busy, a missing file, a closed window): not a fault of mttyd, so errors.log skips it. */
const EXPECTED_ERROR = /^(Wait until|This project has|Send a message first|unknown harness|Only Claude Code accounts)|no current target|can't find (session|window)|is not running/;
function expectedError(e, t) { const m = String(e?.message || e); return EXPECTED_ERROR.test(m) || (t === 'open' && /^ENOENT/.test(m)); }
if (process.argv[1] && realpathSync(process.argv[1]) === fileURLToPath(import.meta.url)) process.on('uncaughtException', e => { logError('uncaught exception', e); console.error(e.stack || e); process.exit(1); });
process.on('unhandledRejection', e => logError('unhandled rejection', e));

// The harness names in the order of the app's chips: the shell is last, a name from harness.json goes before it.
const HARNESS_ORDER = ['claude', 'opencode', 'openrouter', 'pi', 'pimono', 'local', 'codex', 'hermes', 'antigravity', 'cursor', 'grok', 'deepseek'];
// Local models show only when one is installed: before that, only their own page in Settings shows them.
const harnessList = () => Object.keys(HARNESS).filter(h => h !== 'local' || readyModels().length > 0).sort((a, b) => {
  const rank = h => (h === 'shell' ? 99 : HARNESS_ORDER.includes(h) ? HARNESS_ORDER.indexOf(h) : 50);
  return rank(a) - rank(b);
});

// What each harness can do: harness.js. The chat-only bridges are codex-bridge.mjs and opencode-bridge.mjs; all speak the same stream to mttyd.
const { isPi, isClaude, kindOf, headlessCapable, hasChat } = createHarnesses(() => HARNESS);
// The mode of a window for the feature table (agents.js).
const modeOf = hl => (hl ? 'chat' : 'terminal');

// mttyd starts with a short PATH: OpenCode installs into ~/.opencode/bin.
const ocEnv = () => ({ ...process.env, PATH: `${HOME}/.opencode/bin:${process.env.PATH}` });
const ocState = sessionStores.store();
// session -> the conversation id of the window in the store of its agent: the chat that it resumed, or that a mode switch
// carried over. The terminal reader of Codex, OpenCode and Hermes follows it.
const chatIds = sessionStores.store();

function ocUsage(send, st, session, mdl, foot, info) {
  const c = ocChosen.get(session);
  const reported = mdl?.id ? JSON.stringify([mdl.providerID, mdl.id, mdl.variant]) : '';
  if (c) {
    c.base ??= reported;
    if (reported !== c.base) ocChosen.delete(session); // a new message used another model
  }
  const own = ocChosen.get(session);
  const id = own?.modelId || (mdl?.id ? `${mdl.providerID}/${mdl.id}` : foot?.modelId || null);
  const name = (own?.model && prettyModel(own.model)) || (id && ocModelNames.get(id)) || (id && prettyModel(id)) || foot?.model;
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

// The chat of an OpenCode window from the database of OpenCode 2.x, in the shape of `opencode session export`. [id]: the chat,
// or null to find the newest chat of [cwd] that began after [since] (ms). Returns { id, data } ({ id: null } for no chat yet), or
// null when the database is older (the caller runs the CLI).
/**
 * OpenCode 2 keeps the text, thinking and tool calls of a reply in the table session_part, one row for each part, and leaves
 * `content` of the message empty. The parts go back into `content` in their order, as `opencode session export` gives them.
 * An older database with no such table keeps its `content`.
 */
function withParts(db, sessionId, messages) {
  let rows = [];
  try { rows = db.prepare('SELECT message_id, data FROM session_part WHERE session_id = ? ORDER BY message_id, ordinal').all(sessionId); } catch { return messages; }
  const parts = new Map();
  for (const r of rows) {
    let d; try { d = JSON.parse(r.data); } catch { continue; }
    if (!parts.has(r.message_id)) parts.set(r.message_id, []);
    parts.get(r.message_id).push(d);
  }
  return messages.map(m => (parts.has(m.id) && !m.content?.length ? { ...m, content: parts.get(m.id) } : m));
}

function ocDbChat(id, cwd, since, taken = new Set()) {
  let db;
  try {
    db = ocDb();
    if (ocSessionTable(db) !== 'session_v2') return null;
    const row = id
      ? db.prepare('SELECT * FROM session_v2 WHERE id = ?').get(id)
      // The first chat of the folder that began after the window and that no other window follows (see firstCodexRollout in stores.js).
      : firstOpencodeChat(db, cwd, since, taken);
    if (!row) return { id: null };
    let model = null;
    try { model = JSON.parse(row.model || 'null'); } catch {}
    const info = { id: row.id, model, cost: row.cost, tokens: { input: row.tokens_input, output: row.tokens_output, reasoning: row.tokens_reasoning, cache: { read: row.tokens_cache_read, write: row.tokens_cache_write } } };
    const messages = db.prepare('SELECT id, type, data FROM session_message WHERE session_id = ? ORDER BY seq').all(row.id)
      .map(r => { try { return { ...JSON.parse(r.data), id: r.id, type: r.type }; } catch { return null; } }).filter(Boolean);
    return { id: row.id, data: { info, messages: withParts(db, row.id, messages) } };
  } catch { return null; } finally { try { db?.close(); } catch {} }
}

// `current` tells if the reader still shows this window: a slow read that ends after a switch must send nothing.
// [id]: the chat of a chat-only window (its bridge names it). Chat only takes the usage and the live text from the stream:
// this read then sends neither (`opencodeItems` with `done`).
async function opencodeRead(send, session, cwd, current = () => true, id = null) {
  const key = `${session}.opencode`;
  // A new window with the name of a closed one has its own chat: its start time is part of the state key.
  const stKey = `${key}.${createdAt.get(session) || 0}`;
  let st = ocState.get(stKey);
  if (!st) {
    for (const k of ocState.keys()) if (k.startsWith(`${key}.`)) ocState.delete(k);
    st = { gate: createLinkGate(), sessionId: null, chat: new WeakMap() };
    ocState.set(stKey, st);
  }
  // Each link reads on its own time: the result goes only to the link that read it.
  if (!st.gate.enter(send, st.db === false ? 2000 : 700)) return; // the database is cheap to read; the CLI is not
  try {
    if (id) st.sessionId = id;
    else if (!st.sessionId && chatIds.has(session)) st.sessionId = chatIds.get(session);
    const fromDb = ocDbChat(st.sessionId, cwd, startOf(session), otherChats(session));
    st.db = !!fromDb;
    if (fromDb) {
      // The send of a changed chat only: the database read is cheap, the app draws again on each message.
      const items = fromDb.id ? opencodeItems(fromDb.data, { done: !!id }).slice(-MAX_HISTORY) : [];
      if (fromDb.id) { st.sessionId = fromDb.id; if (!id) chatIds.set(session, fromDb.id); }
      if (!current()) return;
      const sig = JSON.stringify(items);
      if (st.chat.get(send) !== sig) { st.chat.set(send, sig); send({ t: 'chat', reset: true, items, available: true }); }
      if (id) return;
      if (fromDb.id) ocUsage(send, st, session, fromDb.data.info.model, undefined, fromDb.data.info);
      else ocUsage(send, st, session, null, ocFooterModel(await screen(session), ocModelNames));
      return;
    }
    if (!st.sessionId) {
      // Only a chat that began after this window did: an older chat of the folder is not this window's.
      try {
        const out = await run('opencode', ['session', 'list', '--format', 'json'], { cwd, env: ocEnv() });
        const since = startOf(session);
        const taken = otherChats(session);
        st.sessionId = JSON.parse(out).filter(x => x.created >= since && (!cwd || x.directory === cwd) && !taken.has(x.id))
          .sort((x, y) => x.created - y.created)[0]?.id || null;
      } catch { st.sessionId = null; }
    }
    // The export runs every 2 s: send the chat to this link only when it changed.
    const sendChat = items => {
      if (!current()) return;
      const sig = JSON.stringify(items);
      if (st.chat.get(send) === sig) return;
      st.chat.set(send, sig);
      send({ t: 'chat', reset: true, items, available: true });
    };
    if (!st.sessionId) {
      sendChat([]);
      const foot = ocFooterModel(await screen(session), ocModelNames);
      if (current()) ocUsage(send, st, session, null, foot);
      return;
    }
    const out = await run('opencode', ['session', 'export', st.sessionId], { cwd, env: ocEnv() });
    const data = JSON.parse(out);
    if (!current()) return;
    sendChat(opencodeItems(data, { done: !!id }).slice(-MAX_HISTORY));
    if (!id) ocUsage(send, st, session, data.info?.model, undefined, data.info);
  } catch (e) {
    if (st.error !== e.message) { st.error = e.message; logError(`opencode chat read failed for ${session}`, e); }
    st.sessionId = null;
  } finally {
    st.gate.leave(send);
  }
}

// Claude Code gets one more status line command: it saves the status JSON for mttyd, then runs the user's own command.
// The settings go in a file: inline JSON breaks when a shell splits the arguments at spaces.
const PERMISSION_MODES = ['manual', 'acceptEdits', 'plan', 'auto', 'bypassPermissions'];

// `mode` is the permission mode for the new window. `bypass` puts bypass permissions in the Shift+Tab cycle.
// Programs every system needs. A system made before a program joined the list has some missing: install them in the
// background at each start. Each entry: the command to look for, then the package for apt, pacman and dnf
// ('' when that distro has none).
// adb and python3 are there for agentADB (pp), which agents use to test Android apps.
const TOOLS = [
  ['fish', 'fish', 'fish', 'fish'], ['man', 'man-db', 'man-db man-pages', 'man-db man-pages'],
  ['tree', 'tree', 'tree', 'tree'], ['sl', 'sl', 'sl', 'sl'],
  ['adb', 'adb', 'android-tools', 'android-tools'], ['python3', 'python3 python3-pil', 'python python-pillow', 'python3 python3-pillow'],
  ['rg', 'ripgrep', 'ripgrep', 'ripgrep'], ['jq', 'jq', 'jq', 'jq'], ['unzip', 'unzip', 'unzip', 'unzip'], ['nano', 'nano', 'nano', 'nano'],
  ['zip', 'zip', 'zip', 'zip'], ['htop', 'htop', 'htop', 'htop'], ['rsync', 'rsync', 'rsync', 'rsync'],
  ['ssh', 'openssh-client', 'openssh', 'openssh-clients'], ['file', 'file', 'file', 'file'],
  // Network basics. The container images leave them out (a container usually cannot send ping packets; this app can).
  ['ping', 'iputils-ping', 'iputils', 'iputils'], ['ip', 'iproute2', 'iproute2', 'iproute'],
  ['dig', 'bind9-dnsutils', 'bind', 'bind-utils'], ['nc', 'netcat-openbsd', 'openbsd-netcat', 'nmap-ncat'],
  ['traceroute', 'traceroute', 'traceroute', 'traceroute'], ['wget', 'wget', 'wget', 'wget'],
  // What a normal distro ships and the container images leave out. A name with a slash is a file to test for.
  ['ps', 'procps', 'procps-ng', 'procps-ng'], ['killall', 'psmisc', 'psmisc', 'psmisc'], ['less', 'less', 'less', 'less'],
  ['vim', 'vim', 'vim', 'vim-enhanced'], ['sudo', 'sudo', 'sudo', 'sudo'], ['lsof', 'lsof', 'lsof', 'lsof'],
  ['hostname', 'hostname', 'inetutils', 'hostname'],
  ['xz', 'xz-utils', 'xz', 'xz'], ['bzip2', 'bzip2', 'bzip2', 'bzip2'], ['zstd', 'zstd', 'zstd', 'zstd'], ['7z', '7zip', '7zip', '7zip'],
  ['gpg', 'gnupg', 'gnupg', 'gnupg2'], ['openssl', 'openssl', 'openssl', 'openssl'], ['sqlite3', 'sqlite3', 'sqlite', 'sqlite'], ['bc', 'bc', 'bc', 'bc'],
  // A C and C++ compiler: npm and pip build native modules with it.
  ['gcc', 'build-essential', 'gcc', 'gcc gcc-c++'], ['pkg-config', 'pkg-config', 'pkgconf', 'pkgconf'],
  ['make', 'make', 'make', 'make'], ['pip3', 'python3-pip python3-venv', 'python-pip', 'python3-pip'],
  ['/usr/share/zoneinfo/UTC', 'tzdata', 'tzdata', 'tzdata'],
  ['/usr/share/bash-completion/bash_completion', 'bash-completion', 'bash-completion', 'bash-completion'],
];
// git creates objects with link(). fastroot turns each hard link into a symlink and hidden .l2s.* files, which break
// Syncthing. createObject=rename avoids link(). Set it once in the global git config; keep a value the user chose.
// untrackedCache: each stat is slow on the phone, and the cache skips the scan of folders that did not change.
// git status in a repo of 20k files: 6.6 s without it, 4.5 s with it (Dev Ubuntu, 2026-11-03).
const GIT_DEFAULTS = [['core.createObject', 'rename'], ['core.untrackedCache', 'true']];
// One key after the other: two writes at a time collide on the lock file of ~/.gitconfig.
function ensureGitDefaults(i = 0) {
  if (i >= GIT_DEFAULTS.length) return;
  const [key, value] = GIT_DEFAULTS[i];
  const next = () => ensureGitDefaults(i + 1);
  execFile('git', ['config', '--global', '--get', key], err => (err ? execFile('git', ['config', '--global', key, value], next) : next()));
}
// One global npm prefix for the Linux system: ~/.local. Installs of older versions move there once, so `pi update`,
// the Codex update notice and `npm install -g` by the user or an agent all reach the copy that runs.
function ensureNpmPrefix() {
  const rc = join(HOME, '.npmrc');
  let text = '';
  try { text = readFileSync(rc, 'utf8'); } catch {}
  if (!/^prefix\s*=/m.test(text)) {
    try { writeFileSync(rc, (text && !text.endsWith('\n') ? text + '\n' : text) + `prefix=${join(HOME, '.local')}\n`); } catch {}
  }
  const oldCodex = join(LOCAL_DIR, 'codex');
  const moves = [];
  // The old pi packages go, and the system gets Oh My Pi. Pi is its own agent (pimono).
  if ([join(NPM_ROOT, PI_OLD_PKG), join(LOCAL_DIR, 'pi', 'node_modules')].some(f => existsSync(f)))
    moves.push(`${NODE_SETUP}\nsh ${join(CONF, 'local-lfm.sh')} pi install`);
  if (existsSync(join(oldCodex, 'bin', 'codex')) && !existsSync(join(NPM_ROOT, '@openai', 'codex')))
    moves.push(`${NODE_SETUP}\nif ${NPM} --version >/dev/null 2>&1; then ${NPM} install -g @openai/codex && rm -rf "$HOME/.local/share/mtty/codex"; fi`);
  if (!moves.length) return;
  run('sh', ['-c', moves.join('\n')], { timeout: 600000 }).then(() => tellAgents()).catch(e => {
    logError('npm move failed', e);
  });
}

// The terminal of the desktop (Konsole, the XFCE terminal) starts $SHELL, and the desktop sets it to this script: the
// same shell, PATH, IS_SANDBOX and hooks as a mtty window. Written at each start, so it follows mttyd.
function ensureDesktopShell() {
  const file = '/usr/local/bin/mtty-shell';
  const text = `#!/bin/sh\n# Written by mttyd: the shell of a mtty window, for the terminal of the desktop.\n${userShell('fish', true, true)}\n`;
  try {
    if (existsSync(file) && readFileSync(file, 'utf8') === text) return;
    writeFileSync(file, text, { mode: 0o755 });
  } catch {}
}

// mtty-fast <command>: runs one command on the fastest CPU core. A one-thread job runs faster there.
// Parallel work gets slower: only for one-thread jobs.
const FAST = '/usr/local/bin/mtty-fast';
const FAST_SCRIPT = `#!/bin/sh
# Written by mttyd: runs a command on the fastest CPU core.
best=0; core=
for f in /sys/devices/system/cpu/cpu[0-9]*/cpufreq/cpuinfo_max_freq; do
  v=$(cat "$f" 2>/dev/null) || continue
  if [ "$v" -gt "$best" ]; then best=$v; core=\${f#/sys/devices/system/cpu/cpu}; core=\${core%%/*}; fi
done
if [ -n "$core" ] && command -v taskset >/dev/null; then exec taskset -c "$core" "$@"; fi
exec "$@"
`;
function ensureFastCommand() {
  try {
    if (existsSync(FAST) && readFileSync(FAST, 'utf8') === FAST_SCRIPT) return;
    writeFileSync(FAST, FAST_SCRIPT, { mode: 0o755 });
  } catch {}
}
// [cmd, args] through mtty-fast when it exists.
const fast = (cmd, args) => (existsSync(FAST) ? [FAST, [cmd, ...args]] : [cmd, args]);

function ensureTools() {
  const probe = ([cmd]) => (cmd === 'sl' ? '[ -x /usr/games/sl ] || command -v sl >/dev/null'
    : cmd.startsWith('/') ? `[ -e ${cmd} ]` : `command -v ${cmd} >/dev/null`);
  const script = `
    apt=""; pac=""; dnf=""
    # The network work (a package install, a git pull) runs at most once a day, not at each start of mttyd: a stamp file says when.
    # A failed install writes no stamp: the next start tries again.
    due() { [ -z "$(find "$HOME/.cache/mtty/$1.stamp" -mmin -1440 2>/dev/null)" ]; }
    done_() { mkdir -p "$HOME/.cache/mtty" && touch "$HOME/.cache/mtty/$1.stamp"; }
    ${TOOLS.map(t => `${probe(t)} || { apt="$apt ${t[1]}"; pac="$pac ${t[2]}"; dnf="$dnf ${t[3]}"; }`).join('\n    ')}
    if [ -n "$apt$pac" ] && due tools; then
      # One missing name fails the whole list: then each package goes alone.
      if command -v apt-get >/dev/null; then
        export DEBIAN_FRONTEND=noninteractive
        apt-get update >/dev/null 2>&1
        apt-get -y install --no-install-recommends $apt && done_ tools || for p in $apt; do apt-get -y install --no-install-recommends $p || true; done
      elif command -v dnf >/dev/null; then
        dnf -y install $dnf && done_ tools || for p in $dnf; do dnf -y install $p || true; done
      else
        pacman -Sy --noconfirm --needed $pac && done_ tools || for p in $pac; do pacman -S --noconfirm --needed $p || true; done
      fi
    fi
    # agentADB (pp) is the module agentadb. An installed copy gets its update here.
    dir="$HOME/.local/share/agentADB"
    if [ -d "$dir/.git" ] && due agentadb; then (cd "$dir" && timeout 30 git pull -q --ff-only) && done_ agentadb || true; fi
    true`;
  run('sh', ['-c', script]).catch(e => {
    logError('tools install failed', e);
  });
}

// The scroll state of a pane for the slider of the app: in copy mode or not, lines up from the bottom, lines of history, rows.
async function paneScrollbar(session) {
  if (isHosted(session)) return { t: 'scrollbar', session, mode: false, pos: 0, hist: 0, rows: 0 };
  try {
    const [mode, pos, hist, rows] = (await tmux('display', '-p', '-t', session, '#{pane_in_mode} #{scroll_position} #{history_size} #{pane_height}')).trim().split(' ').map(Number);
    return { t: 'scrollbar', session, mode: mode === 1, pos: pos || 0, hist: hist || 0, rows: rows || 0 };
  } catch { return { t: 'scrollbar', session, mode: false, pos: 0, hist: 0, rows: 0 }; }
}

// The installed shells, for the shell choice in the app.
async function shells() {
  const found = await Promise.all(SHELLS.map(s => run('sh', ['-c', `command -v ${s}`]).then(() => s, () => null)));
  return found.filter(Boolean);
}

// When the agent ends, the window becomes the user's shell: the user can work in the userland by hand, and the terminal does not show [exited].
const withShell = (harness, cmd, shell) => (harness === 'shell' ? cmd : `${cmd}; ${userShell(shell, false, true)}`);

// The shell hooks of mtty (mttyd/shell): OSC 133 marks and the command log that `commands` reads.
const SHELL_DIR = join(dirname(fileURLToPath(import.meta.url)), 'shell');

/** The command that starts the shell with the mtty hooks. A shell with no hooks (dash, sh) starts as it is. */
function withIntegration(shell) {
  const name = basename(shell);
  if (name === 'bash') return `${shell} --rcfile '${SHELL_DIR}/bashrc'`;
  if (name === 'zsh') return `ZDOTDIR='${SHELL_DIR}/zsh' ${shell}`;
  if (name === 'fish') return `${shell} -C "source '${SHELL_DIR}/integration.fish'"`;
  return shell;
}

/** The command of the user's shell: `shell` (fish or bash; fish by default), and bash when fish is not installed. */
function userShell(shell, withPath = true, exec = false) {
  const want = SHELLS.includes(shell) ? shell : SHELLS[0];
  // `exec` goes inside each branch: `exec if ...` is a syntax error in bash.
  const path = (withPath ? `${SHELL_PATH} ` : SHELL_ENV) + (exec ? 'exec ' : '');
  if (want === 'bash') return `${path}${withIntegration('bash')}`;
  return `if command -v fish >/dev/null 2>&1; then ${path}${withIntegration('fish')}; else ${path}${withIntegration('bash')}; fi`;
}

// `shell` picks fish or bash for the shell harness (default fish).
const harnessCommand = (harness, opts = {}) => adapterOf(harness).command(harness, opts);
// The command of a Claude Code window (also for accounts and OpenRouter).
function claudeHarnessCommand(harness, { mode, bypass, shell, model, effort, resume, cwd, headless, sessionId } = {}) {
  const cmd = HARNESS[harness];
  claudeOnboard(harness, cwd || HOME);
  // Claude Code refuses bypass permissions as root, and fastroot makes mttyd root in the userland. IS_SANDBOX=1 tells it the root user is a sandbox.
  // Also the default mode of settings.json can be bypassPermissions: then a window with no mode flag exits at once.
  const sandbox = process.getuid?.() === 0 ? 'IS_SANDBOX=1 ' : '';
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
  if (harness !== 'claude') shareClaudeConfig(harness);
  const own = readJson(join(HOME, '.claude', 'settings.json')).statusLine?.command;
  const statusLine = { type: 'command', command: own ? `tee "$MTTY_STATUS" | ${own}` : 'cat > "$MTTY_STATUS"' };
  const file = join(CONF, headless ? 'claude-settings-headless.json' : 'claude-settings.json');
  mkdirSync(CONF, { recursive: true });
  // The Stop hook marks each finished turn, also one too short for the 1.5 s screen check to see.
  // A permission request waits in hook.mjs for the answer of the app. Any later event means the request is over: the user answered in the terminal.
  const release = { type: 'command', command: 'rm -f "$MTTY_STATUS.notify"; for f in "$MTTY_STATUS".perm.*.json; do [ -e "$f" ] && echo {} > "${f%.json}.answer"; done; true' };
  // mtty-hook (tools/mtty-hook) is the C version of hook.mjs: no Node start for each event. Without the binary, hook.mjs runs.
  const hookDir = dirname(fileURLToPath(import.meta.url));
  const bridge = { type: 'command', command: existsSync(join(hookDir, 'mtty-hook')) ? join(hookDir, 'mtty-hook') : `node ${join(hookDir, 'hook.mjs')}` };
  // The Bash tool of the agent gets no status variables: a program that it starts (a `claude -p` job, a script) cannot write
  // the status of this window. Claude Code sources $CLAUDE_ENV_FILE before each Bash command; its own hooks keep the variables.
  const scrub = { type: 'command', command: `[ -n "$CLAUDE_ENV_FILE" ] && echo 'unset ${SCRUB_ENV}' >> "$CLAUDE_ENV_FILE"; true` };
  const hooks = {
    SessionStart: [{ hooks: [scrub] }],
    Stop: [{ hooks: [{ type: 'command', command: 'echo stop >> "$MTTY_STATUS.events"' }, release] }],
    PermissionRequest: [{ hooks: [{ ...bridge, timeout: 3600 }] }], Notification: [{ hooks: [bridge] }],
    PostToolUse: [{ hooks: [release] }], PostToolUseFailure: [{ hooks: [release] }], UserPromptSubmit: [{ hooks: [release] }],
  };
  // A headless window has no screen, no status line and no permission hook: the process asks the app through its own protocol (`can_use_tool`).
  // Claude Code installs a new version of itself in the background (a download of about 200 MB and a new 370 MB file):
  // on a phone that costs data, flash and battery during a chat. Tools in the app updates it when the user asks.
  // Telemetry, error reports and other calls that are not needed cost start time and CPU on a phone (local/CLAUDE-RAM-REPORT.md:
  // wall time 6.7 s to 5.0 s). The claude.ai connectors and the user's own MCP servers stay: the user uses them.
  const env = { DISABLE_AUTOUPDATER: '1', DISABLE_TELEMETRY: '1', DISABLE_ERROR_REPORTING: '1', CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC: '1' };
  writeAtomic(file, JSON.stringify(headless ? { env, hooks: { SessionStart: hooks.SessionStart, Stop: hooks.Stop } } : { env, statusLine, hooks }));
  // The notes say if this session has a terminal: chat only and the terminal mode each get their own file.
  const prompt = join(CONF, headless ? 'claude-prompt-headless.md' : 'claude-prompt.md');
  writeFileSync(prompt, envNotes(noteFacts(), 'claude', !!headless) + (reactionsOn() ? REACT_NOTES : ''));
  // A chat-only run names itself, as T3 Code does (t3code PR 28410): the entrypoint is `mtty`, not the SDK default `sdk-cli`.
  const entry = headless ? 'CLAUDE_CODE_ENTRYPOINT=mtty ' : '';
  const line = `${sandbox}${entry}${cmd} --settings ${file} --append-system-prompt-file ${prompt}${claudeToolsMcp()}${flags ? ' ' + flags : ''}`;
  if (!headless) return line;
  // Headless: JSON lines in through a pipe, JSON lines out to a file. mttyd writes the pipe and follows the file (see `headlessFor`).
  // A new chat names its session id, so the app can resume it later in the terminal.
  const f = '"$MTTY_STATUS"';
  return `${keepPrev(f)}rm -f ${f}.in ${f}.stream && mkfifo ${f}.in && ${line}${resume || !sessionId ? '' : ` --session-id ${sessionId}`}`
    + ` -p --input-format stream-json --output-format stream-json --verbose --include-partial-messages --permission-prompt-tool stdio`
    + ` <> ${f}.in > ${f}.stream 2> ${f}.err`; // <>: the open does not wait for a writer, so Claude Code starts with the chat (was: at the first message, 3 s later)
}

// The MCP servers of mtty for the agents: the phone (`mtty-api mcp`, mcp-phone.mjs) always, the browser of mtty-browser once the
// user or an agent installed it. Claude Code gets the file with --mcp-config (added to the user's own servers), the ACP agents
// through MTTY_AGY_MCP, Codex and OpenCode in their own config form (`mcpForCodex`, `mcpForOpenCode`).
const TOOLS_MCP = join(CONF, 'tools-mcp.json');
function mttyMcpServers() {
  const servers = { phone: { command: 'mtty-api', args: ['mcp'] } };
  if (existsSync(join(HOME, '.local', 'share', 'mtty', 'browser', 'node_modules', '@playwright', 'mcp', 'cli.js'))) servers.browser = { command: 'mtty-browser', args: ['mcp'] };
  return servers;
}
function toolsMcp() {
  try { writeAtomic(TOOLS_MCP, JSON.stringify({ mcpServers: mttyMcpServers() })); } catch { return ''; }
  return ` --mcp-config ${TOOLS_MCP}`;
}
// Claude Code takes the phone over HTTP from mttyd (phoneMcpHttp): no node process for each chat. It puts the chat of its
// window in the header (Claude Code expands ${VAR} in an MCP config). The file holds the token: only root reads it.
const CLAUDE_MCP = join(CONF, 'tools-mcp-claude.json');
function claudeToolsMcp() {
  if (!toolsMcp()) return '';
  const servers = { ...mttyMcpServers(), phone: { type: 'http', url: `http://127.0.0.1:${PORT}/mcp`, headers: { 'X-Mtty-Token': token(), 'X-Mtty-Session': '${MTTY_SESSION}' } } };
  try { writeAtomic(CLAUDE_MCP, JSON.stringify({ mcpServers: servers }), { mode: 0o600 }); } catch { return ''; }
  return ` --mcp-config ${CLAUDE_MCP}`;
}

// A new run keeps the end of the old stream and the old errors as `.prev`: a hang can be traced after the restart of the chat.
const keepPrev = f => `{ tail -c 200000 ${f}.stream > ${f}.stream.prev; mv -f ${f}.err ${f}.err.prev; } 2>/dev/null; `;

const statusFile = (session, harness) => join(STATUS, `${session}.${harness}.json`);

// A new window starts with an empty status file: no old transcript, and the reader waits for the new one.
// pi sessions that a new window would delete are kept here, so History can resume them.
const PI_HISTORY = join(HOME, '.local', 'share', 'mtty', 'pi-history');
// Oh My Pi (harness pi) keeps the old folder; pi (pimono) has its own, so History resumes a chat with the agent that wrote it.
const piHistory = harness => (harness === 'pimono' ? join(HOME, '.local', 'share', 'mtty', 'pimono-history') : PI_HISTORY);
// A session of Oh My Pi keeps its subagents (and its change log) in a folder with its own name: <id>/<agent>.jsonl next to
// <id>.jsonl. Those files are not chats of the user.
const piSubFile = path => existsSync(`${dirname(path)}.jsonl`);
const piFiles = dir => {
  const out = [];
  const walk = (d, depth) => {
    for (const f of safeList(d)) {
      const path = join(d, f);
      let st;
      try { st = statSync(path); } catch { continue; }
      if (st.isDirectory() && depth < 2) walk(path, depth + 1);
      else if (f.endsWith('.jsonl') && !piSubFile(path)) out.push(path);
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
    mkdirSync(piHistory(harness), { recursive: true });
    for (const file of files) copyFileSync(file, join(piHistory(harness), basename(file)));
  }
  rmSync(`${f}.pi`, { recursive: true, force: true });
  if (restore) {
    if (!/^[\w.-]+\.jsonl$/.test(restore)) throw new Error('bad session file');
    mkdirSync(`${f}.pi`, { recursive: true });
    copyFileSync(join(piHistory(harness), restore), join(`${f}.pi`, restore));
  }
  for (const m of [piUsage, piCost, piLiveText, piLivePending, piThinkText, piThinkPending]) m.delete(`${f}.pisock`);
  for (const x of ['headless', 'stream', 'in', 'err', 'external']) rmSync(`${f}.${x}`, { force: true });
  dropHeadless(f);
  return `MTTY_STATUS=${f}`;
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

// tmux matches a target name by prefix when no exact name exists: "-t foo" can reach the session "foo-2".
// "=" makes the match exact. A bare session name becomes "=name:" (the active window and pane).
function exactTargets(args) {
  return args.map((a, i) => args[i - 1] === '-t' && typeof a === 'string' && !a.startsWith('=')
    ? `=${a.includes(':') ? a : `${a}:`}` : a);
}

let sessionsCache = null; // see sessions()
// A change that the app must see now (an agent state, a hook event, an action of the user): every link checks its session at
// once, not at its next 1 s tick. At most one check in each POKE_MS.
const pokes = new Set(); // the status checks of the open links
const POKE_MS = 150;
let pokeTimer = null;
function poke() {
  watchActive();
  if (pokeTimer) return;
  pokeTimer = setTimeout(() => { pokeTimer = null; sessionsCache = null; for (const p of pokes) p().catch(() => {}); }, POKE_MS);
}
const TMUX_CHANGES = new Set(['new-session', 'kill-session', 'new-window', 'kill-window', 'respawn-window', 'rename-session', 'rename-window', 'select-window']);
let tmuxEmptyAt = 0; // when tmux last listed no session (sessionsNow); 0: it has some, or a change came since
function tmux(...args) {
  if (args.some(a => TMUX_CHANGES.has(a))) { sessionsCache = null; tmuxEmptyAt = 0; watchActive(); }
  const t = args.indexOf('-t');
  const target = t >= 0 ? String(args[t + 1]).replace(/^=/, '').split(':')[0] : null;
  // A closed session leaves the open-sessions file at once: a kill of the app in the next second must not open it again.
  if (target && args.includes('kill-session')) forgetOpen(target);
  if (target && isHosted(target)) return hostTmux(target, args);
  return new Promise((resolve, reject) => {
    execFile('tmux', ['-L', SOCK, ...exactTargets(args)], (err, out, errOut) =>
      err ? reject(new Error(errOut.trim() || err.message)) : resolve(out));
  });
}

function tmuxInput(input, ...args) {
  return new Promise((resolve, reject) => {
    const p = execFile('tmux', ['-L', SOCK, ...exactTargets(args)], (err, _o, errOut) =>
      err ? reject(new Error(errOut.trim() || err.message)) : resolve());
    p.stdin.end(input);
  });
}

// While Claude Code works, its screen has a spinner line such as "✢ Thinking… (4s · ↓ 253 tokens".
// The title is no signal: it keeps ✳ while busy.

async function screen(session) {
  try { return await tmux('capture-pane', '-p', '-t', session); } catch { return ''; }
}

// PTY host (docs/PTYHOST.md): a new session runs in the host, not in tmux; the file ~/.config/mtty/ptyhost-off keeps new ones in
// tmux. The host keeps a session while mttyd restarts; the app gets the raw bytes and scrolls its own history (no tmux copy mode).
const PTYHOST_SOCK = join(CONF, 'ptyhost.sock');
const hostNew = () => !existsSync(join(CONF, 'ptyhost-off'));
let hostClient = null;
async function host() {
  if (hostClient && !hostClient.socket.destroyed) return hostClient;
  const c = await ensureHost(PTYHOST_SOCK, { onEvent: hostEvent });
  c.socket.on('close', () => { if (hostClient === c) hostClient = null; });
  return (hostClient = c);
}
let hostList = []; // the live sessions of the host at the last list
/** The live host sessions. An ended one is forgotten, as tmux drops a session whose shell exits. No host runs: none. */
async function hostSessions() {
  if (!existsSync(PTYHOST_SOCK)) return (hostList = []);
  try {
    const c = await host();
    const list = (await c.request('list')).list;
    for (const x of list) if (x.exit) c.request('forget', { id: x.id }).catch(() => {});
    return (hostList = list.filter(x => !x.exit));
  } catch { return (hostList = []); }
}
const isHosted = name => hostList.some(x => x.id === name);
// The events of the host. A new OSC 7501 state ends the cache of the list, so the app sees it at the next poll.
// A desktop notification (OSC 9, 99, 777) of an agent is an alert; Claude Code has its Stop hook for that.
function hostEvent(m) {
  const x = hostList.find(h => h.id === m.id);
  if (m.op === 'status') { if (x) x.status = m.status; poke(); }
  if (m.op === 'notify' && x && x.name !== 'claude' && x.name !== 'shell') {
    alert({ session: m.id, kind: 'done', title: m.title || x.name, text: m.body || `${x.name} finished in ${basename(x.cwd || HOME)}` });
  }
}
// The environment of a host session: the one of mttyd without the variables of an SSH login or a parent agent.
const hostEnv = (id, extra) => ({
  ...Object.fromEntries(Object.entries(process.env).filter(([k]) => !STRIP_ENV.test(k))),
  // tmux sets SHELL and COLORTERM: agents find their shell tool through $SHELL (OpenCode failed with spawn ENOENT without it).
  SHELL: '/bin/bash', COLORTERM: 'truecolor', TERM: 'xterm-256color', MTTY_SESSION: id, ...extra,
});
const envPair = kv => { const i = kv.indexOf('='); return { [kv.slice(0, i)]: kv.slice(i + 1) }; };

/**
 * The tmux calls of mttyd for a session in the PTY host: the same answers from the host. A command with no use for one
 * host session (copy mode, select-window) does nothing.
 */
async function hostTmux(id, args) {
  const c = await host();
  const cmd = args[0];
  const flag = f => args.includes(f);
  const opt = f => { const i = args.indexOf(f); return i >= 0 ? args[i + 1] : undefined; };
  const info = () => hostList.find(x => x.id === id) || {};
  if (cmd === 'capture-pane') {
    const num = v => (v === undefined ? undefined : v === '-' ? -100000 : Number(v));
    const from = num(opt('-S')), to = num(opt('-E'));
    const r = await c.request('screen', { id, from, to, joined: flag('-J'), styled: flag('-e') });
    // tmux gives one line for each row, blank ones too; the host leaves out the blank rows at the end.
    const want = (to ?? r.rows - 1) - Math.max(from ?? 0, -r.history) + 1;
    const lines = flag('-J') ? r.lines : [...r.lines, ...Array(Math.max(0, want - r.lines.length)).fill('')];
    return lines.map(l => `${l}\n`).join('');
  }
  if (cmd === 'send-keys') {
    if (flag('-X')) return '';
    const words = args.slice(args.indexOf('-t') + 2);
    c.write(id, words[0] === '-l' ? words.slice(1).join('') : keyBytes(words));
    return '';
  }
  if (cmd === 'display' || cmd === 'display-message') {
    const fmt = args[args.length - 1];
    const x = info();
    const r = /history_size|pane_width|pane_height|cursor_|alternate_on|pane_title/.test(fmt)
      ? await c.request('screen', { id, from: 0, to: -1 }) : {};
    const v = {
      window_name: x.name || 'shell', session_path: x.cwd || HOME, pane_in_mode: 0, scroll_position: 0, history_size: r.history,
      pane_width: r.cols, pane_height: r.rows, cursor_x: r.cursor?.x, cursor_y: r.cursor?.y, cursor_flag: r.cursor?.visible ? 1 : 0,
      alternate_on: r.alternate ? 1 : 0, pane_current_command: basename(x.file || ''), pane_title: r.title ?? x.title,
    };
    return `${fmt.replace(/#\{(\w+)\}/g, (_, k) => v[k] ?? '')}\n`;
  }
  if (cmd === 'list-windows') return `${info().name || 'shell'}\n`;
  if (cmd === 'has-session') return '';
  if (cmd === 'kill-session') { await c.request('kill', { id }); sessionsCache = null; return ''; }
  if (cmd === 'respawn-window') {
    // -k: the new program replaces the old one; the terminal, its views and its size stay.
    const env = args.filter((a, i) => args[i - 1] === '-e').reduce((o, kv) => ({ ...o, ...envPair(kv) }), {});
    await c.request('spawn', { id, replace: true, name: opt('-n') || info().name, file: '/bin/sh', args: ['-c', args[args.length - 1]], cwd: opt('-c') || info().cwd, env: hostEnv(id, env) });
    sessionsCache = null;
    return '';
  }
  if (cmd === 'paste-buffer' || cmd === 'select-window' || cmd === 'copy-mode') return '';
  throw new Error(`tmux ${cmd} has no host form`);
}
/** The same, after a fresh list when the name is unknown (mttyd just started, or the session is new). */
const hostedNow = async name => isHosted(name) || (existsSync(PTYHOST_SOCK) && (await hostSessions()).some(x => x.id === name));

const screenState = (text, window) => screenStateOf(text, window, isClaude(window));

const FMT = '#{session_name}\t#{session_path}\t#{window_name}\t#{pane_title}\t#{session_attached}\t#{session_created}';
// When each window began, in ms: the Codex reader skips the rollouts of earlier windows.
const createdAt = sessionStores.store();
// session -> { text, at }: the first part of the last reply and when the turn ended (the done alert). The session list sends it.
const lastReplies = sessionStores.store();
// The spawn count of each session name: a new session and a kill add 1. It is part of the window key of the chat reader, so a
// new session never shares the key of a closed one with the same name. The start time alone (whole seconds) can be equal.
const spawns = new Map();
const respawned = name => spawns.set(name, (spawns.get(name) || 0) + 1);
// The time (ms) from which a terminal window may claim a chat of its folder; Infinity while its start is unknown, so it claims none.
const startOf = session => createdAt.has(session) ? createdAt.get(session) - 5000 : Infinity;

/**
 * The Claude Code sign-in: the OAuth link and, once it waits for it, the code prompt. The link is long and the
 * screen wraps it, so the joined capture (-J) gives it whole. Returns { url, code } or null.
 */
/** The sign-in of a chat-only window over ACP: the link, and the device code when the link carries one (x.ai: user_code). */
function acpLogin(auth, window) {
  if (!auth?.url) return null;
  let code = null;
  try { code = new URL(auth.url).searchParams.get('user_code'); } catch {}
  return { url: auth.url, code: false, title: `Sign In to ${AGENTS[kindOf(window)]?.name || window}`, ...(code && { shown: code }) };
}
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

// OpenCode accounts: the sign-in runs on the agent sign-in page (AGENT_LOGIN.opencode). The list of accounts reads `opencode auth list`.
const OC_PATH = 'export PATH="$HOME/.opencode/bin:$PATH"';

// Agent sign-in: the login command of the agent runs in a hidden window, and the app shows its link and code as a page
// (AgentSignIn.kt). Codex, Grok and Cursor have a device-code login. Antigravity has no login command: agy itself runs, mttyd
// picks "Google OAuth" on its screen, and the app sends back the code that the Google page shows (agent-login-text).
// Claude Code and OpenCode have their own flows; Hermes and DeepSeek take a key.
const AGENT_LOGIN = {
  codex: 'codex login --device-auth',
  grok: 'grok login --device-auth',
  cursor: 'NO_OPEN_BROWSER=1 cursor-agent login',
  antigravity: `cd "${join(CONF, 'agy-usage')}" && sh "${join(CONF, 'agy.sh')}"`,
  // Hermes: its own wizard picks the provider and runs the right login for it (OAuth, device code or key).
  hermes: 'hermes model',
  // pi and Oh My Pi: their screen runs, and mttyd types /login (LOGIN_TYPE).
  // A function: OMP_SH and PIMONO_SH are set further down in this file, so the text is made when the sign-in starts.
  pi: () => `cd "${join(CONF, 'agy-usage')}" && sh "${OMP_SH}"`,
  pimono: () => `cd "${join(CONF, 'agy-usage')}" && sh "${PIMONO_SH}"`,
  // OpenCode: `opencode auth login [service]`, or logout. The accounts page gives the service.
  opencode: 'opencode auth',
};
// The command that a screen app needs before its login shows, once its prompt is there.
const LOGIN_TYPE = { pi: '/login', pimono: '/login' };
const LOGIN_WIN = '_login';
// A CLI that opens a browser calls $BROWSER with the link. This script saves the link instead, whole: a screen can cut a long link
// short (Claude Code), and the link of the browser often has a localhost callback, so the sign-in ends with no code to paste.
const LOGIN_URL = join(CONF, 'login-url');
const SAVE_URL = join(CONF, 'save-login-url.sh');
let loginId = null; // the agent (or Claude Code account) of the sign-in window
/** The login command of an agent, or of a Claude Code account (its harness: claude, claude_<id>). */
function loginCommand(id, target, action) {
  if (claudeAccountList().some(a => a.harness === id)) return `CLAUDE_CONFIG_DIR="${CONFIG_DIR(id)}" claude auth login`;
  if (id === 'opencode') {
    if (!['login', 'logout'].includes(action || 'login')) throw new Error('bad action');
    if (target && !/^[\w .+\-/:()]{1,80}$/.test(target)) throw new Error('bad target');
    return `${OC_PATH}; opencode auth ${action || 'login'}${target ? ` "${target}"` : ''}`;
  }
  const c = AGENT_LOGIN[id];
  return typeof c === 'function' ? c() : c;
}
let loginSawLink = false;
let loginList = null; // the whole list of a scrolling choice: { title, options }
let loginWalk = null; // the walk of a list that runs now: other reads wait for it, so two walks never press keys at once // a screen app (pi, Oh My Pi) shows no end of its own: back at its prompt after a link means done
/**
 * A list that scrolls shows only some rows. Once for each list, walk it with Down to read every row, then walk back up, so the
 * page lists all of them. The row under the cursor tells where the cursor is in the whole list.
 */
async function wholeList(state) {
  if (!loginList || loginList.title !== state.title) {
    const options = [...state.options];
    let at = state.options[state.selected], steps = 0;
    for (; steps < 250; steps++) {
      await tmux('send-keys', '-t', LOGIN_WIN, 'Down');
      // A slow screen (Hermes, Python curses on a phone) draws the move late: wait up to 1.5 s for the cursor row to change.
      let now = null;
      for (let w = 0; w < 25; w++) {
        await new Promise(r => setTimeout(r, 60));
        const st = loginScreenState(await tmux('capture-pane', '-p', '-J', '-t', LOGIN_WIN).catch(() => ''));
        now = st.kind === 'choice' ? st.options[st.selected] : null;
        if (now !== at) break;
      }
      if (!now || now === at || (options.includes(now) && options.indexOf(now) < options.indexOf(at))) { steps++; break; } // the end, or a wrap to the top
      if (!options.includes(now)) options.push(now);
      at = now;
    }
    // Back to the row where the cursor was: Up until that row is under the cursor (a list can wrap, so count no steps).
    const start = state.options[state.selected];
    const row = async () => { const st = loginScreenState(await tmux('capture-pane', '-p', '-J', '-t', LOGIN_WIN).catch(() => '')); return st.kind === 'choice' ? st.options[st.selected] : null; };
    for (let i = 0; i < steps + 2; i++) {
      const was = await row();
      if (was === null || was === start) break;
      await tmux('send-keys', '-t', LOGIN_WIN, 'Up');
      // Each Up waits for its redraw (up to 1.5 s), so a slow screen gets no extra Up past the start row.
      for (let w = 0; w < 25 && (await row()) === was; w++) await new Promise(r => setTimeout(r, 60));
    }
    loginList = { title: state.title, options };
  }
  const selected = Math.max(0, loginList.options.indexOf(state.options[state.selected]));
  return { kind: 'choice', title: state.title, options: loginList.options, selected };
}
async function agentLoginStart(id, target, action) {
  const cmd = loginCommand(id, target, action);
  if (!cmd) throw new Error(`no sign-in page for ${id}`);
  await tmux('kill-session', '-t', LOGIN_WIN).catch(() => {});
  loginId = id;
  loginSawLink = false;
  loginList = null;
  loginWalk = null;
  rmSync(LOGIN_URL, { force: true });
  mkdirSync(join(CONF, 'agy-usage'), { recursive: true }); // an empty folder for agy, pi and Oh My Pi
  writeFileSync(SAVE_URL, `#!/bin/sh\nprintf '%s\\n' "$1" > "${LOGIN_URL}"\n`, { mode: 0o755 });
  // The marker line tells the parser that the command ended, and with which code. The window stays a minute for the last read.
  // 70 rows: a long list (Hermes has 45 providers) shows whole, so each row can be picked.
  await tmux('new-session', '-d', '-s', LOGIN_WIN, '-n', 'login', '-x', '110', '-y', '70', '-c', HOME, 'sh', '-c',
    `export PATH="$HOME/.local/bin:$PATH" BROWSER="${SAVE_URL}"; ${cmd}; echo "[exit $?]"; sleep 60`);
  const type = LOGIN_TYPE[id];
  if (type) {
    for (let i = 0; i < 50; i++) {
      const t = await tmux('capture-pane', '-p', '-t', LOGIN_WIN).catch(() => '');
      if (/\/ commands|Type to search|Tip:|ctrl\+c/i.test(t)) break;
      await new Promise(r => setTimeout(r, 500));
    }
    await tmux('send-keys', '-t', LOGIN_WIN, '-l', type);
    // A completion popup can take the first Enter (Oh My Pi): wait, press Enter, and press it again while the command still
    // sits in the input line.
    for (let i = 0; i < 3; i++) {
      await new Promise(r => setTimeout(r, 800));
      await tmux('send-keys', '-t', LOGIN_WIN, 'Enter');
      await new Promise(r => setTimeout(r, 1200));
      const t = await tmux('capture-pane', '-p', '-t', LOGIN_WIN).catch(() => '');
      // Done when a list or a link opened; the typed line can stay in view under the list, so test the screen first.
      if (loginScreenState(t).kind !== 'wait' || !t.split('\n').slice(-4).some(l => l.trimEnd().endsWith(type))) break;
    }
  }
}
async function agentLoginRead() {
  let text = '';
  try { text = await tmux('capture-pane', '-p', '-J', '-t', LOGIN_WIN); } catch { return { kind: 'none' }; }
  if (loginId === 'antigravity') {
    // The screens of agy: the trust question of the folder, the login method, the link with a code field, its prompt when signed in.
    if (/trust the contents|Select login method/i.test(text)) { await tmux('send-keys', '-t', LOGIN_WIN, 'Enter'); return { kind: 'wait' }; }
    if (/for shortcuts/i.test(text)) { await tmux('kill-session', '-t', LOGIN_WIN).catch(() => {}); return { kind: 'done', text: 'Signed in' }; }
  }
  let state = loginScreenState(text);
  if (loginWalk) return { kind: 'wait' };
  if (state.kind === 'choice' && state.more) {
    loginWalk = wholeList(state);
    try { state = await loginWalk; } finally { loginWalk = null; }
  }
  if (state.kind === 'link') loginSawLink = true;
  else if (state.kind === 'wait' && loginSawLink && LOGIN_TYPE[loginId]) state = { kind: 'done', text: 'Signed in' };
  // The link that the CLI gave the browser beats the one on the screen.
  let saved = '';
  try { saved = readFileSync(LOGIN_URL, 'utf8').trim(); } catch {}
  if (saved.startsWith('https://') && (state.kind === 'link' || (state.kind === 'wait' && !loginSawLink))) {
    loginSawLink = true;
    return { kind: 'link', url: saved, code: state.code || null, input: /paste (the authorization )?code/i.test(text) ? 'code' : null };
  }
  return state;
}

// Antigravity usage: `agy -p "/usage" --output-format json` returns structured 5h and weekly quotas for Gemini and Claude/GPT
// in ~1-2 s with 0 turns and 0 tokens. Event-driven to avoid idle phone drain: refreshes immediately when an Antigravity
// turn finishes (debounced 15 s), every 60 s only while an Antigravity turn is actively running, and on demand in Usage/Settings.
const AGY_SETTINGS = join(HOME, '.gemini', 'antigravity-cli', 'settings.json');
const AGY_OAUTH = join(HOME, '.gemini', 'antigravity-cli', 'antigravity-oauth-token');
const AGY_ACTIVE_POLL_MS = 60_000;
const AGY_TURN_DEBOUNCE_MS = 15_000;
const agySignedIn = () => { try { return existsSync(AGY_OAUTH) && statSync(AGY_OAUTH).size > 0; } catch { return false; } };
const agyBusyNow = () => {
  for (const [sf, run] of headlessRuns) if (sf.endsWith('.antigravity.json') && run.parser?.state?.busy) return true;
  return false;
};
const agyOpenNow = () => {
  for (const [sf] of headlessRuns) if (sf.endsWith('.antigravity.json')) return true;
  return false;
};
let agyPlanPoll = { data: null, raw: null, at: 0, stale: true, next: 0, busy: false };

async function agyUsage(force = true) {
  if (agyPlanPoll.busy) return agyPlanPoll.raw ? { ok: true, ...agyPlanPoll.raw } : { ok: false, error: 'A check is running' };
  const now0 = Date.now();
  if (!force && agyPlanPoll.raw && now0 < agyPlanPoll.next) return { ok: true, ...agyPlanPoll.raw };
  agyPlanPoll.busy = true;
  try {
    const bin = join(HOME, '.local', 'bin', 'agy');
    const out = await run(existsSync(bin) ? bin : 'agy', ['usage', '--json'], { timeout: 25_000 }).catch(e => String(e.stdout || e.message || ''));
    const parsed = agyUsageJson(out);
    const now = Date.now();
    if (parsed.ok) {
      agyPlanPoll = {
        data: { fiveHour: parsed.fiveHour, sevenDay: parsed.sevenDay, windows: parsed.windows || [] },
        raw: { account: parsed.account, groups: parsed.groups },
        at: now, stale: false, next: now + AGY_ACTIVE_POLL_MS, busy: false,
      };
      planVersion++;
      return { ok: true, account: parsed.account, groups: parsed.groups };
    }
    agyPlanPoll = { ...agyPlanPoll, stale: true, next: now + AGY_ACTIVE_POLL_MS, busy: false };
    return { ok: false, error: parsed.error || 'Could not read Antigravity usage' };
  } finally {
    agyPlanPoll.busy = false;
  }
}

// Antigravity Orchestrator planner & executor settings in ~/.gemini/antigravity-cli/settings.json.
const AGY_PLANNERS = ['Gemini 4 Neon', 'Gemini 4 Carbon', 'Claude Opus 5.5'];
const AGY_EXECUTORS = ['Gemini 4 Hydrogen', 'Gemini 4 Neon', 'Claude Sonnet 5.5'];
const AGY_ORCH_EFFORTS = {
  'Gemini 4 Neon': ['Low', 'Medium', 'High', 'XHigh'],
  'Gemini 4 Hydrogen': ['Low', 'Medium', 'High', 'XHigh'],
  'Gemini 4 Carbon': ['Low', 'Medium', 'High'],
  'Claude Opus 5.5': ['Low', 'Medium', 'High'],
  'Claude Sonnet 5.5': ['Low', 'Medium', 'High'],
};
function agyOrchestratorState() {
  let doc = {};
  try { doc = JSON.parse(readFileSync(AGY_SETTINGS, 'utf8')); } catch {}
  const orch = doc?.orchestrator && typeof doc.orchestrator === 'object' ? doc.orchestrator : {};
  const expand = names => names.flatMap(n => (AGY_ORCH_EFFORTS[n] || ['Low', 'Medium', 'High']).map(e => `${n} (${e})`));
  return {
    planner: typeof orch.planner === 'string' ? orch.planner : 'Gemini 4 Neon (Medium)',
    executor: typeof orch.executor === 'string' ? orch.executor : 'Gemini 4 Hydrogen (Medium)',
    planners: expand(AGY_PLANNERS),
    executors: expand(AGY_EXECUTORS),
  };
}
function agyOrchestratorSave(planner, executor) {
  let doc = {};
  try { doc = JSON.parse(readFileSync(AGY_SETTINGS, 'utf8')); } catch {}
  const cur = doc.orchestrator && typeof doc.orchestrator === 'object' ? doc.orchestrator : {};
  const valid = s => typeof s === 'string' && /^[\w .()-]{3,80}$/.test(s.trim());
  const next = {
    ...cur,
    ...(valid(planner) && { planner: planner.trim() }),
    ...(valid(executor) && { executor: executor.trim() }),
  };
  doc.orchestrator = next;
  mkdirSync(dirname(AGY_SETTINGS), { recursive: true });
  writeAtomic(AGY_SETTINGS, JSON.stringify(doc, null, 2) + '\n');
  return agyOrchestratorState();
}

/**
 * The suggestion of a Claude Code window (the dim text in its empty input box), or null. The plain screen tells
 * cheaply whether the prompt line has text; only then a styled capture shows whether that text is dim.
 */
async function suggestionOf(name, window, state, text) {
  if (!isClaude(window) || state.busy || state.prompt) return null;
  if (!/^\s*❯\s+\S/m.test(text)) return null;
  try { return ghostSuggestion(parseStyled(await tmux('capture-pane', '-p', '-e', '-t', name))); } catch { return null; }
}

// Headless Claude Code windows (the chat-only mode). The process runs in a tmux window with no screen: mttyd writes JSON lines into a
// pipe (<status file>.in) and follows the JSON lines that it writes to <status file>.stream. A marker file (.headless) names such a window.
// The state of the process (busy, the questions it asks) lives here, for every client.
const headlessRuns = new Map(); // status file -> { sf, parser, offset, rest, fd }
const HL_MODES = { default: 'manual', acceptEdits: 'acceptEdits', plan: 'plan', auto: 'auto', bypassPermissions: 'bypassPermissions' };
function headlessFor(sf) {
  let run = headlessRuns.get(sf);
  if (run) return run;
  if (!existsSync(`${sf}.headless`)) return null;
  run = { sf, parser: streamParser(() => []), offset: 0, rest: '', fd: null };
  // Before the first message the process has said nothing: the pill shows what the window was started with.
  const marker = readJson(`${sf}.headless`);
  if (marker.sessionId) run.parser.state.sessionId = marker.sessionId;
  if (marker.mode) run.parser.state.permissionMode = marker.mode === 'manual' ? 'default' : marker.mode;
  if (marker.model && /^claude-/.test(marker.model)) run.parser.state.model = marker.model;
  if (marker.effort) run.parser.state.effort = marker.effort;
  headlessRuns.set(sf, run);
  return run;
}
// Reads what the process has written since the last call and updates its state.
const STREAM_CHUNK = 4 * 1024 * 1024;
function headlessSync(run) {
  let size;
  try { size = statSync(`${run.sf}.stream`).size; } catch { return run; }
  if (size < run.offset) { run.offset = 0; run.rest = ''; run.decoder = null; run.parser = streamParser(() => []); }
  if (size === run.offset) return run;
  let fd;
  try { fd = openSync(`${run.sf}.stream`, 'r'); } catch { return run; } // a restart removed the file
  // At most STREAM_CHUNK in one call: after a restart of mttyd the stream of a long chat is read from its start, and one read
  // of all of it held the event loop of every client (and a file over the string limit threw). The next calls read on.
  const buf = Buffer.alloc(Math.min(size - run.offset, STREAM_CHUNK));
  try { readSync(fd, buf, 0, buf.length, run.offset); } finally { closeSync(fd); }
  const hadOffset = run.offset > 0;
  const turnsBefore = run.parser.state.turns;
  run.offset += buf.length;
  // A UTF-8 character can lie across two reads: the decoder keeps its first bytes for the next read.
  const lines = (run.rest + (run.decoder ??= new StringDecoder('utf8')).write(buf)).split('\n');
  run.rest = lines.pop();
  for (const line of lines) run.parser.feed(line);
  // Event-driven Antigravity quota refresh: update right after a real turn ends (debounced) with zero idle polling.
  if (hadOffset && run.sf.endsWith('.antigravity.json') && run.parser.state.turns > turnsBefore && clients.size && agySignedIn() && Date.now() - agyPlanPoll.at >= AGY_TURN_DEBOUNCE_MS) {
    agyUsage(true).catch(() => {});
  }
  return run;
}
// A user message went into the pipe: the turn starts now.
function markSent(run) {
  run.parser.state.busy = true;
  run.parser.state.sentAt = Date.now();
  if (!run.parser.state.since) run.parser.state.since = Date.now();
}
// Writes one JSON line into the input pipe of a chat-only run (fifo.js): never into a pipe with no reader or an old FIFO.
function headlessWrite(run, message) {
  return writePipe(run, Buffer.from(jsonLine(message)));
}
// Closes the pipe of a headless run and forgets the run.
function dropHeadless(sf) {
  const run = headlessRuns.get(sf);
  if (run) closePipe(run);
  headlessRuns.delete(sf);
}
// The headless run of the window of a session, or null.
async function headlessOf(session) {
  try {
    const win = (await tmux('display-message', '-p', '-t', session, '#{window_name}')).trim();
    return headlessCapable(win) ? headlessFor(statusFile(session, win)) && headlessSync(headlessFor(statusFile(session, win))) : null;
  } catch { return null; }
}
// A permission request that the hook bridge (hook.mjs) holds for the app. Claude Code gives the whole request, so the card needs no screen parsing.
function pendingPermission(sf, text) {
  const hl = headlessFor(sf);
  if (hl) {
    const r = [...headlessSync(hl).parser.state.pending.values()][0];
    return r && { ...r, headless: hl, requestId: r.id, ...permissionCard({ tool: r.tool, input: r.input, suggestions: r.suggestions }) };
  }
  const dir = dirname(sf), prefix = `${basename(sf)}.perm.`;
  let best = null;
  for (const f of safeList(dir).filter(f => f.startsWith(prefix) && f.endsWith('.json'))) {
    const base = join(dir, f.slice(0, -5));
    if (existsSync(`${base}.answer`)) continue;
    let req;
    try { req = JSON.parse(readFileSync(`${base}.json`, 'utf8')); } catch { continue; }
    let alive = true;
    try { process.kill(req.pid, 0); } catch { alive = false; }
    // The dialog is gone from the screen: the user answered in the terminal and no later event came yet. The first seconds give the dialog time to show.
    const gone = dialogGone(req.at, Date.now(), text);
    if (!alive || gone) { try { writeFileSync(`${base}.answer`, '{}'); } catch {} continue; }
    if (!best || req.at < best.at) best = { ...req, base };
  }
  return best && { ...best, ...permissionCard(best) };
}

// Claude Code waits for something that has no card in the app (a dialog of an MCP server, a picker, a screen of a new version).
// The Notification hook says so, or a dialog footer ("Esc to cancel") sits at the bottom of the screen. The app then offers the terminal.
function waitingOther(sf, text) {
  const foot = hasDialogFoot(text);
  let n = null;
  try { n = JSON.parse(readFileSync(`${sf}.notify`, 'utf8')); } catch {}
  // The user answered in the terminal and no later event came yet. The first seconds give the dialog time to show.
  if (notifyStale(n, foot, Date.now())) { rmSync(`${sf}.notify`, { force: true }); n = null; }
  const asked = n && /^(permission_prompt|elicitation_dialog)$/.test(n.type);
  if (!foot && !asked) return null;
  return { type: n?.type || 'dialog', message: n?.message || 'A dialog is open in the terminal.' };
}

// A report for a glitch: what the screen shows, what the hooks said and how mttyd read it. It stays on the phone.
async function glitchReport(session) {
  const window = (await tmux('display-message', '-p', '-t', session, '#{window_name}')).trim();
  const sf = statusFile(session, window);
  const text = await screen(session);
  const tail = f => { try { return readFileSync(f, 'utf8').split('\n').slice(-60).join('\n'); } catch { return '(none)'; } };
  const status = readJson(sf);
  const out = [
    `mtty report ${new Date().toISOString()}`, `session ${session}, window ${window}`,
    `version ${status.version || '?'}, model ${status.model?.id || '?'}`,
    '', '--- screen ---', text, '--- hook log (last 60) ---', tail(`${sf}.log`), '--- notify ---', tail(`${sf}.notify`),
    '--- prompt as mttyd read it ---', JSON.stringify(parsePrompt(text)),
  ].join('\n');
  const dir = join(HOME, '.local', 'share', 'mtty', 'reports');
  mkdirSync(dir, { recursive: true });
  const path = join(dir, `${Date.now()}.txt`);
  writeFileSync(path, out);
  return path;
}

// sessions() runs a tmux call and a screen capture for each session. The status tick of each app link and the watcher call it
// every 1 to 1.5 s: one result serves all callers for SESSIONS_TTL ms. A tmux call that changes sessions drops it (tmux()).
const SESSIONS_TTL = 500;
function sessions() {
  if (sessionsCache && Date.now() - sessionsCache.at < SESSIONS_TTL) return sessionsCache.p;
  const p = sessionsNow();
  sessionsCache = { at: Date.now(), p };
  p.catch(() => { sessionsCache = null; });
  return p;
}
async function sessionsNow() {
  let out = '';
  // The PTY host runs the sessions; tmux is only the fallback and is mostly empty. An empty tmux is asked again only after
  // mttyd changed it, or after 30 s (a `tmux -L mtty` from a shell): a spawn of tmux twice a second cost battery for nothing.
  if (!(tmuxEmptyAt && Date.now() - tmuxEmptyAt < 30_000)) {
    try { out = await tmux('list-sessions', '-F', FMT); } catch {} // no server yet
    tmuxEmptyAt = out.trim() ? 0 : Date.now();
  }
  // A host session gives the same fields as a line of list-sessions.
  const hosted = (await hostSessions()).map(x => [x.id, x.cwd || HOME, x.name || 'shell', x.title || '', String(x.clients), String(Math.floor(x.created / 1000))].join('\t'));
  // A hidden window of mttyd (OpenCode accounts, agent sign-in, Antigravity usage) has a name that starts with "_": it is no session.
  return Promise.all([...hosted, ...out.trim().split('\n').filter(l => l && !l.startsWith('_'))].map(async line => {
    const [name, path, win, title, attached, created] = line.split('\t');
    // A tmux session that mttyd did not start (an agent or the user ran `tmux new -s job`) has a window name of no
    // agent: it is a shell.
    const window = HARNESS[win] ? win : 'shell';
    createdAt.set(name, Number(created) * 1000);
    const sf = statusFile(name, window);
    // A chat-only window has no screen to read: its state comes from the stream (no capture-pane).
    const hl = headlessCapable(window) ? headlessFor(sf) : null;
    const text = hl ? '' : await screen(name);
    let ready = true;
    if (isPi(window) && !hl) ready = piConns.has(`${sf}.pisock`); // chat only has no extension socket: the stream says it all
    else ready = true;
    // A shell sets the pane title to the host name: that says nothing, so the app shows the session name instead.
    const state = screenState(hl ? '' : text, window);
    // OSC 7501 of the program (PTY host only) is exact; the screen check stays for a program that does not send it.
    const st = hostList.find(x => x.id === name)?.status?.state;
    state.busy = hl ? headlessSync(hl).parser.state.busy : st && st !== 'clear' ? st === 'working' : steadyBusy(name, state.busy);
    if (hl) state.mode = HL_MODES[hl.parser.state.permissionMode] || null;
    if (hl) { state.shells = hl.parser.state.bg.size; state.shellTools = [...hl.parser.state.bg.values()]; state.cronTools = cronTools(hl.parser.state); } // chat only has no footer to count them
    const perm = isClaude(window) || hl ? pendingPermission(sf, text) : null;
    if (perm) state.prompt = perm.prompt;
    // Chat only: a bridge that signs its agent in over ACP names the link of the sign-in page (headless.js, auth).
    const login = hl ? acpLogin(headlessSync(hl).parser.state.auth, window) : await loginState(name, text);
    const waiting = isClaude(window) && !hl && !state.prompt && !login ? waitingOther(sf, text) : null;
    // The app shows the plain title (plainTitle: no spinner glyph, no agent prefix).
    // pi and Oh My Pi put their state in the title ("π ⠦ PONG", "π > PONG"): it changes each tick. They get no title, so the
    // app shows the stable session name.
    const plain = isPi(window) ? '' : plainTitle(title);
    // The conversation id: a resume of a chat that is open already opens this session (see chatOpenIn). Two processes on one
    // conversation break it.
    const chat = (hl ? hl.parser.state.sessionId || readJson(`${sf}.headless`).sessionId : isClaude(window) ? readJson(sf).session_id : chatIds.get(name)) || null;
    const rl = isClaude(window) && !hl ? readJson(sf).rate_limits : null;
    const limit = isClaude(window) ? limitOf(window, hl ? hl.parser.state.limits : rl && { fiveHour: rl.five_hour || null, sevenDay: rl.seven_day || null }, hl?.parser.state.error, text)
      : otherLimit(name, hl, text);
    if (limit) autoWait(name, limit, hl);
    const update = window === 'codex' && hl ? codexUpdate() : null;
    // A window that follows a chat that runs outside mtty (markExternal): the other process while it lives. It takes a
    // message (the takeover) only after that process ended.
    const ext = externalOf(name, window);
    if (ext) ready = !ext.alive;
    return { name, path, project: projectOf(path), window, caps: capsOf(kindOf(window), modeOf(hl)), chat, limit: limit && { ...limit, wait: limitWaits.has(name), at: limitWaits.get(name) || limit.resetsAt || null }, external: ext?.alive ? { pid: ext.pid, since: ext.since } : null, update, title: titleShown(plain, chat) || liveTitle(name, window, path, chat), ...state, suggestion: hl ? null : await suggestionOf(name, window, state, text), ready, login, waiting, headless: !!hl, attached: attached !== '0', ...(lastReplies.has(name) ? { reply: lastReplies.get(name).text, replyAt: lastReplies.get(name).at } : {}), ...(isHosted(name) ? { hosted: true } : {}) };
  }));
}

async function setup() {
  // The options apply to the whole tmux server; start it with a session that ends at once.
  await tmux('start-server', ';', 'set', '-g', 'status', 'off', ';', 'set', '-g', 'escape-time', '0', ';',
    'set', '-g', 'history-limit', '50000', ';', 'set', '-g', 'mouse', 'on', ';',
    'set', '-g', 'default-terminal', 'tmux-256color', ';', 'set', '-g', 'focus-events', 'on', ';', 'set', '-g', 'extended-keys', 'on', ';', 'set', '-g', 'extended-keys-format', 'csi-u', ';', 'set', '-g', 'exit-empty', 'off', ';',
    // A key of our own that does nothing: a view that sends it becomes the latest client, so the window takes its size
    // (window-size latest). Without it, a view stayed at the size of a smaller one (a bubble) and tmux drew dots around it.
    'set', '-g', 'user-keys[0]', LATEST_KEY, ';', 'bind', '-n', 'User0', 'refresh-client').catch(() => {});
  // The app's terminal does links (OSC 8), underline styles and colors, 24-bit color and synchronized output:
  // tmux sends them on only for an outer terminal with these features. -a adds to the defaults of tmux (cursor
  // style and color, titles); the check stops a second copy when mttyd starts again on a running tmux server.
  const features = await tmux('show', '-s', 'terminal-features').catch(() => '');
  if (!String(features).includes('hyperlinks')) {
    await tmux('set', '-as', 'terminal-features', '*:hyperlinks:usstyle:RGB:sync:clipboard:focus:extkeys').catch(() => {});
  }
  // One wheel event scrolls 1 line, not the 5 of tmux: the app sends one event for each row of a finger drag.
  // The separator is '\\;', not ';': a bare ';' ends the bind command, so the key only did select-pane and never scrolled.
  for (const table of ['copy-mode', 'copy-mode-vi']) {
    await tmux('bind', '-T', table, 'WheelUpPane', 'select-pane', '\\;', 'send', '-N1', '-X', 'scroll-up').catch(() => {});
    await tmux('bind', '-T', table, 'WheelDownPane', 'select-pane', '\\;', 'send', '-N1', '-X', 'scroll-down').catch(() => {});
  }
  // A tmux server from an older mttyd can still hold the variables of an SSH login.
  const env = await tmux('show-environment', '-g').catch(() => '');
  for (const line of env.split('\n')) {
    const k = line.replace(/^-/, '').split('=')[0];
    if (STRIP_ENV.test(k)) await tmux('set-environment', '-g', '-u', k).catch(() => {});
  }
}

/**
 * Claude Code asks for a theme, the security notes and trust in the folder the first time it opens one.
 * A message sent into those screens is lost, so mttyd answers them and the user gets a ready prompt.
 */
const CLAUDE_FIRST_RUN = [
  [/Press Enter to continue/i, 'Enter'],
  [/Do you trust this folder\?/i, 'Down Enter'],
  [/Auto \(match terminal\)|Choose the text style/i, 'Enter'],
];
async function settleClaude(session) {
  for (let i = 0; i < 20; i++) {
    await new Promise(r => setTimeout(r, 700));
    const text = await screen(session);
    if (!text) return;
    // The trust screen of newer versions ("Accessing workspace") selects "No, exit" first: pick the trust option by its text.
    const trust = parsePrompt(text)?.options.findIndex(o => /^Yes, I trust this folder/.test(o)) ?? -1;
    if (trust >= 0) { await answer(session, trust).catch(() => {}); continue; }
    const hit = CLAUDE_FIRST_RUN.find(([re]) => re.test(text));
    if (hit) { await tmux('send-keys', '-t', session, ...hit[1].split(' ')); continue; }
    if (/^\s*[❯>]\s*$/m.test(text)) return; // the empty prompt is there: the window is ready
  }
}

async function chatOpenIn(id) {
  return (await sessionsNow()).find(x => x.chat === id)?.name || null;
}

// One start at a time: two starts with one name must not choose the same id.
let newChain = Promise.resolve();
function newSession(args) {
  const run = newChain.then(() => newSessionNow(args)).then(id => { respawned(id); return id; });
  newChain = run.catch(() => {});
  return run;
}
async function newSessionNow({ name, cwd, harness = 'claude', mode, bypass, shell, model, effort, resume, headless }) {
  const cmd = Object.hasOwn(HARNESS, harness) ? HARNESS[harness] : null;
  if (!cmd) throw new Error(`unknown harness: ${harness}`);
  const dir = cwd || HOME;
  // A missing folder: tmux and the host start the agent in HOME, and the chat reader looks in the project of the asked folder,
  // so the chat stays empty.
  if (!statSync(dir, { throwIfNoEntry: false })?.isDirectory()) throw new Error(`No such folder: ${dir}`);
  // No leading "_": that marks a hidden window of mttyd (sessionsNow).
  const base = (name || basename(dir) || 'home').replace(/[^\w-]/g, '-').replace(/^_+/, '') || 'home';
  // A second session in one folder gets a number, so a new shell does not land in the window of the chat.
  let id = base;
  if (!resume) {
    const taken = new Set([...(await tmux('list-sessions', '-F', '#{session_name}').catch(() => '')).split('\n'), ...(await hostSessions()).map(x => x.id)]);
    for (let n = 2; taken.has(id); n++) id = `${base}-${n}`;
  }
  if (isUnsupported(partOf(kindOf(harness), 'terminal'))) headless = true; // DeepSeek Harness has no terminal interface
  if (headless && !headlessCapable(harness)) throw new Error(HEADLESS_NOTE);
  // Linked accounts share one transcript folder, so History names the first account for every chat. A resume of a chat
  // that runs already gives its session: two Claude Code processes on one transcript break it.
  if (resume) { const open = await chatOpenIn(resume); if (open) return open; }
  // A chat that runs outside mtty gets a window that follows it read only: a second process on it would break it.
  // A send takes it over after the other process ended (takeOver).
  const outside = resume ? await outsideOf(harness, dir, resume) : null;
  const wanted = { headless: !!headless, mode, bypass, shell, model, effort };
  if (outside) headless = false;
  // `claude -p` cannot sign in: an account with no login starts in the terminal, where the sign-in becomes a card.
  if (headless && isClaude(harness) && !claudeSignedIn(harness)) headless = false;
  // A headless chat names its session id at the start: the transcript file and a later switch to the terminal need it.
  const sessionId = headless ? resume || randomUUID() : undefined;
  // A module or a tool installed since the last start shows in the notes of the new session (Claude Code writes its own).
  if (!isClaude(harness)) writeAgentNotes();
  // A resume keeps the model and the effort of the chat.
  // An explicit model or effort of the app wins. A value that the harness refuses now (a model that left the list) is dropped.
  const kept = !!resume && !model && !effort;
  if (kept) ({ model, effort } = resumeSettings(harness, dir, resume));
  const opts = { mode, bypass, shell, model: model || undefined, effort: effort || undefined, resume, cwd: dir, headless, sessionId };
  const command = outside ? watchCommand(outside) : withShell(harness, kept ? commandWithFallback(harness, opts, u => ({ model, effort } = u)) : harnessCommand(harness, opts), shell);
  const restore = isPi(harness) ? resume : undefined;
  const ready = name => {
    if (outside) markExternal(name, harness, dir, resume, outside, { ...wanted, model: wanted.model || model, effort: wanted.effort || effort });
    else if (isClaude(harness) && !headless) settleClaude(name);
    return name;
  };
  if (hostNew()) {
    // One program for each host session: a resumed chat gets its own session, not a window in the session of its project.
    if (resume) {
      const taken = new Set([...(await tmux('list-sessions', '-F', '#{session_name}').catch(() => '')).split('\n'), ...(await hostSessions()).map(x => x.id)]);
      for (let n = 2; taken.has(id); n++) id = `${base}-${n}`;
    }
    forgetSession(id); // a host session is always new: one program for each
    if (resume) chatIds.set(id, resume); else chatIds.delete(id);
    const env = envPair(harness === 'shell' ? freshStatus(id, harness) : fresh(id, harness, restore, sessionId, mode, model, effort));
    await (await host()).request('spawn', { id, name: harness, file: '/bin/sh', args: ['-c', command], cwd: dir, env: hostEnv(id, env), cols: 80, rows: 24 });
    sessionsCache = null;
    await hostSessions();
    return ready(id);
  }
  // The chat reader of a resumed window follows the chat that was resumed, not a newer one of the folder.
  const have = await tmux('has-session', '-t', `=${id}`).then(() => true, () => false);
  // A new session starts empty; a poll that missed this name before now must not forget the state written below.
  if (have) missingPolls.delete(id); else forgetSession(id);
  if (resume) chatIds.set(id, resume); else chatIds.delete(id);
  if (resume) {
    // The project may have a session already: the resumed chat gets a window in it.
    if (have) {
      const names = (await tmux('list-windows', '-t', `=${id}`, '-F', '#{window_name}')).split('\n');
      if (names.includes(harness)) throw new Error(`This project has a ${harness} window open. Close it first.`);
      await tmux('new-window', '-t', `=${id}:`, '-c', dir, '-n', harness, '-e', fresh(id, harness, restore, sessionId, mode, model, effort), '-e', `MTTY_SESSION=${id}`, command);
      return ready(id);
    }
  }
  await tmux('new-session', '-d', '-s', id, '-c', dir, '-n', harness, '-e', fresh(id, harness, restore, sessionId, mode, model, effort), '-e', `MTTY_SESSION=${id}`, command);
  ready(id);
  return id;
}

// The model and the effort that the chat [id] used last, from the store of its agent (stores.js). Hermes keeps its own on a
// resume (`hermes chat -r` refuses -m); an agent with no store that mttyd reads gives none.
function resumeSettings(harness, cwd, id) {
  const none = { model: null, effort: null };
  const kind = kindOf(harness);
  if (kind === 'claude') return claudeLast(join(CONFIG_DIR(harness), 'projects', cwd.replace(/[^a-zA-Z0-9]/g, '-'), `${id}.jsonl`));
  if (kind === 'codex') { const f = codexResumeFile(id); return f ? codexLast(f) : none; }
  if (kind === 'pi') return /^[\w.-]+\.jsonl$/.test(id) ? piLast(join(piHistory(harness), id)) : none;
  if (kind === 'opencode') {
    let db;
    try { db = ocDb(); return opencodeLast(db, id); } catch { return none; } finally { try { db?.close(); } catch {} }
  }
  if (kind === 'antigravity') return /^[\w-]{1,80}$/.test(id) ? agyLast(join(AGY_CHAT, `${id}.jsonl`)) : none;
  return none;
}
// The command of [harness] with [opts] and the model and effort of a resumed chat. A value that the harness refuses now
// (a model that left its list) is dropped: the window still starts. [used] gets the values in the command.
function commandWithFallback(harness, opts, used) {
  let error;
  for (const drop of [{}, { effort: undefined }, { model: undefined }, { model: undefined, effort: undefined }]) {
    const o = { ...opts, ...drop };
    try { const command = harnessCommand(harness, o); used({ model: o.model, effort: o.effort }); return command; } catch (e) { error ??= e; }
  }
  throw error;
}

// A chat that runs outside mtty: { pid, since }, or null. A Codex rollout with no process to name: pid null (withExternal).
async function outsideOf(harness, cwd, id) {
  const x = (await externalNow()).get(id);
  if (x) return x;
  if (harness !== 'codex') return null;
  const file = codexResumeFile(id);
  let m = 0;
  try { m = statSync(file).mtimeMs; } catch { return null; }
  const live = await sessions().catch(() => []);
  return Date.now() - m < RECENT_MS && !live.some(s => s.window === 'codex' && s.path === cwd) ? { pid: null, since: Math.round(m) } : null;
}
// The program of a window that follows an outside chat: a note on the screen, then nothing. It never writes to the chat.
function watchCommand(outside) {
  const who = outside.pid ? `process ${outside.pid}` : 'another program';
  return `printf '%s\\n' 'This chat runs outside mtty (${who}).' 'mtty shows it here and does not write to it.' 'When that process ends, send a message to continue the chat here.'; exec sleep 2147483647`;
}
// The marker of a window that follows an outside chat (<status file>.external): the other process, the chat, and the
// options that a takeover starts the agent with. A Claude Code window also gets a status file that names the transcript,
// the model and the effort: the reader of a terminal window then follows the chat with no Claude Code process.
function markExternal(session, harness, cwd, id, outside, wanted) {
  const sf = statusFile(session, harness);
  writeAtomic(`${sf}.external`, JSON.stringify({ ...outside, procStart: outside.pid ? procStart(outside.pid) : null, id, harness, cwd, wanted }));
  if (isClaude(harness)) {
    const name = claudeModels(harness).find(m => m.id === wanted.model)?.name || (wanted.model && prettyModel(wanted.model)) || null;
    const transcript = join(CONFIG_DIR(harness), 'projects', cwd.replace(/[^a-zA-Z0-9]/g, '-'), `${id}.jsonl`);
    writeAtomic(sf, JSON.stringify({ session_id: id, transcript_path: transcript, ...(wanted.model ? { model: { id: wanted.model, display_name: name } } : {}), ...(wanted.effort ? { effort: { level: wanted.effort } } : {}) }));
  }
  sessionsCache = null;
}
// The outside chat of a window: { pid, since, alive, marker }, or null for a normal window. The process is alive while
// /proc has it with the same start time; a Codex rollout with no process is alive while it was written in the last 30 s.
function externalOf(session, harness) {
  const marker = readJson(`${statusFile(session, harness)}.external`);
  if (!marker.id) return null;
  let alive;
  if (marker.pid) alive = !!marker.procStart && procStart(marker.pid) === marker.procStart;
  else { try { alive = Date.now() - statSync(codexResumeFile(marker.id)).mtimeMs < RECENT_MS; } catch { alive = false; } }
  return { pid: marker.pid, since: marker.since, alive, marker };
}
// Refuses a write to a window that follows a chat that still runs outside mtty.
function refuseOutside(session, harness) {
  const x = externalOf(session, harness);
  if (x?.alive) throw new Error(`This chat runs outside mtty${x.pid ? ` (process ${x.pid})` : ''}. It stays read only until that process ends.`);
  return x;
}
// Takes over a followed chat after the outside process ended: the window starts the agent on the chat, with the options of
// the first open. Then it waits until the agent can take a message.
async function takeOver(session, harness, x) {
  const { id, cwd, wanted } = x.marker;
  const headless = wanted.headless && headlessCapable(harness) && (!isClaude(harness) || claudeSignedIn(harness));
  const sessionId = headless ? id : undefined;
  const opts = { mode: wanted.mode, bypass: wanted.bypass, shell: wanted.shell, model: wanted.model || undefined, effort: wanted.effort || undefined, resume: id, cwd, headless, sessionId };
  let used = {};
  const command = withShell(harness, commandWithFallback(harness, opts, u => (used = u)), wanted.shell);
  rmSync(`${statusFile(session, harness)}.external`, { force: true });
  chatIds.set(session, id);
  await respawnFresh(session, harness, cwd, command, isPi(harness) ? id : undefined, sessionId, wanted.mode, used.model, used.effort);
  sessionsCache = null;
  if (headless) return;
  if (isClaude(harness)) return settleClaude(session);
  // The other agents: the screen holds still for 1 s once the agent is ready, at most 15 s.
  let last = '', same = 0;
  for (let i = 0; i < 30 && same < 2; i++) {
    await new Promise(r => setTimeout(r, 500));
    const text = await screen(session).catch(() => '');
    same = text && text === last ? same + 1 : 0;
    last = text;
  }
}

// The environment of a new window. A headless window also gets its marker file: the sign for the readers that it has no screen.
function fresh(session, harness, restore, sessionId, mode, model, effort) {
  const env = freshStatus(session, harness, restore);
  if (sessionId) writeAtomic(`${statusFile(session, harness)}.headless`, JSON.stringify({ sessionId, mode: mode || null, model: model || null, effort: effort || null, at: Date.now() }));
  return env;
}

// The first lines of a chat file hold its folder and its first message. Returns null when it has neither.
function chatHead(file, firstText) {
  let cwd = null, title = null, local = false, script = false;
  let fd;
  try {
    fd = openSync(file, 'r');
    const buf = Buffer.alloc(CHUNK);
    let rest = '', pos = 0;
    // One line can hold a long paste (almost 1 MB): read chunk by chunk and parse whole lines only.
    while (!(cwd && title) && pos < HEAD_MAX) {
      const n = readSync(fd, buf, 0, CHUNK, pos);
      if (n <= 0) break;
      pos += n;
      const lines = (rest + buf.toString('utf8', 0, n)).split('\n');
      rest = lines.pop();
      for (const line of lines) {
        let e;
        try { e = JSON.parse(line); } catch { continue; }
        if (!e || typeof e !== 'object') continue;
        if (!cwd && (e.cwd || e.payload?.cwd)) cwd = e.cwd || e.payload.cwd;
        if (e.type === 'model_change' && /^local/.test(e.provider || '')) local = true;
        // A `claude -p` of a script or another agent (entrypoint sdk-cli): not a chat of the user. mtty's own runs say `mtty`.
        if (e.entrypoint === 'sdk-cli') script = true;
        if (!title) {
          const text = firstText(e);
          if (text?.trim()) title = text.trim().replace(/\s+/g, ' ').slice(0, 120);
        }
        if (cwd && title) break;
      }
    }
    // The end of a short file: the last line has no line end, and it is complete.
    if (!(cwd && title) && rest.trim()) {
      try {
        const e = JSON.parse(rest);
        if (!cwd && (e.cwd || e.payload?.cwd)) cwd = e.cwd || e.payload.cwd;
        if (!title) { const text = firstText(e); if (text?.trim()) title = text.trim().replace(/\s+/g, ' ').slice(0, 120); }
      } catch {}
    }
  } catch {} finally { try { if (fd !== undefined) closeSync(fd); } catch {} }
  return title && cwd && !local && !script ? { cwd, title } : null;
}
const CHUNK = 256 * 1024, HEAD_MAX = 4 * 1024 * 1024; // the head of a chat file: read up to 4 MB to find the folder and the first message
// A run that failed before its first turn (T-29) has a small file; a chat that ran has a real reply near its start.
const FAIL_HEAD = 1024 * 1024;
function readHead(file, max) {
  let fd;
  try {
    fd = openSync(file, 'r');
    const buf = Buffer.alloc(Math.min(max, fstatSync(fd).size));
    const n = readSync(fd, buf, 0, buf.length, 0);
    return buf.toString('utf8', 0, n);
  } catch { return ''; } finally { try { if (fd !== undefined) closeSync(fd); } catch {} }
}

// The title of a Claude Code chat, as its own /resume list shows it: the last agent name, else /rename title, else the AI title in the file.
function claudeTitle(file) {
  let fd;
  try {
    fd = openSync(file, 'r');
    const size = fstatSync(fd).size;
    const len = Math.min(size, TITLE_TAIL);
    const buf = Buffer.alloc(len);
    readSync(fd, buf, 0, len, size - len);
    const t = {};
    for (const line of buf.toString('utf8').split('\n')) {
      if (!/"(?:agentName|customTitle|aiTitle)"/.test(line)) continue;
      try { const e = JSON.parse(line); for (const k of ['agentName', 'customTitle', 'aiTitle']) if (typeof e[k] === 'string' && e[k].trim()) t[k] = e[k].trim(); } catch {}
    }
    return t.agentName || t.customTitle || t.aiTitle || null;
  } catch { return null; } finally { try { if (fd !== undefined) closeSync(fd); } catch {} }
}
const TITLE_TAIL = 512 * 1024;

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
  // An attached image comes as <image ...> and </image> text parts: they are not the message.
  const text = (p.content || []).map(c => c.text || '').filter(t => !/^<image\b[^>]*>$|^<\/image>$/.test(t)).join('\n').trim();
  return !text || CODEX_HIDDEN.test(text) ? null : text;
};
const piText = e => {
  const m = e.type === 'message' ? e.message : null;
  if (m?.role !== 'user') return null;
  return typeof m.content === 'string' ? m.content : (m.content || []).filter(x => x.type === 'text').map(x => x.text).join('\n');
};

// The chat files of this machine, one entry for each chat, newest first: { file, harness, id, modified, text | entry }.
// Claude Code keeps them by config folder, pi in the kept session files.
function chatFiles() {
  const found = [];
  const seenDirs = new Set(); // linked accounts share one transcript folder (claude-links.txt): list its chats once
  for (const harness of harnessList().filter(h => h !== 'shell' && isClaude(h))) {
    const root = join(CONFIG_DIR(harness), 'projects');
    for (const d of safeList(root)) {
      let real;
      try { real = realpathSync(join(root, d)); } catch { continue; }
      if (seenDirs.has(real)) continue;
      seenDirs.add(real);
      for (const f of safeList(join(root, d)).filter(f => f.endsWith('.jsonl'))) {
        const file = join(root, d, f);
        try { found.push({ file, harness, id: f.slice(0, -6), modified: statSync(file).mtimeMs, text: claudeText }); } catch {}
      }
    }
  }
  const kept = new Map(); // a file name once: the live copy and the kept copy are the same chat
  // The folder says the agent: <session>.<harness>.json.pi for a live window, the kept folder of each agent for the rest.
  const piDirs = [[PI_HISTORY, 'pi'], [piHistory('pimono'), 'pimono'],
    ...safeList(STATUS).filter(f => f.endsWith('.pi')).map(f => [join(STATUS, f), f.endsWith('.pimono.json.pi') ? 'pimono' : 'pi'])];
  for (const [dir, harness] of piDirs) {
    for (const file of piFiles(dir)) {
      let modified;
      try { modified = statSync(file).mtimeMs; } catch { continue; }
      const old = kept.get(basename(file));
      if (!old || modified > old.modified) kept.set(basename(file), { file, harness, id: basename(file), modified, text: piText });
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
        if (id) found.push({ file: path, harness: 'codex', id, modified: st.mtimeMs, text: codexText });
      }
    }
  };
  walk(join(HOME, '.codex', 'sessions'), 0);
  // The ACP agents with no own store: the bridge writes a Claude-format transcript for each session (<dir>/<session id>.jsonl).
  // Hermes keeps the chats of both modes in its database.
  for (const [harness, { dir }] of Object.entries(ACP_CHAT)) for (const f of partOf(harness, 'conversation', 'chat') === 'bridge' ? safeList(dir).filter(f => f.endsWith('.jsonl')) : []) {
    const file = join(dir, f);
    try { found.push({ file, harness, id: f.slice(0, -6), modified: statSync(file).mtimeMs, text: claudeText }); } catch {}
  }
  found.push(...hermesChats(), ...agyChats());
  // Cursor, Grok and DeepSeek Harness: the chats they list (session/list), also those made outside mtty (acpLists).
  for (const [harness, l] of acpLists.data) if (ACP_CHAT[harness]) found.push(...acpListedChats(harness, l.sessions, id => existsSync(join(ACP_CHAT[harness].dir, `${id}.jsonl`)), l.at));
  found.sort((a, b) => b.modified - a.modified);
  return uniqueChats(found, h => (h.text === claudeText && isClaude(h.harness) ? 'claude' : h.harness));
}

// The chats of this machine for History, newest first.
// The earlier chats that History lists, at most. The index keeps each read, so only new chats cost a read.
const HISTORY_MAX = 200;
const HEAD_VERSION = 2;
function chatHistory(limit = 60) {
  refreshAcpLists(); // in the background: the next History has the new lists
  const unique = chatFiles();
  // Reading the head and the tail of each chat file is slow. A chat file that has not changed keeps its entry from the index.
  const old = historyIndex(), index = {};
  const owners = claudeOwners();
  const list = [];
  for (const h of unique) {
    if (list.length >= limit) break;
    const key = `${h.harness}:${h.file}`;
    const claude = h.text === claudeText;
    // An entry of the index from before the `failed` field is read again (Claude Code chats only).
    // v: the version of the head rules (2: a script run is no chat). An entry of an older version is read again.
    let entry = h.entry ? { m: h.modified, e: h.entry } : old[key]?.m === h.modified && old[key].v === HEAD_VERSION ? old[key] : null;
    if (!entry) {
      const head = chatHead(h.file, h.text);
      entry = { m: h.modified, v: HEAD_VERSION, e: head && { ...head, title: (claude && claudeTitle(h.file)) || head.title, ...(claude && { failed: runFailure(readHead(h.file, FAIL_HEAD)) }) } };
    }
    if (!h.entry) index[key] = entry;
    if (entry.e) list.push({ id: h.id, harness: (h.text === claudeText && owners.get(h.id)) || h.harness, ...entry.e, ...(savedTitles()[h.id] ? { title: savedTitles()[h.id] } : {}), modified: h.modified });
  }
  try { mkdirSync(dirname(HISTORY_INDEX), { recursive: true }); writeAtomic(HISTORY_INDEX, JSON.stringify(index)); historyIndexMem = index; } catch {}
  queueTitles(list);
  return list;
}

// Made titles (titles.js): a chat of an agent with no own title, whose first message is long, gets a short title from Haiku
// through a signed-in Claude Code (its own login; no tools, no saved session). One call at a time; a chat that failed is not
// tried again until mttyd restarts. The title goes to the kept titles, so History, Recent and the window show it.
const titleTried = new Set();
let titleBusy = false;
function queueTitles(list) {
  // The file no-model-titles in CONF turns the titles off: a test system that must call no paid or plan model sets it.
  if (existsSync(join(CONF, 'no-model-titles'))) return;
  const todo = list.filter(h => TITLE_KINDS.has(h.harness) && !savedTitles()[h.id] && !titleTried.has(h.id) && needsTitle(h.title)).slice(0, 5);
  if (!todo.length || titleBusy) return;
  const account = claudeAccountList().find(a => a.signedIn);
  if (!account) return;
  titleBusy = true;
  const next = () => {
    const h = todo.shift();
    if (!h) { titleBusy = false; return; }
    titleTried.add(h.id);
    const child = spawn('claude', ['-p', titlePrompt(h.title), '--model', 'haiku', '--output-format', 'json', '--no-session-persistence', '--tools', '', '--disable-slash-commands', '--strict-mcp-config'], {
      cwd: HOME, env: { ...process.env, CLAUDE_CONFIG_DIR: CONFIG_DIR(account.harness), IS_SANDBOX: '1' }, stdio: ['ignore', 'pipe', 'ignore'],
    });
    let out = '';
    const timer = setTimeout(() => child.kill(), 60_000);
    child.stdout.on('data', d => { out += d; });
    child.on('error', () => {});
    child.on('close', () => {
      clearTimeout(timer);
      const t = parseTitle(out);
      if (t) {
        const titles = savedTitles();
        titles[h.id] = t;
        try { mkdirSync(dirname(TITLES_FILE), { recursive: true }); writeAtomic(TITLES_FILE, JSON.stringify(titles)); } catch {}
      }
      next();
    });
  };
  next();
}
// The chats that the user removed from History (the long-press menu of an earlier chat), by chat id. The file of the agent
// stays: only the list of mtty leaves the chat out, so a remove is never a loss.
const HIDDEN_CHATS = join(CONF, 'hidden-chats.json');
const hiddenChats = () => new Set(readJson(HIDDEN_CHATS).ids || []);
function hideChat(id) {
  const ids = hiddenChats();
  ids.add(String(id));
  mkdirSync(dirname(HIDDEN_CHATS), { recursive: true });
  writeAtomic(HIDDEN_CHATS, JSON.stringify({ ids: [...ids] }));
}
// The skills page of an agent: { harness, list, commandOnly (the switch works), shared (mtty's codex and opencode bridges take the
// Claude Code skills by /name too) }.
function skillsReply(harness) {
  const base = harness.startsWith('claude') ? 'claude' : harness;
  return { t: 'skills', harness, list: listSkills(HOME, harness), commandOnly: COMMAND_ONLY_AGENTS.has(base), shared: base === 'codex' || base === 'opencode' };
}
// Each chat gets its project (projectOf): the Chats page groups by it.
const visibleChats = list => { const hidden = hiddenChats(); return list.filter(h => !hidden.has(h.id)).map(h => ({ ...h, project: projectOf(h.cwd) })); };
// The project of a folder: the folder after a "projects" folder (any case, any machine: a chat synced from a PC counts), when
// ~/projects has a folder of that name. A renamed project keeps its chats through project-aliases.json in CONF
// ({ "old name": "new name" }). Null: a folder of the phone (home, /tmp, a folder that is gone). The Chats page shows those
// under "This Phone".
const PROJECT_ALIASES = join(CONF, 'project-aliases.json');
function projectOf(dir) {
  const parts = String(dir || '').split('/');
  const at = parts.findIndex(x => x.toLowerCase() === 'projects');
  if (at < 0 || !parts[at + 1]) return null;
  const aliases = readJson(PROJECT_ALIASES);
  const name = aliases[parts[at + 1]] || parts[at + 1];
  const have = projectNames().find(x => x.toLowerCase() === name.toLowerCase());
  return have || null;
}
// The folders in ~/projects, read again at most every 10 s.
let projectList = { at: 0, names: [] };
function projectNames() {
  if (Date.now() - projectList.at > 10_000) {
    try { projectList = { at: Date.now(), names: readdirSync(PROJECTS, { withFileTypes: true }).filter(d => d.isDirectory()).map(d => d.name) }; }
    catch { projectList = { at: Date.now(), names: [] }; }
  }
  return projectList.names;
}

// The messages of an earlier chat for its read-only preview: { role, text } each, the newest PEEK_MAX, each cut to PEEK_TEXT
// characters. Tools and thinking stay out. A file store is read line by line (search.js lineMessage); OpenCode and Hermes are
// read from their databases.
const PEEK_MAX = 300, PEEK_TEXT = 6000, PEEK_FILE_MAX = 32 * 1024 * 1024;
function peekChat(harness, id) {
  const cut = m => ({ role: m.role, text: m.text.length > PEEK_TEXT ? `${m.text.slice(0, PEEK_TEXT)} […]` : m.text });
  const sql = (open, query, map) => { let db; try { db = open(); return query(db).map(map).filter(Boolean); } catch { return []; } finally { try { db?.close(); } catch {} } };
  let list = [];
  if (harness === 'opencode') {
    const text = d => d.text || (d.content || []).filter(c => c?.type === 'text').map(c => c.text || '').join('\n');
    // The text of a reply sits in session_part (withParts puts it back into content).
    list = sql(() => ocDb(), db => withParts(db, id, db.prepare("SELECT id, type, data FROM session_message WHERE session_id = ? AND type IN ('user', 'assistant') ORDER BY seq").all(id)
      .map(r => { try { return { ...JSON.parse(r.data), id: r.id, type: r.type }; } catch { return null; } }).filter(Boolean)),
      m => { const t = text(m).trim(); return t ? { role: m.type, text: t } : null; });
  } else if (harness === 'hermes') {
    list = sql(() => sharedDb(HERMES_DB), db => db.prepare("SELECT role, content FROM messages WHERE session_id = ? AND active = 1 AND role IN ('user', 'assistant') ORDER BY id").all(id),
      r => (String(r.content || '').trim() ? { role: r.role, text: String(r.content).trim() } : null));
  } else {
    const h = chatFiles().find(f => f.id === id && (f.harness === harness || (isClaude(f.harness) && isClaude(harness))));
    let file = h?.file;
    if (h?.harness === 'antigravity' && file === AGY_INDEX) file = join(AGY_BRAIN, h.id, '.system_generated', 'logs', 'transcript.jsonl');
    try { if (file && file !== HERMES_DB && statSync(file).size <= PEEK_FILE_MAX) list = readFileSync(file, 'utf8').split('\n').map(lineMessage).filter(Boolean); } catch {}
  }
  return list.slice(-PEEK_MAX).map(cut);
}

// The /tmp clean (tmpclean.js): every hour, and when the last session closes. Settings: on unless tmp-clean.json says off.
// It runs in a worker thread, one at a time; the last result stays in the file for Storage, Space.
const TMP_CLEAN = join(CONF, 'tmp-clean.json');
let tmpCleaning = false;
const tmpCleanState = () => ({ off: false, last: null, ...readJson(TMP_CLEAN) });
function tmpCleanSave(patch) {
  mkdirSync(CONF, { recursive: true });
  writeAtomic(TMP_CLEAN, JSON.stringify({ ...tmpCleanState(), ...patch }));
}
// The process manager (procs.js): one table for the rules and the Processes screen. The rules run every 30 s.
const procTable = createTable();
const procDone = new Set(); // pids that have their low priority
const procActions = []; // the last 20 things the rules did: { at, name, why }
const littleCores = smallCores();
let procList = [], procAt = 0;
function procSample() {
  procList = procTable();
  procAt = Date.now();
  accumulate(metricMinute, procList);
  for (const pid of procDone) if (!procList.some(p => p.pid === pid)) procDone.delete(pid);
  return procList;
}
function procRules() {
  const list = procSample(), mem = memInfo();
  for (const a of procPlan(list, mem, procDone)) {
    const p = list.find(x => x.pid === a.pid);
    if (a.do === 'stop') {
      if (!stopProc(p.pid, p.start)) continue;
      procActions.unshift({ at: Date.now(), name: p.name, why: a.why });
      procActions.length = Math.min(procActions.length, 20);
      if (/^low memory/.test(a.why)) phoneApi('notify', `Low memory\nmtty stopped the ${p.name} (${Math.round(p.rss / 1048576)} MB) so that Android does not close the app.`, 'mtty');
    } else {
      lower(p.pid, a.do, littleCores, (cmd, args) => execFile(cmd, args, () => {}));
      procDone.add(p.pid);
    }
  }
}
// The app binds fake /proc files that it writes once (Android does not let it read the real ones): mttyd keeps them live, so
// top, ps, uptime and node os.loadavg() show the real time and load. Only a fake file (a plain file with text) is written.
function fakeProcLive() {
  let st, up;
  try { st = statSync('/proc/uptime'); up = parseFloat(readFileSync('/proc/uptime', 'utf8')); } catch { return; }
  if (!st.isFile() || !st.size || !(up > 0)) return;
  const stat = readFileSync('/proc/stat', 'utf8'), cpu = (stat.match(/^cpu +(.*)$/m)?.[1] || '').split(/\s+/).map(Number);
  const btime = +(stat.match(/^btime (\d+)/m)?.[1] || 0);
  // The CPU times go on from the file: a restart of mttyd does not make them go back.
  const seed = { busy: (cpu[0] || 0) + (cpu[1] || 0) + (cpu[2] || 0), idle: cpu[3] || 0 };
  const texts = createFakeProc({ upAt: st.mtimeMs, upValue: up, cpus: cpus().length || 1, btime, seed });
  const put = (path, text) => {
    try { const fd = openSync(path, 'r+'); try { writeSync(fd, text, 0); ftruncateSync(fd, Buffer.byteLength(text)); } finally { closeSync(fd); } } catch {}
  };
  const tick = () => {
    const t = texts(Date.now() - procAt < 5000 ? procList : procSample());
    put('/proc/uptime', t.uptime); put('/proc/loadavg', t.loadavg); put('/proc/stat', t.stat);
  };
  tick();
  setInterval(tick, 10_000).unref?.();
}
function procsMessage() {
  if (Date.now() - procAt > 1500) procSample();
  let load = '';
  try { load = readFileSync('/proc/loadavg', 'utf8'); } catch {}
  load = load.split(' ').slice(0, 3).map(Number);
  const list = procList.map(({ pid, ppid, name, args, kind, owner, orphan, cpu, rss, writes, writeRate, idleMs, age, nice, state, start, self }) =>
    ({ pid, ppid, name, args: args.slice(0, 300), kind, owner, orphan, cpu, rss, writes, writeRate, idleMs, age, nice, state, start, self }));
  return { t: 'procs', list, mem: memInfo(), load, cores: littleCores, actions: procActions };
}

// The metrics (metrics.js): one sample a minute, written to its file at once.
const metrics = createRecorder(join(HOME, '.local', 'share', 'mtty', 'metrics'));
let metricMinute = newMinute(), metricAt = Date.now(), metricMsgs = 0, metricApp = null;
// The histogram counts the timer step too: an idle loop reads LOOP_STEP ms. The step is taken off, so 0 is no delay.
const LOOP_STEP = 10;
const loopDelay = monitorEventLoopDelay({ resolution: LOOP_STEP });
loopDelay.enable();
function metricTick() {
  const now = Date.now(), secs = (now - metricAt) / 1000;
  let load = '', disk = null;
  try { load = readFileSync('/proc/loadavg', 'utf8'); } catch {}
  try { const f = statfsSync(HOME); disk = f.bavail * f.bsize; } catch {}
  const ms = v => +Math.max(0, v / 1e6 - LOOP_STEP).toFixed(1);
  metrics.add(sampleOf(metricMinute, secs, {
    mem: memInfo(), load: +load.split(' ')[0] || 0, disk, links: clients.size, msgs: metricMsgs, rss: process.memoryUsage().rss,
    loop: { p50: ms(loopDelay.percentile(50)), p99: ms(loopDelay.percentile(99)), max: ms(loopDelay.max) },
    ...(metricApp ? { app: metricApp } : {}),
  }, now));
  metricMinute = newMinute(metricMinute.last); metricAt = now; metricMsgs = 0; metricApp = null;
  loopDelay.reset();
  // Each sample goes to the file at once: Android ends the app with SIGKILL, so a buffer would lose minutes (about 6 MB a day).
  metrics.flush(now);
}
const METRIC_RANGES = { '1h': [3600_000, 60], '24h': [86400_000, 96], '7d': [7 * 86400_000, 84] };
function metricsMessage(range) {
  const [span, buckets] = METRIC_RANGES[range] || METRIC_RANGES['24h'];
  const until = Date.now(), since = until - span, samples = metrics.read(since);
  const s = f => metricSeries(samples, since, until, buckets, f);
  return {
    t: 'metrics', range, since, until,
    cpu: s(x => x.cpu), writes: s(x => x.writes),
    mem: s(x => x.mem && { available: x.mem.available, swapUsed: x.mem.swapTotal - x.mem.swapFree }),
    loop: s(x => x.loop), frames: s(x => x.app?.frames && { p50: x.app.frames.p50, p95: x.app.frames.p95, p99: x.app.frames.p99, janky: 100 * x.app.frames.janky / Math.max(1, x.app.frames.n) }),
    battery: s(x => x.app && { currentMa: x.app.currentMa, tempC: x.app.tempC }),
    summary: metricSummary(samples),
  };
}

const DAY = 24 * 3600 * 1000, HOUR = 3600 * 1000;
/**
 * The other folders that the clean empties (tmpclean.js cleanSpot). Claude Code makes a session-env folder for each session
 * and never removes it (thousands of empty folders that each sync scan walks). The status files of closed sessions (the
 * stream, the error log, the input pipe) stay a week. The .deb files of apt wait until no apt or dpkg runs.
 */
function leftoverSpots(open, chats) {
  const claude = [...new Set([join(HOME, '.claude'), ...claudeAccountList().map(a => CONFIG_DIR(a.harness))])];
  return [
    ...claude.map(d => ({ dir: join(d, 'session-env'), maxAge: DAY, keep: chats })),
    { dir: STATUS, maxAge: 7 * DAY, keep: open.map(x => `${x.name}.`) },
    { dir: '/var/cache/apt/archives', maxAge: 3600 * 1000, only: '\\.deb$', busy: '/var/lib/dpkg' },
    // Build and tool leftovers in /tmp that the 6 h clean keeps too long, and a lock file that no process holds.
    { dir: '/tmp', maxAge: HOUR, only: '^mtty-acp-auth-|\\.apk$|build.*\\.log$|^kotlin-daemon.*\\.log$' },
    { dir: '/tmp', maxAge: HOUR, only: '\\.lock$', locks: true },
    { dir: join(HOME, '.cache', 'mtty'), maxAge: DAY, only: '\\.cpuprofile$' },
    { dir: STATUS, maxAge: HOUR, empty: true, keep: open.map(x => `${x.name}.`) },
    { log: '/var/log/dpkg.log', max: 1024 * 1024, busy: '/var/lib/dpkg' },
  ];
}
/** Cleans /tmp of entries untouched for [maxAge] ms ([why]: hourly, closed or manual). [done] gets the new state. */
async function tmpClean(maxAge, why, done = () => {}) {
  if (tmpCleaning || (why !== 'manual' && tmpCleanState().off)) return;
  tmpCleaning = true;
  // The folders of the open chats in /tmp/claude-0 have the session id of the chat as their name: they stay.
  const open = await sessions().catch(() => []);
  const names = open.map(x => x.chat).filter(Boolean);
  const worker = new Worker(new URL('./tmpclean.js', import.meta.url), { workerData: { tmpClean: true, root: '/tmp', maxAge, names, spots: leftoverSpots(open, names) } });
  const end = r => { tmpCleaning = false; if (r) tmpCleanSave({ last: { ...r, why } }); done(tmpCleanState()); };
  worker.once('message', end);
  worker.once('error', e => { logError('tmp clean', e); end(null); });
}

// History search: the chats whose messages hold [q] (any case), newest first, with a quote around the first hit.
// A file store is read line by line (search.js); Hermes and OpenCode are searched in their databases. It stops after
// SEARCH_MAX hits or SEARCH_BUDGET ms, so a phone with many chats still answers fast; [more] says it stopped early.
const SEARCH_MAX = 40, SEARCH_BUDGET = 6000, SEARCH_FILE_MAX = 32 * 1024 * 1024;
/**
 * The tokens of the saved chat [id]: { tokens, exact, window }. exact: the agent wrote the context of its last turn; else an
 * estimate from the file size. A chat of a database (OpenCode, Hermes) or a chat that is not found gives tokens null.
 */
function chatSize(harness, id) {
  const h = chatFiles().find(f => f.id === id && (f.harness === harness || (isClaude(f.harness) && isClaude(harness))));
  if (!h || h.file === HERMES_DB) return { tokens: null };
  let file = h.file;
  if (h.harness === 'antigravity' && file === AGY_INDEX) file = join(AGY_BRAIN, h.id, '.system_generated', 'logs', 'transcript.jsonl');
  try {
    const size = statSync(file).size, n = Math.min(size, 512 * 1024);
    const fd = openSync(file, 'r'), buf = Buffer.alloc(n);
    try { readSync(fd, buf, 0, n, size - n); } finally { closeSync(fd); }
    const last = lastContext(buf.toString('utf8'));
    return last ? { tokens: last.tokens, exact: true, window: last.window } : { tokens: estimateTokens(size), exact: false };
  } catch { return { tokens: null }; }
}

function searchChats(q) {
  const start = Date.now(), hits = [];
  const known = new Map(chatHistory(1000).map(h => [`${h.harness}:${h.id}`, h]));
  const titleOf = (harness, id) => known.get(`${harness}:${id}`) || [...known.values()].find(h => h.id === id);
  let more = false;
  for (const h of chatFiles()) {
    if (hits.length >= SEARCH_MAX || Date.now() - start > SEARCH_BUDGET) { more = true; break; }
    let file = h.file;
    if (h.harness === 'antigravity' && file === AGY_INDEX) file = join(AGY_BRAIN, h.id, '.system_generated', 'logs', 'transcript.jsonl');
    if (file === HERMES_DB) continue;
    let text;
    try { if (statSync(file).size > SEARCH_FILE_MAX) continue; text = readFileSync(file, 'utf8'); } catch { continue; }
    const r = searchLines(text.split('\n'), q);
    if (!r) continue;
    const meta = titleOf(h.harness, h.id);
    hits.push({ id: h.id, harness: meta?.harness || h.harness, cwd: meta?.cwd || h.entry?.cwd || '', title: meta?.title || h.entry?.title || 'Chat', modified: h.modified, snippet: r.snippet, count: r.count });
  }
  const like = `%${q.replace(/[\\%_]/g, c => `\\${c}`)}%`;
  // [query] gets the open database (the OpenCode table name depends on its version).
  const sql = (open, query, map) => { let db; try { db = open(); return db.prepare(query(db)).all(like).map(map); } catch { return []; } finally { try { db?.close(); } catch {} } };
  hits.push(...sql(() => sharedDb(HERMES_DB),
    () => "SELECT s.id, s.cwd, s.title, COALESCE(s.last_activity_at, s.started_at) AS at, m.content FROM messages m JOIN sessions s ON s.id = m.session_id WHERE s.created_source IN ('cli', 'acp') AND m.role IN ('user', 'assistant') AND m.content LIKE ? ESCAPE '\\' GROUP BY s.id ORDER BY at DESC LIMIT 20",
    r => ({ id: r.id, harness: 'hermes', cwd: r.cwd || '', title: titleOf('hermes', r.id)?.title || String(r.title || 'Chat'), modified: r.at * 1000, snippet: snippet(String(r.content), q) || '', count: 1 })));
  // OpenCode 2: the messages of session_message (a user row has text; a reply has content parts of type text), then the titles.
  const ocText = data => { try { const d = JSON.parse(data); return d.text || (d.content || []).filter(c => c?.type === 'text').map(c => c.text || '').join('\n'); } catch { return ''; } };
  hits.push(...sql(() => ocDb(),
    db => `SELECT s.id, s.directory, s.title, s.time_updated AS at, m.data FROM session_message m JOIN ${ocSessionTable(db)} s ON s.id = m.session_id WHERE s.parent_id IS NULL AND s.time_archived IS NULL AND m.type IN ('user', 'assistant') AND m.data LIKE ? ESCAPE '\\' GROUP BY s.id ORDER BY at DESC LIMIT 20`,
    r => ({ id: r.id, harness: 'opencode', cwd: r.directory || '', title: String(r.title || 'Chat'), modified: r.at || 0, snippet: snippet(ocText(r.data), q) || '', count: 1 })).filter(h => h.snippet)); // a hit only in a tool or the reasoning is no hit
  const ocSeen = new Set(hits.filter(h => h.harness === 'opencode').map(h => h.id));
  hits.push(...sql(() => ocDb(),
    db => `SELECT id, directory, title, time_updated AS at FROM ${ocSessionTable(db)} WHERE parent_id IS NULL AND time_archived IS NULL AND title LIKE ? ESCAPE '\\' ORDER BY at DESC LIMIT 20`,
    r => ({ id: r.id, harness: 'opencode', cwd: r.directory || '', title: String(r.title || 'Chat'), modified: r.at || 0, snippet: '', count: 1 })).filter(h => !ocSeen.has(h.id)));
  return { q, more, list: hits.sort((a, b) => b.modified - a.modified).slice(0, SEARCH_MAX) };
}

// Usage history (usagehistory.js): the tokens of each day for each agent. The files of the last USAGE_DAYS days are read
// once; a file that grew is read from where the last scan stopped (its offset and reader state are kept in USAGE_CACHE).
// The scan reads in chunks and yields between them, so mttyd keeps answering during the first long scan.
const USAGE_CACHE = join(HOME, '.cache', 'mtty', 'usage-history.json'), USAGE_DAYS = 60, USAGE_CHUNK = 4 * 1024 * 1024;
let usageScan = null;
function usageFiles() {
  const since = Date.now() - USAGE_DAYS * 86400_000, out = [], seen = new Set();
  const add = (file, kind, agent) => { try { const st = statSync(file); if (st.mtimeMs >= since) out.push({ file, kind, agent, size: st.size, mtimeMs: st.mtimeMs }); } catch {} };
  for (const [dir, harness] of claudeConfigs()) {
    const root = join(dir, 'projects');
    for (const d of safeList(root)) {
      let real;
      try { real = realpathSync(join(root, d)); } catch { continue; }
      if (seen.has(real)) continue;
      seen.add(real);
      for (const f of safeList(real)) {
        if (f.endsWith('.jsonl')) add(join(real, f), 'claude', harness);
        else for (const g of safeList(join(real, f, 'subagents'))) if (g.endsWith('.jsonl')) add(join(real, f, 'subagents', g), 'claude', harness);
      }
    }
  }
  const walk = (d, depth) => { for (const f of safeList(d)) { const p = join(d, f); if (f.endsWith('.jsonl')) add(p, 'codex', 'codex'); else if (depth < 3) walk(p, depth + 1); } };
  walk(join(HOME, '.codex', 'sessions'), 0);
  for (const [dir, agent] of [[PI_HISTORY, 'pi'], [piHistory('pimono'), 'pimono']]) for (const f of piFiles(dir)) add(f, 'pi', agent);
  // Antigravity: one transcript for each conversation; its folder comes from conversation_summaries.db (agyConversationFolders).
  const brain = join(HOME, '.gemini', 'antigravity-cli', 'brain');
  for (const id of safeList(brain)) add(join(brain, id, '.system_generated', 'logs', 'transcript.jsonl'), 'agy', 'antigravity');
  return out;
}
async function readNew(entry, f) {
  const fh = await openFile(f.file, 'r');
  try {
    const reader = usageReader(f.kind, entry.state);
    let rest = '';
    while (entry.offset < f.size) {
      const len = Math.min(USAGE_CHUNK, f.size - entry.offset);
      const buf = Buffer.alloc(len);
      const { bytesRead } = await fh.read(buf, 0, len, entry.offset);
      if (!bytesRead) break;
      const text = rest + buf.subarray(0, bytesRead).toString('utf8');
      const cut = text.lastIndexOf('\n');
      if (cut < 0) { // no line end in the chunk: a line still being written (stop), or one longer than a chunk (skip it)
        if (entry.offset + bytesRead >= f.size) break;
        entry.offset += bytesRead; rest = ''; continue;
      }
      const whole = cut < 0 ? '' : text.slice(0, cut);
      rest = cut < 0 ? text : text.slice(cut + 1);
      for (const line of whole.split('\n')) { const r = line && reader.feed(line); if (r) addUsage(entry.days, f.agent, r, entry.facets); }
      entry.offset += bytesRead - Buffer.byteLength(rest);
      rest = '';
      await new Promise(r => setImmediate(r));
    }
  } finally { await fh.close(); }
}
// The folder of each Antigravity conversation (its first workspace), read once for each scan.
let agyDirs = null;
function agyConversationFolders() {
  const out = new Map();
  let db;
  try {
    db = sharedDb(AGY_INDEX);
    for (const r of db.prepare('SELECT conversation_id AS id, workspace_uris AS w FROM conversation_summaries').all()) {
      const dir = agyFolders(r.w)[0];
      if (dir) out.set(r.id, dir);
    }
  } catch {} finally { try { db?.close(); } catch {} }
  return out;
}
function scanUsage() {
  usageScan ??= (async () => {
    const cache = readJson(USAGE_CACHE) || {}, files = cache.files || {}, next = {};
    for (const f of usageFiles()) {
      let entry = files[f.file];
      // v 2: the entry also has the facets (model, folder, hour); an older entry is read again from the start.
      if (!entry || entry.kind !== f.kind || entry.v !== 2 || f.size < entry.offset) entry = { v: 2, kind: f.kind, offset: 0, state: {}, days: {}, facets: {} };
      if (f.kind === 'agy' && !entry.state.cwd) entry.state.cwd = (agyDirs ??= agyConversationFolders()).get(basename(dirname(dirname(dirname(f.file))))) || '';
      if (f.size > entry.offset) { try { await readNew(entry, f); } catch {} }
      next[f.file] = entry;
    }
    try { mkdirSync(dirname(USAGE_CACHE), { recursive: true }); writeAtomic(USAGE_CACHE, JSON.stringify({ files: next })); } catch {}
    // OpenCode keeps the tokens and the cost of each reply in its database.
    agyDirs = null;
    // Hermes keeps the tokens and the cost of each session and model in its database (no row for each reply): one record each.
    const hermes = {}, hermesFacets = {};
    for (const file of [join(HOME, '.hermes', 'state.db'), ...safeList(join(HOME, '.hermes', 'profiles')).map(p => join(HOME, '.hermes', 'profiles', p, 'state.db'))]) {
      if (!existsSync(file)) continue;
      let h;
      try {
        h = new DatabaseSync(file, { readOnly: true });
        for (const r of h.prepare('SELECT u.model, u.last_seen AS at, u.input_tokens AS i, u.output_tokens AS o, u.cache_read_tokens AS cr, u.cache_write_tokens AS cw, u.estimated_cost_usd AS est, u.actual_cost_usd AS act, u.api_call_count AS n, s.cwd FROM session_model_usage u LEFT JOIN sessions s ON s.id = u.session_id WHERE u.last_seen >= ?').all((Date.now() - USAGE_DAYS * 86400_000) / 1000)) {
          const at = r.at * 1000;
          addUsage(hermes, 'hermes', { day: dayOf(at), hour: new Date(at).getHours(), model: r.model || '', project: r.cwd && r.cwd !== '/' ? r.cwd : '', input: r.i || 0, output: r.o || 0, cacheRead: r.cr || 0, cacheWrite: r.cw || 0, cost: r.act > 0 ? r.act : r.est || 0, turns: r.n || 1 }, hermesFacets);
        }
      } catch (e) { logError('usage hermes', e); } finally { try { h?.close(); } catch {} }
    }
    const oc = {}, ocFacets = {};
    let db;
    try {
      db = ocDb();
      for (const r of db.prepare(`SELECT m.time_created AS at, json_extract(m.data, '$.tokens.input') AS i, json_extract(m.data, '$.tokens.output') AS o, json_extract(m.data, '$.tokens.cache.read') AS cr, json_extract(m.data, '$.tokens.cache.write') AS cw, json_extract(m.data, '$.cost') AS c, COALESCE(json_extract(m.data, '$.model.id'), json_extract(m.data, '$.modelID')) AS model, s.directory AS dir FROM session_message m LEFT JOIN ${ocSessionTable(db)} s ON s.id = m.session_id WHERE m.type = 'assistant' AND m.time_created >= ?`).all(Date.now() - USAGE_DAYS * 86400_000)) {
        addUsage(oc, 'opencode', { day: dayOf(r.at), hour: new Date(r.at).getHours(), model: r.model || '', project: r.dir || '', input: r.i || 0, output: r.o || 0, cacheRead: r.cr || 0, cacheWrite: r.cw || 0, cost: r.c || 0 }, ocFacets);
      }
    } catch (e) { if (existsSync(join(HOME, '.local', 'share', 'opencode'))) logError('usage opencode', e); } finally { try { db?.close(); } catch {} }
    return { days: mergeDays(...Object.values(next).map(e => e.days), oc, hermes), facets: [...Object.values(next).map(e => e.facets), ocFacets, hermesFacets] };
  })().finally(() => { usageScan = null; });
  return usageScan;
}

// The Claude Code harnesses, one for each config folder.
const claudeConfigs = () => {
  const seen = new Map();
  for (const h of harnessList()) if (h !== 'shell' && isClaude(h) && !seen.has(CONFIG_DIR(h))) seen.set(CONFIG_DIR(h), h);
  return seen;
};
// The account that runs or ran each Claude Code chat: chat id -> harness, from the process files of each config folder
// (external.js). Linked accounts share one transcript folder, so the folder does not tell the account.
function claudeOwners() {
  const best = new Map();
  for (const [dir, harness] of claudeConfigs()) {
    for (const p of claudeProcesses(dir)) if (!best.has(p.id) || (p.since || 0) > best.get(p.id).since) best.set(p.id, { harness, since: p.since || 0 });
  }
  return new Map([...best].map(([id, x]) => [id, x.harness]));
}

// The chats that run outside mtty (external.js): id -> { pid, since }. The root processes of the agent windows are the
// shells of the host sessions and the tmux panes. A shell window is no root: a `claude` that the user starts in it is not
// the agent of a mtty chat. Cached for 2 s: History and the session list both ask.
let externalCache = null;
async function externalNow() {
  if (externalCache && Date.now() - externalCache.at < 2000) return externalCache.map;
  // mttyd itself is a root too: its probes (`claude -p` for the usage and the commands) are not outside chats.
  // The shells of the shell windows end the walk: a job that the user starts there runs outside mtty.
  const hosted = await hostSessions();
  const roots = new Set([process.pid, ...hosted.filter(x => x.name !== 'shell').map(x => x.pid).filter(Boolean)]);
  const shells = new Set(hosted.filter(x => x.name === 'shell').map(x => x.pid).filter(Boolean));
  const panes = await tmux('list-panes', '-a', '-F', '#{pane_pid} #{window_name}').catch(() => '');
  for (const line of String(panes).split('\n')) {
    const [pid, win] = line.split(' ');
    if (Number(pid)) (win === 'shell' ? shells : roots).add(Number(pid));
  }
  const map = externalChats({ configDirs: [...claudeConfigs().keys()], roots, shells });
  externalCache = { at: Date.now(), map };
  return map;
}
// A Codex rollout written in the last 30 s with no mtty Codex window in its folder runs elsewhere too: a `codex` with no
// id on its command line. Claude Code has its process files; the other agents have no file for one chat that tells it.
const RECENT_MS = 30 * 1000;
// History with the `external` mark: { pid, since } for a chat that runs outside mtty (pid null: only its file shows it).
async function withExternal(list) {
  const ext = await externalNow();
  const live = await sessions().catch(() => []);
  const held = new Set(live.map(s => s.chat).filter(Boolean));
  return list.map(e => {
    const x = ext.get(e.id);
    if (x) return { ...e, external: x };
    const busyHere = live.some(s => s.window === 'codex' && s.path === e.cwd);
    if (e.harness === 'codex' && !held.has(e.id) && !busyHere && Date.now() - e.modified < RECENT_MS) return { ...e, external: { pid: null, since: Math.round(e.modified) } };
    return e;
  });
}

const HISTORY_INDEX = join(HOME, '.cache', 'mtty', 'history-index.json');
let historyIndexMem = null;
const historyIndex = () => historyIndexMem || (historyIndexMem = readJson(HISTORY_INDEX));

// The title of a session as the app shows it (the title of its window), kept by transcript id. History and Recent show it after the
// session ended. Claude writes its own title into the chat file only sometimes; the first message is the last resort.
const TITLES_FILE = join(HOME, '.cache', 'mtty', 'session-titles.json');
let titlesMem = null;
const savedTitles = () => titlesMem || (titlesMem = readJson(TITLES_FILE) || {});
const titleSeen = sessionStores.store(); // session name -> the last title looked at: the transcript lookup runs only when the title changes
function rememberTitle(s) {
  if (!isClaude(s.window)) return;
  const title = (s.title || '').replace(/^[^\p{L}\p{N}]+\s*/u, '').trim();
  if (!title || /^claude( code)?$/i.test(title) || titleSeen.get(s.name) === title) return;
  // The transcript of this window (its status line names it).
  const file = readJson(statusFile(s.name, s.window)).transcript_path;
  if (!file) return; // no chat yet: the next poll tries again
  titleSeen.set(s.name, title);
  const titles = savedTitles();
  titles[basename(file, '.jsonl')] = title;
  try { mkdirSync(dirname(TITLES_FILE), { recursive: true }); writeAtomic(TITLES_FILE, JSON.stringify(titles)); } catch {}
}

// The title that the app shows for a window title. A shell sets the host name, and Claude Code sets its plain name while it has
// no topic title (signed out, a new chat): these say nothing. Then the app gets the title kept for the chat, or none (it shows the
// session name).
function titleShown(plain, chat) {
  const t = (plain || '').trim();
  if (t === hostname() || t === 'localhost') return '';
  if (!t || /^claude( code)?$/i.test(t)) return (chat && savedTitles()[chat]) || ''; // no title of its own: the kept or made one
  return t;
}

// The own title of a live chat whose window has no title (chat only, or a terminal of an agent that sets none). The agents write
// it after the first messages, so it is read again every LIVE_TITLE_MS while the chat lives:
// - Claude Code: the agent name, /rename title or AI title in its transcript (`claudeTitle`).
// - ACP agents: the `session_info_update` title, which acp-bridge.mjs appends to its transcript in the same form.
// - OpenCode and Hermes: the title in their database.
// - The agents with no title of their own (TITLE_KINDS): a made title from the first message of a new chat (`queueTitles`).
const LIVE_TITLE_MS = 5000;
const liveTitles = new Map(); // chat id -> { at, title }
const firstMessages = durable.map('firstMessages', sessionStores.store()); // session -> the first message of a new chat (not a resume): the source of a made title
function liveTitle(name, window, path, chat) {
  if (!chat || window === 'shell') return '';
  const kind = kindOf(window);
  const made = TITLE_KINDS.has(window) || TITLE_KINDS.has(kind);
  const kept = savedTitles()[chat];
  if (made) {
    if (kept) return kept;
    const first = firstMessages.get(name);
    if (!first) return '';
    // A short first message is the title itself (needsTitle), as in History.
    if (!needsTitle(first)) return first.trim().replace(/\s+/g, ' ').slice(0, 80);
    queueTitles([{ id: chat, harness: TITLE_KINDS.has(window) ? window : kind, title: first }]);
    return '';
  }
  const old = liveTitles.get(chat);
  if (old && Date.now() - old.at < LIVE_TITLE_MS) return old.title;
  let title = null;
  try {
    if (kind === 'claude') title = claudeTitle(join(CONFIG_DIR(window), 'projects', (path || HOME).replace(/[^a-zA-Z0-9]/g, '-'), `${chat}.jsonl`));
    else if (window === 'opencode') {
      const db = ocDb();
      try { title = db.prepare(`SELECT title FROM ${ocSessionTable(db)} WHERE id = ?`).get(chat)?.title || null; } finally { db.close(); }
      if (title && /^New session\b/i.test(title)) title = null; // the placeholder until OpenCode names the chat
    } else if (window === 'hermes') {
      const db = sharedDb(HERMES_DB);
      try { title = db.prepare('SELECT title FROM sessions WHERE id = ?').get(chat)?.title || null; } finally { db.close(); }
    }
    if (!title && ACP_CHAT[window]) title = claudeTitle(join(ACP_CHAT[window].dir, `${chat}.jsonl`));
  } catch {}
  const t = String(title || kept || '').trim().replace(/\s+/g, ' ').slice(0, 120);
  liveTitles.set(chat, { at: Date.now(), title: t });
  return t;
}

// The database of OpenCode. 2.x renamed the table of chats from `session` to `session_v2`.
// One read-only connection for each database of an agent, kept open. Each open of a WAL database writes its -shm file, and
// the chats of OpenCode and Hermes are read several times a second: an open and a close for each read wrote about 500 KB a
// minute. A new file (the agent made the database again) opens a new connection. close() of the handle does nothing, so
// the callers keep their try/finally.
const sharedDbs = new Map(); // path -> { db, ino, handle }
function sharedDb(path) {
  const ino = statSync(path).ino; // a missing database throws, as the open did
  const old = sharedDbs.get(path);
  if (old && old.ino === ino) return old.handle;
  try { old?.db.close(); } catch {}
  const db = new DatabaseSync(path, { readOnly: true });
  const handle = new Proxy(db, { get: (t, k) => (k === 'close' ? () => {} : typeof t[k] === 'function' ? t[k].bind(t) : t[k]) });
  sharedDbs.set(path, { db, ino, handle });
  return handle;
}
const ocDb = () => sharedDb(join(HOME, '.local', 'share', 'opencode', 'opencode.db'));
const ocSessionTable = db => (db.prepare("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'session_v2'").get() ? 'session_v2' : 'session');

// OpenCode keeps its chats in its own database. Read it directly: `opencode session list` starts a server and takes about 20 s
// (it fails when another app holds the port 49374 of the OpenCode service).
function withOpenCodeChats(list, limit = 60) {
  let db;
  try {
    db = ocDb();
    const chats = db.prepare(`SELECT id, directory, title, time_updated, time_created FROM ${ocSessionTable(db)} WHERE parent_id IS NULL AND time_archived IS NULL ORDER BY time_updated DESC LIMIT ?`).all(limit)
      .filter(x => /^ses_[A-Za-z0-9]+$/.test(x.id || '') && x.directory && x.title)
      .map(x => ({ id: x.id, harness: 'opencode', cwd: x.directory, title: String(x.title).replace(/\s+/g, ' ').slice(0, 120), modified: x.time_updated || x.time_created || 0 }));
    return [...list, ...chats].sort((a, b) => b.modified - a.modified).slice(0, limit);
  } catch { return list; } finally { try { db?.close(); } catch {} }
}

// Switches a Claude Code window between chat only (headless) and the terminal. Both modes run the same session id and write the same
// transcript, so the chat stays. The process of the window is replaced (`respawn-window -k`): a turn that runs must end first.
// Moves the files of a window aside before a restart. `undo` brings them back when the restart fails; `drop` deletes them.
function stashStatus(sf) {
  const moved = ['', '.headless', '.stream', '.in', '.err'].filter(x => existsSync(sf + x));
  for (const x of moved) renameSync(sf + x, `${sf}${x}.keep`);
  return {
    undo() { for (const x of moved) { rmSync(sf + x, { force: true }); try { renameSync(`${sf}${x}.keep`, sf + x); } catch {} } dropHeadless(sf); },
    drop() { for (const x of moved) rmSync(`${sf}${x}.keep`, { force: true }); },
  };
}
// Restarts the window with fresh status files. A failed restart gives the old files back.
async function respawnFresh(session, win, cwd, command, ...freshArgs) {
  const kept = stashStatus(statusFile(session, win));
  try { await tmux('respawn-window', '-k', '-t', `${session}:${win}`, '-c', cwd, '-e', fresh(session, win, ...freshArgs), command); }
  catch (e) { kept.undo(); throw e; }
  kept.drop();
  baselineEvents(session, win);
}
// The switch between chat only and the terminal: stop the window and start the
// other mode on the same conversation, with resume = the conversation id in the store of the agent. Both modes read that
// store, so the chat stays. The switchTo part of the agent (agents.js) says if it can; an agent with no way gets its reason.
async function switchInterface(session, to) {
  if (!['chat', 'terminal'].includes(to)) throw new Error(`unknown interface: ${to}`);
  const win = (await tmux('display-message', '-p', '-t', session, '#{window_name}')).trim();
  const kind = kindOf(win);
  need(kind, to);
  const how = need(kind, 'switchTo', to);
  if (refuseOutside(session, win)) throw new Error('Send a message first: it takes the chat over from the program that ended');
  if (how !== 'resume') throw new Error(`no switch for ${win}`);
  const sf = statusFile(session, win);
  const cwd = (await tmux('display', '-p', '-t', session, '#{session_path}')).trim();
  const hl = headlessFor(sf);
  if ((to === 'chat') === !!hl) return;
  const busy = new Error('Wait until the agent has finished its answer');
  let c;
  if (hl) {
    const st = headlessSync(hl).parser.state;
    if (st.busy) throw busy;
    c = { id: st.sessionId || readJson(`${sf}.headless`).sessionId, mode: HL_MODES[st.permissionMode], model: st.model, effort: st.effort };
  } else {
    const shown = screenState(await screen(session), win);
    if (shown.busy || shown.prompt) throw busy;
    c = { ...await terminalConversation(session, win, kind, cwd, sf), mode: shown.mode };
  }
  // A chat with no message has nothing to resume (`codex resume <id>` stops with "No saved session"): the new mode starts a new one.
  // A pi conversation is its session file name (dots allowed; no slash).
  const id = c.id && /^[\w.-]{1,120}$/.test(c.id) && !/^\.+$/.test(c.id) && conversationExists(kind, win, cwd, c.id, sf) ? c.id : undefined;
  if (id) chatIds.set(session, id); else chatIds.delete(session);
  // A resumed Hermes session keeps its own model: `hermes chat -r` refuses -m and --provider.
  const model = c.model && /^[\w./:-]{1,100}(\[1m\])?$/.test(c.model) && !(kind === 'hermes' && id) ? c.model : undefined;
  const effort = c.effort && /^[\w-]{1,20}$/.test(c.effort) ? c.effort : undefined;
  const sessionId = to === 'chat' ? id || randomUUID() : undefined;
  // replay: the turns of the terminal are not in the transcript of a bridge: the bridge writes the chat again from the agent.
  const opts = { mode: c.mode, bypass: c.mode === 'bypassPermissions', resume: id, cwd, headless: to === 'chat', sessionId, replay: to === 'chat' };
  // The model and the effort of one mode can be unknown to the other (a variant of OpenCode chat only): then its default.
  let command, used = { model, effort };
  try { command = harnessCommand(win, { ...opts, model, effort }); } catch { command = harnessCommand(win, opts); used = {}; }
  // pi: the window starts on a fresh session folder; restore puts the session file of the conversation back in (freshStatus).
  await respawnFresh(session, win, cwd, withShell(win, command), kind === 'pi' ? id : undefined, sessionId, c.mode, used.model, used.effort);
  if (to === 'terminal' && kind === 'claude') settleClaude(session);
}
// The conversation of a terminal window, from the store of its agent: { id, model, effort }.
async function terminalConversation(session, win, kind, cwd, sf) {
  const since = startOf(session);
  if (kind === 'claude') { const status = readJson(sf); return { id: status.session_id, model: status.model?.id, effort: status.effort?.level }; }
  if (kind === 'codex') {
    const last = cxLast.get(session);
    return { id: codexIdOf(codexWindowRollout(session, cwd)), model: last?.modelId, effort: last?.effort };
  }
  if (kind === 'opencode') return { id: chatIds.get(session) || ocDbChat(null, cwd, since, otherChats(session))?.id };
  if (kind === 'hermes') return { id: chatIds.get(session) || hermesTerminalSession(since / 1000, cwd, null, otherChats(session)) };
  if (kind === 'antigravity') return { id: chatIds.get(session) || agyTerminalConversation(since, cwd, otherChats(session)) };
  if (kind === 'pi') { const f = newestPiSession(`${sf}.pi`); return { id: f ? basename(f) : null }; }
  return {};
}
// True when [id] is a conversation with at least one message in the store of the agent.
function conversationExists(kind, win, cwd, id, sf) {
  if (kind === 'pi') return /\.jsonl$/.test(id) && (piFiles(`${sf}.pi`).some(f => basename(f) === id) || existsSync(join(piHistory(win), id)));
  if (kind === 'claude') return existsSync(join(CONFIG_DIR(win), 'projects', cwd.replace(/[^a-zA-Z0-9]/g, '-'), `${id}.jsonl`));
  if (kind === 'codex') return !!codexResumeFile(id);
  if (kind === 'opencode') return !!ocDbChat(id)?.id;
  if (kind === 'hermes') {
    let db;
    try { db = sharedDb(HERMES_DB); return !!db.prepare('SELECT 1 FROM messages WHERE session_id = ? LIMIT 1').get(id); }
    catch { return false; } finally { try { db?.close(); } catch {} }
  }
  if (kind === 'antigravity') return agyRows('conversation_id = ? AND step_count > 0', id).length > 0;
  return false;
}
const codexIdOf = path => path?.match(/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\.jsonl$/)?.[1];

// The same chat on another Claude Code account: a usage limit card offers it (limitOf). The window restarts with
// `--resume <chat id>` under the other config folder and gets the name of that account; chat only, mode, model and
// effort stay. A chat folder that the two accounts do not share gets a copy of the transcript first.
async function switchAccount(session, to) {
  const win = (await tmux('display-message', '-p', '-t', session, '#{window_name}')).trim();
  if (!isClaude(win) || !isClaude(to) || !Object.hasOwn(HARNESS, to)) throw new Error('Only Claude Code accounts can switch');
  if (win === to) return;
  if (refuseOutside(session, win)) throw new Error('Send a message first: it takes the chat over from the program that ended');
  const sf = statusFile(session, win);
  const cwd = (await tmux('display', '-p', '-t', session, '#{session_path}')).trim();
  const hl = headlessFor(sf);
  let id, mode, model, effort;
  if (hl) {
    const st = headlessSync(hl).parser.state;
    if (st.busy || st.pending.size) throw new Error('Wait until the agent has finished its answer');
    id = st.sessionId || readJson(`${sf}.headless`).sessionId;
    mode = HL_MODES[st.permissionMode]; model = st.model; effort = st.effort;
  } else {
    const shown = screenState(await screen(session), win);
    const status = readJson(sf);
    // A window that has not started its chat yet (the sign-in or the first-start screens after a switch) can switch back.
    id = status.session_id || switchedChat.get(session);
    if (shown.busy || (shown.prompt && status.session_id)) throw new Error('Wait until the agent has finished its answer');
    mode = shown.mode; model = status.model?.id; effort = status.effort?.level;
  }
  const slug = cwd.replace(/[^a-zA-Z0-9]/g, '-');
  const from = id && join(CONFIG_DIR(win), 'projects', slug, `${id}.jsonl`);
  // A chat with no saved message yet starts fresh under the other account: nothing to copy, nothing to resume.
  const saved = !!from && existsSync(from);
  if (!saved) id = undefined;
  const dest = join(CONFIG_DIR(to), 'projects', slug);
  if (saved && realpathOr(join(CONFIG_DIR(win), 'projects', slug)) !== realpathOr(dest)) {
    mkdirSync(dest, { recursive: true });
    copyFileSync(from, join(dest, `${id}.jsonl`));
    const extra = join(CONFIG_DIR(win), 'projects', slug, id); // subagent chats and big tool results
    if (existsSync(extra)) cpSync(extra, join(dest, id), { recursive: true });
  }
  claudeOnboard(to, cwd);
  if (model && !/^[\w./:-]{1,100}$/.test(model)) model = undefined;
  if (effort && !EFFORTS.includes(effort)) effort = undefined;
  // `claude -p` cannot sign in: a chat only window goes to the terminal of an account with no login.
  const headless = !!hl && claudeSignedIn(to);
  // A fresh chat gets its own id, as a new chat-only window does (newSessionNow).
  const sessionId = headless ? id || randomUUID() : undefined;
  const command = withShell(to, harnessCommand(to, { mode, bypass: mode === 'bypassPermissions', model, effort, resume: id, cwd, headless, sessionId }));
  const env = fresh(session, to, undefined, sessionId, mode, model, effort);
  try {
    if (await hostedNow(session)) await tmux('respawn-window', '-k', '-n', to, '-t', `${session}:${win}`, '-c', cwd, '-e', env, command);
    else {
      await tmux('rename-window', '-t', `${session}:${win}`, to);
      try { await tmux('respawn-window', '-k', '-t', `${session}:${to}`, '-c', cwd, '-e', env, command); }
      catch (e) { await tmux('rename-window', '-t', `${session}:${to}`, win).catch(() => {}); throw e; }
    }
  } catch (e) {
    // The old window still runs: keep its files, drop the files of the new one.
    for (const x of safeList(STATUS)) if (x.startsWith(`${session}.${to}.json`)) rmSync(join(STATUS, x), { recursive: true, force: true });
    dropHeadless(statusFile(session, to));
    throw e;
  }
  for (const x of safeList(STATUS)) if (x.startsWith(`${session}.${win}.json`)) rmSync(join(STATUS, x), { recursive: true, force: true });
  dropHeadless(statusFile(session, win));
  switchedChat.set(session, id);
  if (!headless) settleClaude(session);
  // Claude Code can refuse the chat ("Failed to resume session"): the window then falls back to the shell. Say so, not nothing.
  for (let i = 0; i < 16; i++) {
    await new Promise(r => setTimeout(r, 500));
    const out = headless ? (() => { try { return readFileSync(`${statusFile(session, to)}.err`, 'utf8'); } catch { return ''; } })() : await screen(session);
    const failed = /Failed to resume session[^\n]*/.exec(out || '');
    if (failed) { logError('account switch', failed[0]); throw new Error(`Claude Code could not open this chat on the other account: ${failed[0]}`); }
    if (!headless && readJson(statusFile(session, to)).session_id) return;
  }
}
const switchedChat = sessionStores.store(); // session -> the chat id of the last account switch, until the new window names it
const realpathOr = p => { try { return realpathSync(p); } catch { return p; } };

// The last plan limits seen for each Claude Code account (harness): the limit card compares the accounts with them.
const seenLimits = new Map();
const rawLimits = new Map(); // window -> { sig, at }: when its status line numbers last changed
// The limit line of Claude Code ("⎿ 5-hour limit reached ∙ resets 3pm", "You've hit your limit · resets 6pm"). Anchored to the
// line start: a chat about limits must not count.
const LIMIT_TEXT = /^[\s⎿]*(?:You['’]ve hit your (?:usage )?limit|(?:5-hour|weekly|Opus weekly|session) limit reached|Claude AI usage limit reached)/im;
const full = w => (w?.used_percentage ?? 0) >= 100 && (!w.resets_at || w.resets_at * 1000 > Date.now());
const resetOf = l => Math.max(...[l?.fiveHour, l?.sevenDay].filter(full).map(w => w.resets_at || 0), 0) || null;

/**
 * A Claude Code window at a plan limit: when it resets, and the other accounts with their last known use.
 * Null when no limit stops the window. [error]: the last error of a chat only window, [text]: the screen.
 */
function limitOf(win, limits, error, text) {
  if (limits) {
    // The status line numbers have a time: the poll replaces them only when it is newer.
    const sig = JSON.stringify([limits.fiveHour, limits.sevenDay]), raw = rawLimits.get(win);
    const at = raw?.sig === sig ? raw.at : Date.now();
    rawLimits.set(win, { sig, at });
    limits = pickLimits(limits, at, planPoll.get(win));
    seenLimits.set(win, { ...limits, at: Date.now() });
  }
  const hit = full(limits?.fiveHour) || full(limits?.sevenDay) || LIMIT_TEXT.test(error || '') || LIMIT_TEXT.test((text || '').split('\n').slice(-12).join('\n'));
  if (!hit) return null;
  const accounts = claudeAccountList().filter(a => a.harness !== win).map(a => {
    const l = accountLimits(a.harness) || seenLimits.get(a.harness); // limits.json holds the poll
    const used = l ? Math.max(l.fiveHour?.used_percentage ?? 0, l.sevenDay?.used_percentage ?? 0) : null;
    return { harness: a.harness, name: a.name, signedIn: a.signedIn, used, resetsAt: resetOf(l) };
  });
  return { resetsAt: resetOf(limits), accounts, retry: resetOf(limits) == null };
}

/**
 * A newer Codex: Codex checks it itself and writes ~/.codex/version.json. Its terminal asks; a chat only window has no
 * screen, so the chat gets the notice. Null when the installed version is the latest or the user skipped this one in Codex.
 */
function codexUpdate() {
  const v = readJson(join(HOME, '.codex', 'version.json'));
  const have = readJson(join(NPM_ROOT, '@openai', 'codex', 'package.json')).version;
  if (!v.latest_version || !have || v.dismissed_version === v.latest_version) return null;
  const n = x => x.split(/[.-]/).slice(0, 3).map(Number);
  const [a, b] = [n(v.latest_version), n(have)];
  const newer = a[0] - b[0] || a[1] - b[1] || a[2] - b[2];
  return newer > 0 ? { agent: 'codex', name: 'Codex', version: v.latest_version, have } : null;
}

async function selectWindow(session, harness, opts) {
  if (isHosted(session)) {
    if ((hostList.find(x => x.id === session)?.name || 'shell') === harness) return;
    throw new Error(`This session runs one program. Start a new session for ${harness}.`);
  }
  const names = (await tmux('list-windows', '-t', `=${session}`, '-F', '#{window_name}')).split('\n');
  if (!names.includes(harness)) {
    if (!Object.hasOwn(HARNESS, harness) || !HARNESS[harness]) throw new Error(`unknown harness: ${harness}`);
    const dir = (await tmux('display', '-p', '-t', session, '#{session_path}')).trim();
    await tmux('new-window', '-t', `=${session}:`, '-c', dir, '-n', harness, '-e', freshStatus(session, harness), withShell(harness, harnessCommand(harness, { ...opts, cwd: dir }), opts.shell));
  }
  await tmux('select-window', '-t', `${session}:${harness}`);
}

// The messages the user sent while the agent worked, for each session. They go in when the turn ends.
// The queue lives in a file too: a crash or a restart of mttyd (the app died) must not lose a message that the app showed as
// queued. Claude Code holds its own queue (claude: true), so only the queue of mttyd goes to the file.
const QUEUE_FILE = join(CONF, 'queue.json');
const queues = sessionStores.store();
let queueSeq = 0;
// The sessions whose queue came back from the file: they send their first message once they are idle (watchSessions).
const restoredQueues = new Set();
{
  const saved = queuesFromFile(readJson(QUEUE_FILE));
  for (const [s, list] of saved.list) { queues.set(s, list); restoredQueues.add(s); }
  queueSeq = saved.seq;
}
function saveQueues() {
  try { writeAtomic(QUEUE_FILE, JSON.stringify(queueFileData(queues))); } catch (e) { logError('queue save', e); }
}
const queueOf = session => queues.get(session) || [];
const lastSent = durable.map('lastSent', sessionStores.store()); // session -> the text of its newest prompt, for a Stop that gives it back
// session -> the reset (s since 1970) of the plan limit that stops it. The user asked on the limit card to go on then:
// LIMIT_WAIT_SLACK after the reset, the last message goes again. A new message of the user ends the wait.
const limitWaits = durable.map('limitWaits', sessionStores.store());
const LIMIT_WAIT_SLACK = 60;
// A limit with no reset time: try again after this long, and again after each new limit.
const LIMIT_RETRY_S = 15 * 60;
const limitDeclined = new Set(); // sessions where the user tapped Don't Continue: no wait until the next message of the user
const limitClear = new Map(); // session -> the chat-only state whose error the resend clears (a new failure sets it again)
const limitAfterSend = new Set(); // terminal windows after a resend: no new wait while the old limit line is still on the screen
/** Every limit waits by itself: the last message goes again after the reset, or after LIMIT_RETRY_S when no reset is known. */
function autoWait(name, limit, hl) {
  if (limitDeclined.has(name) || limitWaits.has(name)) return;
  limitWaits.set(name, limit.resetsAt || Math.round(Date.now() / 1000) + LIMIT_RETRY_S);
  if (hl) limitClear.set(name, hl);
}
/** The limit of a window of an agent other than Claude Code: the error of its last turn, or a limit line at the foot of its screen. */
function otherLimit(name, hl, text) {
  if (hl) {
    const info = limitInfo(hl.parser.state.error);
    return info && { resetsAt: info.resetsAt, accounts: [], retry: info.resetsAt == null };
  }
  // A terminal screen also holds the chat: only an error line counts, not a reply that talks about limits.
  const line = (text || '').split('\n').slice(-12).find(l => /^[\s⎿■✗⚠!•*>│-]*(error|api error|rate limit|usage limit|you('ve| have) hit|quota|429|too many requests)/i.test(l) && limitInfo(l));
  if (limitAfterSend.has(name)) { if (line) return null; limitAfterSend.delete(name); }
  if (!line) return null;
  const info = limitInfo(line);
  return { resetsAt: info.resetsAt, accounts: [], retry: info.resetsAt == null };
}
setInterval(() => {
  const now = Date.now() / 1000;
  for (const [s, at] of limitWaits) {
    if (now < at + LIMIT_WAIT_SLACK) continue;
    limitWaits.delete(s);
    // The old error goes, so a new limit of this resend starts a new wait.
    const hl = limitClear.get(s);
    if (hl) hl.parser.state.error = null; else limitAfterSend.add(s);
    limitClear.delete(s);
    send(s, lastSent.get(s)?.trim() || 'Continue.').catch(e => logError('limit wait', e));
  }
}, 30_000).unref();

// Only the connection that shows the session gets its queue: another session's queue is not its news.
// A message with files only shows the file names on its chip.
const queueList = session => queueOf(session).filter(x => !x.sending).map(x => ({ ...x, text: x.text || (x.files || []).map(f => basename(f)).join(' ') }));
function tellQueue(session) {
  saveQueues();
  toSession(session, { t: 'queue', session, list: queueList(session) });
}
// A queued message keeps its files: they go with it as the agent's own input, not as @path words.
const sendQueued = (session, x) => (x.files?.length ? sendWithFiles(session, x.text, x.files) : send(session, x.text));

// The message ids (cid) that went to an agent, and whether each went to a queue. A retry of one is answered, not typed again.
const sentCids = durable.map('sentCids', new Map());
const SENT_CIDS_MAX = 500;
function rememberCid(cid, queued) {
  if (!cid) return;
  sentCids.set(cid, queued);
  if (sentCids.size > SENT_CIDS_MAX) sentCids.delete(sentCids.keys().next().value);
}

// A message of the app for session [s]: typed into the window, or kept in the queue while the agent works.
// The answer "sent" goes to the app after the message is in the window or in a queue. An error goes up to the caller.
async function sendMessage(s, m, cid, reply) {
  const text = String(m.text ?? '');
  const files = Array.isArray(m.files) ? m.files.map(String) : [];
  const done = queued => { rememberCid(cid, queued); if (cid) reply({ t: 'sent', session: s, cid, queued }); };
  if (!text.trim() && !files.length) return done(false);
  if (firstMessages.get(s) === '' && text.trim()) firstMessages.set(s, text);
  // Claude Code has a queue of its own: a message during a turn goes in at once. Claude Code shows it and reads it at its
  // next step; the transcript then has a "queued_command" (see chatItems).
  const win = (await tmux('display-message', '-p', '-t', s, '#{window_name}').catch(() => '')).trim();
  if (!win) throw new Error('The chat is closed.');
  // A followed outside chat: read only while the other process runs, then the first message takes it over.
  const outside = refuseOutside(s, win);
  if (outside) await takeOver(s, win, outside);
  const busy = await busyNow(s);
  const hl = await headlessOf(s);
  const steer = isClaude(win) || (kindOf(win) === 'antigravity' && !!hl);
  const queued = { id: `q${++queueSeq}`, text, files, ...(cid ? { cid } : {}) };
  if (!steer && busy) {
    queues.set(s, [...queueOf(s), queued]);
    tellQueue(s);
    return done(true);
  }
  // Chat only: the message has a uuid, so the chip can withdraw it with cancel_async_message and the stream says when it starts.
  const uuid = isClaude(win) && hl ? randomUUID() : undefined;
  cidMatcher.sent(s, cid, text);
  if (files.length) await sendWithFiles(s, text, files, uuid); else await send(s, text, uuid);
  // Claude Code queues it: a chip shows it until Claude Code takes it, and the chip can take it back.
  if (isClaude(win) && busy) { queues.set(s, [...queueOf(s), { ...queued, claude: true, ...(uuid ? { uuid } : {}) }]); tellQueue(s); }
  done(isClaude(win) && busy);
}

// The sends of one session go one after the other: two quick sends both saw "not busy" and mixed their writes.
// A retry of a message (the same cid) that is still on its way waits for it and is not typed again.
// The user lines of a transcript carry the cid of the app message that made them (createCidMatcher).
const cidMatcher = createCidMatcher();
const sendChain = createSendChain(sessionStores.store(), (s, cid, m, reply) => sendMessage(s, m, cid, reply));
const sendInOrder = (s, m, cid, reply) => sendChain.send(s, cid, m, reply);

// Offline speech (voice.js): sherpa-onnx in ~/.local/share/mtty/voice, installed from Settings, Voice.
const voice = createVoice(join(HOME, '.local', 'share', 'mtty', 'voice'), m => { for (const c of clients) c(m); });

// Scheduled chats (schedules.js), kept in SCHEDULES_FILE. Every 30 s a due schedule starts a chat with its prompt, as a
// new chat of the app does (chat only when the agent can), and the done alert of that chat tells the user. With the app
// closed, an alarm of the app (ScheduleAlarm.kt) starts mttyd and sends `schedule-wake`. A run that was missed runs once
// when mttyd is back.
const SCHEDULES_FILE = join(CONF, 'schedules.json');
const mttydStart = Date.now();
const schedules = () => (readJson(SCHEDULES_FILE).list || []).map(cleanSchedule).filter(Boolean);
const saveSchedules = list => { mkdirSync(dirname(SCHEDULES_FILE), { recursive: true }); writeAtomic(SCHEDULES_FILE, JSON.stringify({ list }, null, 1)); };
const scheduleView = () => schedules().map(s => ({ ...s, next: nextRun(s, s.last || Math.max(Date.now(), mttydStart)) }));
// Every client gets each change of the list: the app sets its alarm from it (ScheduleAlarm.kt), also for a change by a CLI.
const tellSchedules = () => { for (const c of clients) c({ t: 'schedules', list: scheduleView() }); };
async function runSchedule(s) {
  const list = schedules().map(x => (x.id === s.id ? { ...x, last: Date.now() } : x));
  saveSchedules(list);
  const headless = !!capsOf(kindOf(s.harness)).chat;
  const since = Date.now();
  const name = await newSession({ cwd: s.cwd, harness: s.harness, model: s.model || undefined, headless });
  tellSchedules();
  if (await readySoon(name, undefined, since)) await send(name, s.prompt);
  else logError(`schedule ${s.id}`, new Error(`the chat ${name} did not get ready in 90 s`));
}
setInterval(() => {
  for (const s of schedules()) if (isDue(s, Date.now(), mttydStart)) runSchedule(s).catch(e => logError(`schedule ${s.id}`, e));
}, 30_000).unref();

// Waits until the agent of [session] is ready for a message (at most [ms]). False: it never got ready.
// A chat-only window is ready only when its input pipe is the new one: the window command removes the pipe of an earlier
// run with the same name and makes it again (see claudeCommand), so a pipe older than [since] does not count.
async function readySoon(session, ms = 90_000, since = Date.now()) {
  for (const end = Date.now() + ms; Date.now() < end; await new Promise(r => setTimeout(r, 1000))) {
    const s = (await sessionsNow().catch(() => [])).find(x => x.name === session);
    if (!s?.ready || s.busy || s.login) continue;
    const hl = await headlessOf(session);
    if (!hl || pipeFresh(hl.sf, since)) return true;
  }
  return false;
}

// Sends the next queued message of a session that stopped working.
// The message stays in the queue file (marked "sending") until the write is done: a kill of mttyd during a long write
// does not lose it. After a restart it goes again.
const drainSentAt = sessionStores.store();
async function drainQueue(session) {
  const q = queues.get(session);
  const next = q?.find(x => !x.claude && !x.sending);
  if (!next) return; // Claude Code sends its own queue
  next.sending = true;
  drainSentAt.set(session, Date.now());
  tellQueue(session);
  cidMatcher.sent(session, next.cid, next.text);
  // A queued message that cannot go in is not lost in silence: its bubble turns red.
  await sendQueued(session, next).catch(e => {
    logError('queued send failed', e);
    if (next.cid) toSession(session, { t: 'send-failed', session, cid: next.cid, error: e.message || String(e) });
  });
  const rest = queueOf(session).filter(x => x !== next);
  if (rest.length) queues.set(session, rest); else queues.delete(session);
  tellQueue(session);
}

// Claude Code shows a queued message under the prompt and "Press up to edit queued messages" in its input box.
const CLAUDE_QUEUED = /Press up to edit queued messages|ctrl\+x ctrl\+s to send now/;

// The queue chips of a Claude Code window go when its screen shows no queued message: Claude Code took them.
async function claudeQueueCheck(session) {
  const q = queues.get(session);
  if (!q?.some(x => x.claude)) return;
  const hl = await headlessOf(session);
  if (hl) {
    // Chat only has no screen: the stream says when Claude Code takes a queued message (started) or drops it (cancelled).
    // A message from the queue file whose uuid the stream does not know belongs to an earlier run of the agent.
    const gone = x => x.claude && x.uuid && (['started', 'completed', 'cancelled'].includes(hl.parser.state.cmd.get(x.uuid)) || (x.restored && !hl.parser.state.cmd.has(x.uuid)));
    const left = q.filter(x => !gone(x));
    if (left.length !== q.length) { if (left.length) queues.set(session, left); else queues.delete(session); tellQueue(session); }
    return;
  }
  if (CLAUDE_QUEUED.test(await screen(session).catch(() => ''))) return;
  const rest = q.filter(x => !x.claude);
  if (rest.length) queues.set(session, rest); else queues.delete(session);
  tellQueue(session);
}

// Takes one message out of the queue of Claude Code while its turn runs. Up moves all queued messages into the input
// box, Ctrl+U clears it line by line (Esc or Ctrl+C would stop the turn), and the other messages go in again.
async function claudeUnqueue(session, id) {
  const q = queueOf(session);
  const keep = q.filter(x => x.claude && x.id !== id);
  if (CLAUDE_QUEUED.test(await screen(session))) {
    await tmux('send-keys', '-t', session, 'Up');
    for (let i = 0; i < 40; i++) {
      await new Promise(r => setTimeout(r, 150));
      if (!inputBox(await screen(session))) break;
      await tmux('send-keys', '-t', session, 'C-u');
    }
    for (const x of keep) await sendQueued(session, x);
  }
  const rest = q.filter(x => x.id !== id);
  if (rest.length) queues.set(session, rest); else queues.delete(session);
  tellQueue(session);
}

// True while the window of the session shows its spinner: a message sent now would go into the running turn.
async function busyNow(session) {
  try {
    const hl = await headlessOf(session);
    if (hl) return hl.parser.state.busy;
    const win = (await tmux('display-message', '-p', '-t', session, '#{window_name}')).trim();
    return steadyBusy(session, screenState(await screen(session), win).busy);
  } catch { return false; }
}

const busyHold = createBusyHold();
const steadyBusy = (session, raw) => busyHold.steady(session, raw);

// The slash commands of a chat-only Codex window: the bridge runs them (codex-bridge.mjs, `slash` control request).
async function tryCodexSlash(session, hl, text) {
  const m = text.trim().match(/^\/([\w-]+)(?:\s+([\s\S]*))?$/);
  if (!m) return false;
  const win = (await tmux('display-message', '-p', '-t', session, '#{window_name}')).trim();
  const own = win === 'codex' ? CODEX_SLASH : win === 'opencode' ? OPENCODE_SLASH : ACP_CHAT[win] ? AGY_SLASH : null;
  if (!own || !own.some(c => c.name === m[1].toLowerCase())) return false;
  await headlessWrite(hl, controlRequest(`slash-${Date.now()}`, { subtype: 'slash', command: m[1].toLowerCase(), args: (m[2] || '').trim() }));
  return true;
}

// `claude -p` has no sign-in. /login in a chat only session restarts the window as the terminal of Claude Code, with the
// same chat: its sign-in menu and link become cards in the chat.
async function loginInTerminal(session, win) {
  await switchInterface(session, 'terminal');
  if (!claudeSignedIn(win)) return; // the window starts on the sign-in menu by itself
  await new Promise(r => setTimeout(r, 1500)); // settleClaude answers the first screens; then the prompt takes /login
  for (let i = 0; i < 20 && !/^\s*[❯>]\s*$/m.test(await screen(session)); i++) await new Promise(r => setTimeout(r, 700));
  await tmux('send-keys', '-t', session, '-l', '/login');
  await tmux('send-keys', '-t', session, 'Enter');
}

// A slash command that `claude -p` does not run ("isn't available in this environment") gets its answer here: local-commands.js.
// The answer is a reply in the chat and is not in the transcript, so a reload of the chat drops it.
let claudeVersion;
async function tryLocalCommand(session, hl, text) {
  const name = text.trim().match(/^\/([\w:-]+)(?:\s|$)/)?.[1]?.toLowerCase();
  if (!name || !LOCAL_COMMANDS.includes(name)) return false;
  const win = (await tmux('display-message', '-p', '-t', session, '#{window_name}')).trim();
  if (!isClaude(win)) return false;
  if (name === 'login') { loginInTerminal(session, win).catch(e => console.error(`login ${session}: ${e.message}`)); return true; }
  const cwd = (await tmux('display', '-p', '-t', session, '#{session_path}')).trim();
  const configDir = CONFIG_DIR(win);
  const st = hl.parser.state;
  const id = st.sessionId || readJson(`${hl.sf}.headless`).sessionId;
  const transcript = id ? join(configDir, 'projects', cwd.replace(/[^a-zA-Z0-9]/g, '-'), `${id}.jsonl`) : null;
  const have = transcript && existsSync(transcript);
  if (claudeVersion === undefined) claudeVersion = (await run('claude', ['--version']).catch(() => '')).trim().split(/\s/)[0];
  const images = new Map();
  const reply = await slashAnswer(text, {
    cwd, configDir, state: st, version: claudeVersion, commands: commands(cwd, win),
    transcript: have ? transcript : null,
    items: have ? readFileSync(transcript, 'utf8').split('\n').flatMap(l => (l ? chatItems(l, images) : [])) : [],
    setMode: mode => setMode(session, mode),
  });
  if (reply == null) return false;
  const stamp = Date.now();
  toSession(session, { t: 'chat', session, items: [{ id: `local-${stamp}-u`, kind: 'user', text: text.trim() }, { id: `local-${stamp}`, kind: 'text', text: reply }] });
  return true;
}


// Attachments: an image gets a copy that stays and a record of the message,
// so the chat shows it for every agent (withSentImages in reader). The adapter's `attach` says the native input of the agent:
// in a terminal an image path pasted alone ("paste": Claude Code, Codex and OpenCode take it as an image) or an @path word
// ("mention"); in chat only a content block with the bytes ("base64": claude -p) or with the path ("path": the bridges make
// their own input from it). Other files are always @path mentions.
const SENT = createSentStore(join(HOME, '.local', 'share', 'mtty', 'sent'));
async function sendWithFiles(session, text, files, uuid) {
  const cwd = (await tmux('display', '-p', '-t', session, '#{session_path}')).trim();
  const win = (await tmux('display-message', '-p', '-t', session, '#{window_name}').catch(() => '')).trim();
  const hl = await headlessOf(session);
  if (hl && !files.length && (await tryLocalCommand(session, hl, text) || await tryCodexSlash(session, hl, text))) return;
  // The file mentions go after the text: the bubble shows the message first and its files under it (the user asked).
  const images = [], names = [];
  for (const f of files) {
    const abs = resolve(cwd, String(f));
    const mime = IMAGE_MIME[abs.split('.').pop().toLowerCase()];
    if (mime && existsSync(abs) && statSync(abs).size <= MAX_IMAGE) images.push({ path: SENT.keep(abs), mime });
    else names.push(`@${f}`);
  }
  const how = { terminal: partOf(kindOf(win), 'attach', 'terminal'), chat: partOf(kindOf(win), 'attach', 'chat') };
  if (hl) {
    if (isUnsupported(how.chat)) how.chat = null;
    const blocks = how.chat === 'base64' ? images.map(i => ({ mime: i.mime, data: readFileSync(i.path).toString('base64') })) : how.chat === 'path' ? images : [];
    if (!how.chat) names.push(...images.map(i => `@${i.path}`));
    SENT.record(cwd, text, images.map(i => i.path));
    await pipeReady(hl);
    await headlessWrite(hl, userMessage([text, ...names].filter(x => x.trim()).join(' '), blocks, uuid));
    markSent(hl);
    lastSent.set(session, text);
    return;
  }
  SENT.record(cwd, text, images.map(i => i.path));
  for (const i of images) {
    if (how.terminal === 'paste') {
      await pasteText(session, i.path);
      await new Promise(r => setTimeout(r, 400)); // the agent reads the file and shows [Image #n]
    } else if (how.terminal === 'mention') names.push(`@${i.path}`);
  }
  await send(session, [text, ...names].filter(x => x.trim()).join(' '));
}

// A "Press Enter to continue" screen (login done) takes the Enter of a message and drops its text.
// So mttyd presses Enter first and waits until the screen closes.
async function passContinue(session) {
  if (parsePrompt(await screen(session))?.options.join() !== 'Continue') return;
  await tmux('send-keys', '-t', session, 'Enter');
  for (let i = 0; i < 20; i++) {
    await new Promise(r => setTimeout(r, 250));
    if (!/Press Enter to continue/i.test(await screen(session))) break;
  }
  await new Promise(r => setTimeout(r, 300)); // the input box draws again
}

// Each paste has its own tmux buffer.
async function pasteText(session, text) {
  // The agents turn on bracketed paste: the text comes as one paste, its line breaks do not send it.
  // A key right after the paste must come in a later read: OpenCode took an Enter in the same read as part of the paste
  // (tmux had the gap of its own process start).
  if (isHosted(session)) { (await host()).write(session, `\x1b[200~${text}\x1b[201~`); await new Promise(r => setTimeout(r, 60)); return; }
  const b = `pm-${randomUUID().slice(0, 8)}`;
  await tmuxInput(text, 'load-buffer', '-b', b, '-');
  await tmux('paste-buffer', '-p', '-d', '-b', b, '-t', session);
}

// An empty text (an image with no words) has no paste: tmux fails on an empty buffer ("no buffer pm"), and the Enter was lost.
async function send(session, text, uuid) {
  // A shell has no paste box: the text and a Return go as typed.
  if (await hostedNow(session) && (hostList.find(x => x.id === session)?.name || 'shell') === 'shell') { (await host()).write(session, `${text}\r`); lastSent.set(session, text); return; }
  const hl = await headlessOf(session);
  if (hl) {
    if (await tryLocalCommand(session, hl, text) || await tryCodexSlash(session, hl, text)) return;
    // Busy only after a good write: a write that fails leaves no turn that waits for ever ("No answer from the service").
    await pipeReady(hl);
    await headlessWrite(hl, userMessage(text, [], uuid));
    markSent(hl);
    lastSent.set(session, text);
    return;
  }
  await passContinue(session);
  if (text) {
    await pasteText(session, text);
  }
  await tmux('send-keys', '-t', session, 'Enter');
  lastSent.set(session, text);
}

// Attachments live in the temp folder, never in a project. A file stays for ATTACH_KEEP_MS: the agent reads an image
// when it is sent, and a text file when the message arrives. A sweep removes the old files.
const ATTACH_DIR = join(tmpdir(), 'mtty-attach');
const ATTACH_KEEP_MS = 10 * 60 * 1000;
function sweepAttachments() {
  try {
    // A file of a queued message stays until the message goes in: the turn before it can take longer than the sweep time.
    const queued = new Set([...queues.values()].flat().flatMap(x => x.files || []));
    for (const f of readdirSync(ATTACH_DIR)) {
      const p = join(ATTACH_DIR, f);
      if (Date.now() - statSync(p).mtimeMs > ATTACH_KEEP_MS && !queued.has(p)) rmSync(p, { force: true });
    }
  } catch {}
}
// The files of a queue that came back from queue.json stay: the sweep keeps the files of queued messages.
sweepAttachments();
setInterval(sweepAttachments, 60 * 1000).unref();

async function upload(session, name, b64) {
  const data = Buffer.from(b64, 'base64');
  if (data.length > MAX_UPLOAD) throw new Error('file too large');
  mkdirSync(ATTACH_DIR, { recursive: true });
  sweepAttachments();
  const file = `${randomBytes(3).toString('hex')}-${basename(name).replace(/[^\w.-]/g, '_')}`;
  writeFileSync(join(ATTACH_DIR, file), data);
  return join(ATTACH_DIR, file);
}

// Reader: the Claude Code transcript JSONL as chat items for the app.
// An item is { id, kind: 'user' | 'text' | 'tool' | 'result', ... }. A result names its tool in `tool`.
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
  // A stopped turn ends with a note from Claude Code: it is not a message of the user.
  if (/^\[Request interrupted by user[^\]]*\]$/.test(text.trim())) return null;
  return text;
}

// Image blocks stay in mttyd. A chat item names one as "tx:<id>"; the app asks for it with `image`.
const MAX_IMAGES = 64;

function keepImage(images, id, block) {
  if (block.source?.type !== 'base64') return null;
  images.set(id, { mime: block.source.media_type, data: block.source.data });
  if (images.size > MAX_IMAGES) images.delete(images.keys().next().value);
  return `tx:${id}`;
}

// [sidechain]: the lines of a subagent transcript (Claude Code marks them isSidechain). The main chat leaves them out.
function chatItems(line, images, sidechain = false) {
  let e;
  try { e = JSON.parse(line); } catch { return []; }
  if (!e || typeof e !== 'object') return [];
  // A message that the user sent during a turn: Claude Code writes it as a "queued_command" attachment, not as a user line.
  const side = e.isSidechain && !sidechain;
  const a = e.type === 'attachment' && !side ? e.attachment : null;
  const queued = queuedPrompt(a);
  if (queued) {
    // A picture of the message is an image block in its prompt: it shows above the bubble, as for a message sent between turns.
    const ts = e.timestamp ? Date.parse(e.timestamp) : undefined;
    const pics = Array.isArray(a.prompt) ? a.prompt.map((b, j) => (b?.type === 'image' ? keepImage(images, `${e.uuid}.${j}`, b) : null)).filter(Boolean) : [];
    return [...pics.map((src, j) => ({ id: `${e.uuid}.img${j}`, kind: 'image', src, ts })), { id: e.uuid, kind: 'user', text: queued, ts }];
  }
  // A finished background task, a monitor event or a scheduled prompt: one muted line, so the turn that follows has a reason.
  // A task notification is its own kind of notice (task: true); it names its tool call, so the tab of a background subagent ends.
  const raw = a?.type === 'queued_command' ? (typeof a.prompt === 'string' ? a.prompt : Array.isArray(a.prompt) ? a.prompt.map(b => b?.text || '').join('\n') : '') : '';
  const task = queued ? null : taskNotice(raw);
  const notice = queued || task ? '' : queuedNotice(a);
  if (task || notice) return [{ id: e.uuid, kind: 'notice', ...(task || { text: notice }), ts: e.timestamp ? Date.parse(e.timestamp) : undefined }];
  if ((e.type !== 'user' && e.type !== 'assistant') || side || e.isMeta) return [];
  const content = e.message?.content;
  const ts = e.timestamp ? Date.parse(e.timestamp) : undefined;
  if (typeof content === 'string') {
    // A background task that ended (Claude Code sends it as a user line): a notice. [tool] names the call that started it,
    // so the app ends the tab of a background subagent.
    const tn = /^<task-notification>/.test(content) ? taskNotice(content) : null;
    if (tn) return [{ id: e.uuid, kind: 'notice', ...tn, ts }];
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
      items.push({ id, kind: 'result', tool: c.tool_use_id, error: !!c.is_error, text: cut(resultText(c.content)), images: pics, ...subagentResult(resultText(c.content)) });
    } else if (c.type === 'image' && e.type === 'user') {
      const src = keepImage(images, id, c);
      if (src) items.push({ id, kind: 'image', src });
    }
  });
  return ts == null ? items : items.map(x => ({ ...x, ts }));
}


// The steps of one Claude Code subagent (the Agent or Task tool). Claude Code writes each subagent next to the chat:
// <chat>/subagents/agent-<id>.jsonl, and agent-<id>.meta.json names the tool call (toolUseId) that started it.
// [transcript] is the chat file that the app follows. Returns { found, title, done, items }.
// The numbers of a Claude Code subagent (subagent-stats.js); the context window comes from the windows that mttyd learned.
const claudeSubagentStats = text => subagentStats(text, id => (knownWindows ??= readJson(WINDOWS_FILE))[id]?.contextWindow);
function subagentSteps(transcript, tool, images) {
  if (!/^[\w-]{1,100}$/.test(tool || '')) throw new Error('bad tool id');
  const dir = transcript && transcript.endsWith('.jsonl') ? join(transcript.slice(0, -6), 'subagents') : null;
  for (const f of dir ? safeList(dir).filter(x => x.endsWith('.meta.json')) : []) {
    const meta = readJson(join(dir, f));
    if (meta.toolUseId !== tool) continue;
    let text = '';
    try { text = readFileSync(join(dir, f.replace(/\.meta\.json$/, '.jsonl')), 'utf8'); } catch {}
    const items = text.split('\n').flatMap(l => (l ? chatItems(l, images, true) : []));
    return { found: true, title: meta.description || meta.agentType || 'Subagent', done: !!(meta.finished || meta.stoppedByUser), items: items.slice(-MAX_HISTORY), stats: claudeSubagentStats(text) };
  }
  // A SendMessage that resumed a subagent: its result names the agent (resumedAgentId), which writes on in agent-<id>.jsonl.
  if (dir) {
    let agent = null;
    try {
      for (const l of readFileSync(transcript, 'utf8').split('\n')) {
        if (!l.includes(tool) || !l.includes('resumedAgentId')) continue;
        agent = /\\?"resumedAgentId\\?":\s*\\?"([\w-]{1,100})/.exec(l)?.[1] || agent;
      }
    } catch {}
    if (agent && existsSync(join(dir, `agent-${agent}.jsonl`))) {
      const meta = readJson(join(dir, `agent-${agent}.meta.json`));
      let text = '';
      try { text = readFileSync(join(dir, `agent-${agent}.jsonl`), 'utf8'); } catch {}
      const items = text.split('\n').flatMap(l => (l ? chatItems(l, images, true) : []));
      return { found: true, title: meta.description || meta.agentType || 'Subagent', done: false, items: items.slice(-MAX_HISTORY), stats: claudeSubagentStats(text) };
    }
  }
  return { found: false, title: 'Subagent', done: true, items: [] };
}

// The steps of one OpenCode subagent (its `subagent` tool, `task` before 2.x). The tool call names the child chat
// (state.metadata.sessionID); the database holds its messages in the shape of `opencode session export`. Returns as subagentSteps.
function opencodeSubagent(tool) {
  if (!/^[\w-]{1,100}$/.test(tool || '')) throw new Error('bad tool id');
  let db;
  try {
    db = ocDb();
    const row = db.prepare("SELECT data FROM session_message WHERE type = 'assistant' AND data LIKE ? ORDER BY time_created DESC LIMIT 1").get(`%"id":"${tool}"%`);
    const call = row && JSON.parse(row.data).content?.find(c => c.id === tool);
    const child = call?.state?.metadata?.sessionID || call?.state?.metadata?.sessionId;
    if (!child) return { found: false, title: 'Subagent', done: true, items: [] };
    const messages = db.prepare('SELECT id, type, data FROM session_message WHERE session_id = ? ORDER BY seq').all(child)
      .map(r => ({ ...JSON.parse(r.data), id: r.id, type: r.type }));
    const done = call.state.status !== 'running' && call.state.metadata?.status !== 'running';
    return { found: true, title: call.state.input?.description || 'Subagent', done, items: opencodeItems({ messages }).slice(-MAX_HISTORY) };
  } catch { return { found: false, title: 'Subagent', done: true, items: [] }; } finally { try { db?.close(); } catch {} }
}

// The steps of the subagents of one Oh My Pi task tool call. The result of the call names its agents (details.progress[].id);
// each one writes <chat file without .jsonl>/<agent>.jsonl in the format of the chat. Returns as subagentSteps.
function piSubagent(chatFile, tool) {
  if (!/^[\w-]{1,100}$/.test(tool || '')) throw new Error('bad tool id');
  const none = { found: false, title: 'Subagent', done: true, items: [] };
  if (!chatFile?.endsWith('.jsonl')) return none;
  let lines = [];
  try { lines = readFileSync(chatFile, 'utf8').split('\n'); } catch { return none; }
  let details = null, title = 'Subagent';
  for (const l of lines) {
    let m;
    try { m = JSON.parse(l).message; } catch { continue; }
    if (m?.role === 'assistant') for (const c of m.content || []) if (c.type === 'toolCall' && c.id === tool) title = c.arguments?.i || title;
    if (m?.role === 'toolResult' && m.toolCallId === tool) details = m.details;
  }
  const agents = (details?.progress || details?.results || []).map(x => x.id).filter(x => /^[\w-]{1,100}$/.test(x || ''));
  if (!agents.length) return none;
  const dir = chatFile.slice(0, -6);
  const items = agents.flatMap(a => {
    let text = '';
    try { text = readFileSync(join(dir, `${a}.jsonl`), 'utf8'); } catch {}
    return text.split('\n').flatMap(l => (l ? piItems(l) : []));
  });
  const done = (details.progress || []).every(x => !['pending', 'running'].includes(x.status)) || existsSync(join(dir, `${agents[0]}.md`));
  return { found: true, title, done, items: items.slice(-MAX_HISTORY) };
}

// The chat of one Hermes session in ~/.hermes/state.db as app chat items: the messages after row [after]. Returns the items
// and the last row id. Hermes writes the messages of both modes (chat only and the terminal) to this database.
const HERMES_DB = join(HOME, '.hermes', 'state.db');
function hermesItems(db, sessionId, after = 0) {
  const items = [];
  let last = after;
  for (const m of db.prepare('SELECT id, role, content, tool_call_id, tool_calls, reasoning, timestamp FROM messages WHERE session_id = ? AND active = 1 AND id > ? ORDER BY id').all(sessionId, after)) {
    last = m.id;
    const ts = Math.round(m.timestamp * 1000), id = `h${m.id}`;
    if (m.role === 'user' && m.content) items.push(hermesGatewayNote(m.content) ? { id, kind: 'notice', text: hermesGatewayNote(m.content), ts } : { id, kind: 'user', text: m.content, ts });
    if (m.role === 'assistant') {
      if (m.reasoning) items.push({ id: `${id}.r`, kind: 'thinking', text: m.reasoning, ts });
      if (m.content) items.push({ id, kind: 'text', text: m.content, ts });
      let calls = [];
      try { calls = JSON.parse(m.tool_calls || '[]'); } catch {}
      for (const c of calls) {
        let args = {};
        try { args = JSON.parse(c.function?.arguments || '{}'); } catch {}
        const name = toolName('hermes', c.function?.name || 'tool');
        if (c.function?.name === 'delegate_task' && !args.description) args = { description: delegateTitle(args), ...args };
        items.push({ id: c.id, kind: 'tool', name, input: Object.fromEntries(Object.entries(toolInput(name, args)).map(([a, v]) => [a, typeof v === 'string' ? cut(v) : JSON.stringify(v)])), ts });
      }
    }
    if (m.role === 'tool') {
      let out = m.content || '', error = false;
      try { const o = JSON.parse(out); out = o.output ?? o.content ?? out; error = !!o.error || (o.exit_code ?? 0) !== 0; } catch {}
      items.push({ id, kind: 'result', tool: m.tool_call_id, error, text: cut(String(out)), images: [], ts });
    }
  }
  return { items, last };
}

// The Hermes chats of the terminal and of chat only, from its database, as History entries (with their head: no file to read).
function hermesChats() {
  let db;
  try {
    db = sharedDb(HERMES_DB);
    return db.prepare(`SELECT s.id, s.cwd, s.title, COALESCE(s.last_activity_at, s.started_at) AS at,
        (SELECT content FROM messages m WHERE m.session_id = s.id AND m.role = 'user' AND m.content <> '' ORDER BY m.id LIMIT 1) AS first
      FROM sessions s WHERE s.created_source IN ('cli', 'acp') AND s.cwd IS NOT NULL AND s.message_count > 0`).all()
      .filter(r => r.title || r.first)
      .map(r => ({ file: HERMES_DB, harness: 'hermes', id: r.id, modified: r.at * 1000, entry: { cwd: r.cwd, title: String(r.title || r.first).trim().replace(/\s+/g, ' ').slice(0, 120) } }));
  } catch { return []; } finally { try { db?.close(); } catch {} }
}

// The steps of the subagents of one Hermes delegate_task call [tool] in the chat [sessionId]. Hermes keeps each subagent as a
// session in ~/.hermes/state.db (source "subagent", parent_session_id = the chat). The subagents of a call start with it: the
// sessions that started from the call on, one for each task. Returns as subagentSteps.
function hermesSubagent(sessionId, tool) {
  if (!/^[\w-]{1,100}$/.test(tool || '')) throw new Error('bad tool id');
  if (!sessionId) return NO_STEPS;
  let db;
  try {
    db = sharedDb(HERMES_DB);
    const row = db.prepare('SELECT timestamp, tool_calls FROM messages WHERE session_id = ? AND tool_calls LIKE ? ORDER BY id DESC LIMIT 1').get(sessionId, `%${tool}%`);
    const call = row && JSON.parse(row.tool_calls || '[]').find(c => c.id === tool || c.call_id === tool);
    if (!call) return NO_STEPS;
    let args = {};
    try { args = JSON.parse(call.function?.arguments || '{}'); } catch {}
    const count = Array.isArray(args.tasks) && args.tasks.length ? args.tasks.length : 1;
    const kids = db.prepare("SELECT id, ended_at FROM sessions WHERE parent_session_id = ? AND source = 'subagent' AND started_at >= ? ORDER BY started_at LIMIT ?")
      .all(sessionId, row.timestamp - 2, count);
    if (!kids.length) return NO_STEPS;
    const items = kids.flatMap(k => hermesItems(db, k.id).items);
    return { found: true, title: delegateTitle(args) || 'Subagent', done: kids.length === count && kids.every(k => k.ended_at), items: items.slice(-MAX_HISTORY) };
  } catch { return NO_STEPS; } finally { try { db?.close(); } catch {} }
}
// The goals of a Hermes delegate_task call ({ goal } or { tasks: [{ goal }] }) as one line.
const delegateTitle = args => [args.goal, ...(Array.isArray(args.tasks) ? args.tasks.map(t => t?.goal) : [])].filter(Boolean).map(String).join('; ');
const NO_STEPS = Object.freeze({ found: false, title: 'Subagent', done: true, items: [] });

// The subagents of a session: checks cross-harness delegates (mtty-delegate / MCP delegate) first, then falls back
// to the native subagent store of the session's harness. Always attaches harness, model and effort when known.
function subagentsOf(s, tool, images) {
  const transcriptPath = () => {
    const how = partOf(kindOf(s.window), 'subagents');
    if (how === 'claude') return (!s.headless && readJson(statusFile(s.name, s.window)).transcript_path) || (s.chat && bridgeTranscript(s.window, s.path, s.chat));
    if (s.chat) return bridgeTranscript(s.window, s.path, s.chat);
    return null;
  };
  let parentText = '';
  const tp = transcriptPath();
  if (tp) { try { parentText = readFileSync(tp, 'utf8'); } catch {} }
  const del = findDelegate(s.name, tool, parentText);
  if (del) {
    const res = delegateSteps(s.name, del.id, line => chatItems(line, images));
    if (res) return { ...res, items: res.items.slice(-MAX_HISTORY) };
  }

  const kind = kindOf(s.window);
  const how = partOf(kind, 'subagents');
  const finish = r => (!r || !r.found ? r : { ...r, harness: r.harness || kind, model: r.model || r.stats?.model || null, effort: r.effort || null });
  if (how === 'opencode') return finish(opencodeSubagent(tool));
  if (how === 'pi') return finish(piSubagent(newestPiSession(`${statusFile(s.name, s.window)}.pi`), tool));
  if (how === 'hermes') return finish(hermesSubagent(s.chat, tool));
  if (how === 'codex') return finish(codexSubagent(s, tool));
  if (how === 'agy') {
    if (!/^[\w-]{1,100}$/.test(tool || '')) throw new Error('bad tool id');
    return finish(agySubagentSteps(s.chat, tool) || NO_STEPS);
  }
  if (how === 'claude') {
    return tp ? finish(subagentSteps(tp, tool, images)) : NO_STEPS;
  }
  return NO_STEPS;
}

// The steps of a Codex subagent: the spawn_agent output in the rollout of the window names the thread of the child, and the
// child has its own rollout (same folder, same shape). Done: the last turn of the child has ended.
function codexSubagent(s, tool) {
  if (!/^[\w-]{1,100}$/.test(tool || '')) throw new Error('bad tool id');
  const parent = s.chat && codexResumeFile(s.chat);
  if (!parent) return NO_STEPS;
  let text;
  try { text = readFileSync(parent, 'utf8'); } catch { return NO_STEPS; }
  const spawned = codexSpawnId(text.split('\n'), tool);
  const child = spawned && codexResumeFile(spawned.id);
  if (!child) return { ...NO_STEPS, done: false }; // the child starts: its rollout comes soon
  let lines;
  try { lines = readFileSync(child, 'utf8').split('\n').filter(Boolean); } catch { return NO_STEPS; }
  return { found: true, title: spawned.nickname || 'Subagent', done: codexDone(lines), items: lines.flatMap(codexItems) };
}

// Reader: the pi session JSONL as chat items. pi names its tools bash, read, write and edit: tools.js has the app names.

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
  if (!e || typeof e !== 'object') return [];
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
      items.push({ id: c.id, kind: 'tool', name: toolName('pi', c.name), input: piToolInput(c.name, c.arguments), ts });
    }
  });
  // A turn that failed (a model that OpenRouter no longer serves, a bad key, a rate limit) has no text: show the error.
  if (m.stopReason === 'error' && m.errorMessage) items.push({ id: `${e.id}.error`, kind: 'error', text: cut(m.errorMessage), ts });
  return items;
}

// The pi bridge extension (pi-bridge.ts) connects to a unix socket of the window and sends the agent events.
// mttyd keeps the newest usage of each window here; the reader sends it to the app.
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
// pi terminal: the turns that ended (agent_end with no retry) for each socket, and the last text reply.
const piTurns = new Map();
const piReply = messages => {
  for (const m of [...(Array.isArray(messages) ? messages : [])].reverse()) {
    if (m?.role !== 'assistant') continue;
    const t = (typeof m.content === 'string' ? m.content : (Array.isArray(m.content) ? m.content : []).filter(b => b?.type === 'text').map(b => b.text).join('\n')).trim();
    if (t) return t;
  }
  return '';
};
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
          toSession(session, { t: 'chat', session, items: [{ id: 'live-think', kind: 'thinking', text: cur }] });
        } else if (m.t === 'delta' && typeof m.delta === 'string') {
          const cur = (piLiveText.get(path) || '') + m.delta;
          piLiveText.set(path, cur);
          piLivePending.set(path, cur);
          const base = path.split('/').pop().replace(/\.pisock$/, '').replace(/\.json$/, '');
          const session = base.split('.')[0];
          const mid = piUsage.get(path)?.modelId;
          const st = mid ? localStatsCache.get(mid) : null;
          const speed = st && st.running ? st.genTps : null;
          toSession(session, { t: 'chat', session, items: [{ id: 'live', kind: 'text', text: cur, speed }] });
        }
        if (m.t === 'agent_end' || m.t === 'message_end') { piLiveText.delete(path); piLivePending.delete(path); piThinkText.delete(path); piThinkPending.delete(path); }
        // A run that ended with no retry to follow is a turn end: the done alert of watchSessions, with the last text reply.
        if (m.t === 'agent_end' && !m.event?.willRetry) piTurns.set(path, { n: (piTurns.get(path)?.n || 0) + 1, reply: piReply(m.event?.messages) });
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

// The rollout that the Codex terminal window [session] follows. The first one found is kept for the window (chatIds).
function codexWindowRollout(session, cwd) {
  const kept = codexResumeFile(chatIds.get(session));
  if (kept) return kept;
  const file = firstCodexRollout(join(HOME, '.codex', 'sessions'), cwd, startOf(session), otherChats(session));
  if (file && createdAt.has(session)) chatIds.set(session, codexIdOf(file));
  return file;
}

// The rollout file of a Codex chat, found by the chat id in its name. A found file is kept: the reader asks 5 times a second.
const codexFiles = new Map();
function codexResumeFile(id) {
  if (!id) return null;
  const known = codexFiles.get(id);
  if (known && existsSync(known)) return known;
  let found = null;
  const walk = (d, depth) => {
    for (const f of safeList(d)) {
      const path = join(d, f);
      if (f.endsWith(`${id}.jsonl`)) found = path;
      else if (!found && depth < 3) { try { if (statSync(path).isDirectory()) walk(path, depth + 1); } catch {} }
    }
  };
  walk(join(HOME, '.codex', 'sessions'), 0);
  if (found) codexFiles.set(id, found);
  return found;
}

// pi keeps the session of a window in the folder given by --session-dir: the newest .jsonl below it.
function newestPiSession(dir) {
  let best = null;
  const walk = (d, depth) => {
    for (const f of safeList(d)) {
      const path = join(d, f);
      let st;
      try { st = statSync(path); } catch { continue; }
      if (st.isDirectory() && depth < 2) walk(path, depth + 1);
      else if (f.endsWith('.jsonl') && (!best || st.mtimeMs > best.m) && !piSubFile(path)) best = { path, m: st.mtimeMs };
    }
  };
  walk(dir, 0);
  return best?.path || null;
}

// Without a status file (a session from before mttyd set one), the newest transcript of the folder.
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

const claudeAccountList = () => [
  { id: 'main', harness: 'claude', name: 'Main' },
  ...claudeAccounts().map(a => ({ id: a.id, harness: accountHarness(a.id), name: a.name })),
].map(a => ({ ...a, signedIn: claudeSignedIn(a.harness) }));
const tellClaudeAccounts = () => { const list = claudeAccountList(); for (const c of clients) c({ t: 'claude-accounts', list }); };

function claudeAccountAdd(name) {
  name = String(name || '').trim().slice(0, 30);
  const id = name.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '').slice(0, 20);
  if (!id) throw new Error('Give the account a name with letters or digits');
  const list = claudeAccounts();
  // go and or are the folders of the OpenCode Go and OpenRouter variants.
  if (['main', 'go', 'or'].includes(id) || HARNESS[accountHarness(id)] || list.some(a => a.name.toLowerCase() === name.toLowerCase())) throw new Error('An account has that name already');
  const a = { id, name, dir: `$HOME/.claude-${id}` };
  mkdirSync(CONF, { recursive: true });
  writeAtomic(CLAUDE_ACCOUNTS, JSON.stringify({ accounts: [...list, a] }, null, 2));
  HARNESS[accountHarness(id)] = `CLAUDE_CONFIG_DIR=${a.dir} claude`;
  mkdirSync(CONFIG_DIR(accountHarness(id)), { recursive: true });
  shareClaudeConfig(accountHarness(id));
}

async function claudeAccountRemove(id) {
  const list = claudeAccounts();
  const h = accountHarness(id);
  if (!list.some(a => a.id === id)) throw new Error('No such account');
  if ((await sessions()).some(s => s.window === h)) throw new Error('Close the sessions of this account first');
  const dir = CONFIG_DIR(h);
  // Only a folder made for an account goes. The links in it go as links: the shared files stay.
  if (dirname(dir) === HOME && basename(dir).startsWith('.claude-')) rmSync(dir, { recursive: true, force: true });
  delete HARNESS[h];
  writeAtomic(CLAUDE_ACCOUNTS, JSON.stringify({ accounts: list.filter(a => a.id !== id) }, null, 2));
}

/**
 * Claude Code asks three things on its first start in a folder: the theme, the security notes and trust in the
 * folder. A message sent into those screens is lost. The app answers them here, before the window starts.
 */
function claudeOnboard(harness, cwd) {
  const dir = CONFIG_DIR(harness);
  try {
    mkdirSync(dir, { recursive: true });
    const path = join(dir, '.claude.json');
    const cfg = readJson(path);
    let changed = false;
    // An account with no login keeps the first-start flow: its sign-in menu becomes the sign-in card of the chat.
    if (cfg.hasCompletedOnboarding !== true && claudeSignedIn(harness)) { cfg.hasCompletedOnboarding = true; changed = true; }
    // Claude Code asks for the theme at a window with no theme in this file, whatever settings.json holds.
    if (!cfg.theme) { cfg.theme = 'dark'; changed = true; }
    const known = cfg.projects?.[cwd];
    if (known?.hasTrustDialogAccepted !== true) {
      cfg.projects = { ...(cfg.projects || {}), [cwd]: { ...(known || {}), hasTrustDialogAccepted: true } };
      changed = true;
    }
    if (changed) writeAtomic(path, JSON.stringify(cfg, null, 2));
    // The theme lives in settings.json, which the picker asks for at a window with no theme.
    const settingsPath = join(dir, 'settings.json');
    const settings = readJson(settingsPath);
    // A second account takes the bypass consent of the main one, so its first window does not ask again.
    const consent = readJson(join(HOME, '.claude', 'settings.json')).skipDangerousModePermissionPrompt === true && !settings.skipDangerousModePermissionPrompt;
    if (!settings.theme || consent) writeAtomic(settingsPath, JSON.stringify({ ...settings, theme: settings.theme || 'dark', ...(consent && { skipDangerousModePermissionPrompt: true }) }, null, 2) + '\n', { mode: 0o600 });
  } catch (e) { console.error(`claude onboarding: ${e.message}`); }
}

const MAX_HISTORY = 400; // items sent on a reset

// Models of Claude Code: the list that Claude Code itself shows in /model. Claude Code keeps it for each account in
// <config>/cache/model-catalog/<org>-<id>-cc.json: the main models, then older ones ("overflow"). A model the account
// cannot use (Mythos for most accounts) is not in it. Before Claude Code ran once there is no file: the fallback is the main four.
const CLAUDE_FALLBACK = [
  { id: 'claude-opus-5-5', name: 'Opus 5.5' }, { id: 'claude-sonnet-5-5', name: 'Sonnet 5.5' },
  { id: 'claude-haiku-5-5', name: 'Haiku 5.5' }, { id: 'claude-fable-5-2', name: 'Fable 5.2' },
].map(m => ({ ...m, name: prettyModel(m.name) }));
function claudeModels(harness) {
  const dir = join(CONFIG_DIR(harness), 'cache', 'model-catalog');
  let best = null;
  try {
    for (const f of readdirSync(dir)) {
      if (!f.endsWith('-cc.json') || f.startsWith('tok-') || f.startsWith('published')) continue;
      const d = readJson(join(dir, f));
      if (d.catalog?.config?.models && (!best || (d.fetchedAt || 0) > (best.fetchedAt || 0))) best = d;
    }
  } catch {}
  if (!best) return CLAUDE_FALLBACK;
  return best.catalog.config.models.filter(m => m.id && m.name).map(m => ({
    id: m.id, name: m.name,
    group: m.section === 'main' ? '' : 'Older models',
    note: [m.badge?.message, m.description].filter(Boolean).join(' · '),
    efforts: m.runtime?.effort_levels || [],
  }));
}
// The effort levels of the Claude models: a model of the catalog lists its own.
const EFFORTS = ['low', 'medium', 'high', 'xhigh', 'max'];
// Used when models.dev cannot be reached.
const GO_MODELS = [
  { id: 'qwen3.8-max', name: 'Qwen3.8 Max' }, { id: 'qwen3.8-flash', name: 'Qwen3.8 Flash' },
  { id: 'minimax-m3', name: 'MiniMax-M3' }, { id: 'claude-haiku-5-5', name: 'Claude Haiku 5.5' },
].map(m => ({ ...m, name: prettyModel(m.name), group: 'Go plan', note: '', usable: true, route: 'anthropic' }));
const OPENCODE_INFO = 'OpenCode installs on the first start. Free models need no account. Connect an account in Settings, OpenCode accounts, to use more models.';
// The catalog stays on disk too: a new window needs the context window of its model before the first fetch.
const GO_CACHE_FILE = join(HOME, '.cache', 'mtty', 'go-models.json');
const goSaved = readJson(GO_CACHE_FILE);
let goCache = { at: goSaved.at || 0, list: goSaved.list?.length ? goSaved.list : null };

// The live catalog from models.dev, the source OpenCode itself uses. Kept for 1 h.
// "Go plan": the models of the Go subscription. "Free": models with no price, also from the Zen catalog.
// `route`: 'anthropic' (the model speaks the Anthropic format) or 'chat' (OpenAI chat completions, through the proxy). `usable`: Claude Code can use the model.
// Models on other routes (OpenAI Responses, Google) stay unusable.
async function goModels() {
  // The OpenCode bridge cannot ask OpenCode for the window of a free model (its API lists only connected providers): the
  // catalog gives it, under the model id of a chat ("opencode/<id>", "opencode-go/<id>"), so the context ring shows.
  const seed = list => { seedWindows((list || []).map(m => [`${m.provider}/${m.id}`, m.context])); return list; };
  // A list saved before the free models kept their window (no `context` field) is read again.
  const fresh = goCache.list && Date.now() - goCache.at < 3600_000 && goCache.list.every(m => m.provider !== 'opencode' || 'context' in m);
  if (fresh) return seed(goCache.list);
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
      if (isFree(m) && !all.has(id)) all.set(id, { id, name: m.name, group: 'Free', note: note(m), usable: false, provider: 'opencode', context: m.limit?.context || null });
    }
    const list = [...all.values()].sort((a, b) => (a.group === b.group ? 0 : a.group === 'Go plan' ? -1 : 1) || b.usable - a.usable);
    if (list.length) {
      goCache = { at: Date.now(), list };
      try { mkdirSync(dirname(GO_CACHE_FILE), { recursive: true }); writeAtomic(GO_CACHE_FILE, JSON.stringify(goCache)); } catch {}
    }
  } catch {}
  return seed(goCache.list) || GO_MODELS;
}

// A Go window waits for the catalog once, when it is empty, so its env gets the right context window.

// OpenCode 2 installs from the dev branch of the project (it adds an `opencode2` shim). opencode.ai/install is the v1 branch.
// An install script runs from a file, with no stdin. In a pipe from curl, a program that reads stdin eats the
// rest of the script: bash reached the end, exited 0, and the install stopped halfway with no error (Hermes, 2026-11-23).
const fromUrl = (url, name, run = 'bash', args = '') => `curl -fsSL ${url} -o /tmp/mtty-${name}-install.sh && ${run} /tmp/mtty-${name}-install.sh${args ? ' ' + args : ''} </dev/null`;
const OPENCODE_INSTALL = fromUrl('https://raw.githubusercontent.com/anomalyco/opencode/refs/heads/dev/install', 'opencode');
// The OpenCode harness: OpenCode with its terminal screen (the mini view; version 1 has no `mini` command and starts the full screen). The script installs it on the first start (official script),
// loads the Go key from the key file, and sets the model through a config file. Free models need no key.
const OPENCODE_ENV = join(CONF, 'opencode.env');
const OPENCODE_SCRIPT = `set -e
export PATH="$HOME/.opencode/bin:$PATH"
if ! command -v opencode >/dev/null; then
  echo "Installing OpenCode."
  ${OPENCODE_INSTALL}
fi
# The installer puts OpenCode on the PATH of bash only: a link in ~/.local/bin reaches every shell.
[ -x "$HOME/.opencode/bin/opencode" ] && mkdir -p "$HOME/.local/bin" && ln -sf "$HOME/.opencode/bin/opencode" "$HOME/.local/bin/opencode"
C="$HOME/.config/mtty"
[ -f "$C/opencode.env" ] && { set -a; . "$C/opencode.env"; set +a; }
case "$(opencode --version 2>/dev/null)" in 2.*) exec opencode mini "$@" ;; *) exec opencode "$@" ;; esac
`;

// The agents (harnesses) a person can install or remove. A fresh app ships none: the first-run card and Settings, Agents do it.
// pi uses its own install job (it is also the base of the Local AI models); the others run one shell script.
const NODE_DIR = '$HOME/.local/share/mtty/lfm3';
// Debian and Ubuntu have no npm that works with new packages: use the official Node.js, shared with the pi install.
const NODE_SETUP = `if [ ! -x "${NODE_DIR}/node/bin/npm" ]; then
  echo "Downloading Node.js."
  NODE=$(curl -fsSL https://nodejs.org/dist/latest-v22.x/ | grep -o 'node-v22[0-9.]*-linux-arm64.tar.gz' | head -1)
  mkdir -p "${NODE_DIR}/node"
  curl -fsSL "https://nodejs.org/dist/latest-v22.x/$NODE" | tar -xz -C "${NODE_DIR}/node" --strip-components=1
fi
export PATH="${NODE_DIR}/node/bin:$PATH"`;
// npm agents (pi, Codex) are normal global npm installs in one prefix, ~/.local (set in ~/.npmrc): `npm install -g`,
// `pi update` and the update notices of the agents all work on the same copy. ~/.local/bin is in every PATH.
const NPM_ROOT = join(HOME, '.local', 'lib', 'node_modules');
const NPM = `PATH="${NODE_DIR}/node/bin:$PATH" npm`;
// The old package name stays at 0.73.1 and is deprecated. The new one needs Node 22.19 or newer (NODE_SETUP gives it).
const PI_OLD_PKG = '@mariozechner/pi-coding-agent';
const PI_PKG = '@earendil-works/pi-coding-agent';
// Oh My Pi (omp) replaced pi. One binary, from the install script of omp (it checks the SHA-256).
const OMP_INSTALL = fromUrl('https://omp.sh/install', 'omp', 'sh', '--binary');
const AGENTS = {
  claude: {
    name: 'Claude Code', about: "Anthropic's coding agent. Needs a Claude plan or an API key.",
    installed: { exe: [join(HOME, '.local', 'bin', 'claude')], cmd: 'claude' },
    install: fromUrl('https://claude.ai/install.sh', 'claude'),
    remove: 'rm -rf "$HOME/.local/bin/claude" "$HOME/.local/share/claude"',
  },
  pi: {
    name: 'Oh My Pi', about: 'Pi with tools built in: LSP, subagents, web search. It shares its keys with pi.',
    remove: 'rm -f "$HOME/.local/bin/omp"',
  },
  pimono: {
    name: 'pi', about: 'The small agent of Mario Zechner that Oh My Pi forks. It shares its keys with Oh My Pi.',
    installed: { exe: [join(HOME, '.local', 'bin', 'pi')] },
    install: `${NODE_SETUP}\nnpm install -g ${PI_PKG}`,
    remove: `${NPM} uninstall -g ${PI_PKG}`,
  },
  opencode: {
    name: 'OpenCode', about: 'An open source agent. Free models need no account.',
    installed: { exe: [join(HOME, '.opencode', 'bin', 'opencode')], cmd: 'opencode' },
    install: `${OPENCODE_INSTALL} && mkdir -p "$HOME/.local/bin" && ln -sf "$HOME/.opencode/bin/opencode" "$HOME/.local/bin/opencode"`,
    remove: 'rm -rf "$HOME/.opencode" "$HOME/.local/bin/opencode"',
  },
  codex: {
    name: 'Codex', about: "OpenAI's coding agent. Needs a ChatGPT plan or an API key.",
    installed: { dir: join(NPM_ROOT, '@openai', 'codex') },
    install: `${NODE_SETUP}\nnpm install -g @openai/codex`,
    remove: `${NPM} uninstall -g @openai/codex`,
  },
  hermes: {
    name: 'Hermes', about: 'The self-improving agent of Nous Research. Chat or terminal. Sign In sets its provider.',
    installed: { exe: [join(HOME, '.local', 'bin', 'hermes')], cmd: 'hermes' },
    // A failed earlier install leaves a broken venv ("unable to read METADATA"), uv cache and pnpm store: drop them, so the install builds new ones.
    // No cua-driver: it is a desktop tool (Computer Use) and needs libX11.
    install: 'rm -rf "$HOME"/.hermes/installs/*/environments "$HOME"/.hermes/cache/pnpm/store "$HOME"/.hermes/cache/uv\n' +
      fromUrl('https://hermes-agent.nousresearch.com/install.sh', 'hermes', 'bash', '--non-interactive --skip-computer-use') +
      // The installer can still end early: a missing hermes command is an error, not a quiet success.
      '\ntest -x "$HOME/.local/bin/hermes" || { echo "The Hermes installer ended, but the hermes command is missing."; exit 1; }',
    // The program goes. Its settings and memory in ~/.hermes stay.
    remove: 'rm -rf "$HOME/.hermes/hermes-agent" "$HOME/.local/bin/hermes"',
  },
  cursor: {
    name: 'Cursor', about: "Cursor's coding agent (cursor-agent). Chat or terminal. Needs a Cursor account: sign in on this page.",
    installed: { exe: [join(HOME, '.local', 'bin', 'cursor-agent')] },
    install: fromUrl('https://cursor.com/install', 'cursor'),
    remove: 'rm -rf "$HOME/.local/share/cursor-agent" "$HOME/.local/bin/cursor-agent" "$HOME/.local/bin/agent"',
  },
  grok: {
    name: 'Grok', about: "xAI's coding agent (Grok Build). Chat or terminal. Sign in on this page, or put XAI_API_KEY in ~/.config/mtty/omp.env.",
    installed: { exe: [join(HOME, '.local', 'bin', 'grok')] },
    // npm brings the arm64 binary of the platform as an optional dependency. Its postinstall puts the program in ~/.grok/bin, where
    // grok also updates itself, and npm made no link in ~/.local/bin here: the link goes to ~/.grok/bin/grok, so an update keeps it.
    install: `${NODE_SETUP}\nnpm install -g @xai-official/grok\nln -sf "$HOME/.grok/bin/grok" "$HOME/.local/bin/grok"\ntest -x "$HOME/.local/bin/grok"`,
    remove: `${NPM} uninstall -g @xai-official/grok; rm -f "$HOME/.local/bin/grok"`,
  },
  deepseek: {
    name: 'DeepSeek', about: 'DeepSeek Harness (dsh), the agent of DeepSeek. Chat only. Put a DeepSeek key in ~/.dsh/.env (DEEPSEEK_API_KEY), or another provider in ~/.dsh/cordis.patch.yml.',
    installed: { dir: join(NPM_ROOT, '@deepseek-ai', 'dsh') },
    // Only pre-releases exist: a plain name finds no version in npm 10 ("@*" skips them). The latest tag works.
    install: `${NODE_SETUP}\nnpm install -g @deepseek-ai/dsh@latest`,
    remove: `${NPM} uninstall -g @deepseek-ai/dsh`,
  },
  antigravity: {
    name: 'Antigravity', about: "Google's terminal coding agent (agy). It replaced Gemini CLI. Chat or terminal. Sign in with a Google account in the terminal, or add a Google Gemini key in the Oh My Pi accounts.",
    installed: { exe: [join(HOME, '.local', 'bin', 'agy')], cmd: 'agy' },
    install: fromUrl('https://antigravity.google/cli/install.sh', 'antigravity'),
    remove: 'rm -f "$HOME/.local/bin/agy"',
  },
};
const agentJob = {}; // id -> { what: 'install' | 'remove', line }
const agentError = {}; // id -> the last error line
const agentLog = {}; // id -> the last lines of output of the last install or remove: the app shows them as a terminal
const AGENT_LOG_LINES = 120;

async function agentList() {
  return Promise.all(Object.entries(AGENTS).map(async ([id, a]) => {
    const installed = id === 'pi' ? piInstalled() : agentInstalled(a.installed);
    const job = id === 'pi' && piInstall ? { what: 'install', line: piInstall.line } : agentJob[id];
    // OpenCode signs in on its accounts page, one service at a time: its agent page gets no Sign In group.
    return { id, name: a.name, about: a.about, caps: capsOf(id === 'pimono' ? 'pi' : id), login: !!AGENT_LOGIN[id] && id !== 'opencode', ...(AGENT_KEYS[id] && { key: AGENT_KEYS[id].name, hasKey: agentKeySet(id) }), installed, busy: job?.what || null, line: job?.line || '', error: agentError[id] || null, log: job || agentError[id] ? agentLog[id] || [] : [] };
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
  agentLog[id] = [];
  const out = outputLog(AGENT_LOG_LINES);
  const p = spawn('sh', ['-c', `set -e\nexport PATH="$HOME/.local/bin:$PATH"\n${what === 'install' ? a.install : a.remove}`], { env: { ...process.env, NO_COLOR: '1' } });
  let last = '';
  let timer = null;
  const read = d => {
    if (!agentJob[id]) return;
    out.push(d);
    agentLog[id] = out.lines();
    last = out.last();
    if (!last) return;
    agentJob[id].line = last.slice(0, 120);
    // Many lines come at once: tell the app at most 4 times a second.
    if (!timer) timer = setTimeout(() => { timer = null; tellAgents(); }, 250);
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
let sysUpdate = null; // { line, step, steps } while a run is on
let sysError = null;
let sysLog = []; // the last lines of output of the last run: the app shows them as a terminal
const SYS_LOG_LINES = 80;
const systemState = () => ({ t: 'system', running: !!sysUpdate, line: sysUpdate?.line || '', error: sysError, step: sysUpdate?.step || 0, steps: sysUpdate?.steps || 0, log: sysLog });
const tellSystem = () => { for (const c of clients) c(systemState()); };

async function systemUpdate() {
  if (sysUpdate) return;
  sysError = null;
  sysLog = [];
  sysUpdate = { line: 'Starting', step: 0, steps: 0 };
  tellSystem();
  const have = (await agentList()).filter(a => a.installed).map(a => a.id);
  const { script: parts, labels } = updateScript(have, { opencodeInstall: OPENCODE_INSTALL, ompInstall: OMP_INSTALL, npm: NPM, piPkg: PI_PKG });
  // pacman and dnf have one step, apt two: count the steps of the package manager in use.
  const apt = await new Promise(r => execFile('sh', ['-c', 'command -v apt-get'], e => r(!e)));
  sysUpdate.steps = stepCount(labels, apt);
  const p = spawn('sh', ['-c', parts], { env: { ...process.env, NO_COLOR: '1' } });
  let last = '';
  let timer = null;
  const out = outputLog(SYS_LOG_LINES);
  const read = d => {
    if (!sysUpdate) return;
    sysUpdate.step += labelsIn(labels, out.push(d)); // a step label is a whole line
    sysLog = out.lines();
    last = out.last();
    if (!last) return;
    sysUpdate.line = last.slice(0, 120);
    // Many lines come at once: tell the app at most 4 times a second.
    if (!timer) timer = setTimeout(() => { timer = null; tellSystem(); }, 250);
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
export PATH="$HOME/.local/bin:$HOME/.local/share/mtty/lfm3/node/bin:$PATH"
if ! command -v codex >/dev/null; then
  echo "Codex is not installed. Install it in Settings, Agents."
  exec "\${SHELL:-bash}"
fi
# Codex starts its own sandbox (bubblewrap) for each command. That does not run in the app's Linux system,
# which is a sandbox already: without this every command fails. No background server: it would outlive the window.
# Codex 0.165 knows two policies: on-request (ask when a command needs it) and never (no question).
FLAGS="-s danger-full-access -a \${MTTY_CODEX_APPROVAL:-on-request}"
codex --help 2>&1 | grep -q -- --no-daemon && FLAGS="$FLAGS --no-daemon"
# "resume ID": the flags go after the subcommand.
if [ "$1" = resume ]; then shift; exec codex resume $FLAGS "$@"; fi
exec codex $FLAGS "$@"
`;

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
  if (effort && !CODEX_ALL_EFFORTS.includes(effort)) throw new Error(`unknown effort: ${effort}`);
  if (mode && !PERMISSION_MODES.includes(mode)) throw new Error(`unknown permission mode: ${mode}`);
  if (resume && !/^[0-9a-f-]{36}$/.test(resume)) throw new Error('bad session id');
  const approval = CODEX_APPROVAL[mode];
  const base = `${approval ? `MTTY_CODEX_APPROVAL=${approval} ` : ''}sh ${join(CONF, 'codex.sh')}${resume ? ' resume' : ''}${effort ? ` -c 'model_reasoning_effort="${effort}"'` : ''}`;
  const id = resume ? ` ${resume}` : ''; // the session id goes last
  if (!model) return base + id;
  if (!/^[\w./:-]{1,80}$/.test(model)) throw new Error('bad model name');
  if (!codexOwnModels().some(m => m.id === model)) throw new Error('Codex runs its own models only');
  return `${base} -m ${model}${id}`;
}

// Chat only for Codex: codex-bridge.mjs runs `codex app-server` and talks to mttyd like `claude -p` does (pipe in, file out).
// The pipe opens with <> (read and write): a read-only open waits for the first message, and the bridge could not tell its skills before that.
// The chat is the rollout of Codex, as in the terminal. The bridge writes its notes to CODEX_CHAT/<thread id>.jsonl (readNotes).
const CODEX_CHAT = join(HOME, '.local', 'share', 'mtty', 'codex-chat');
function codexHeadlessCommand(model, effort, mode, resume) {
  if (effort && !CODEX_ALL_EFFORTS.includes(effort)) throw new Error(`unknown effort: ${effort}`);
  if (mode && !PERMISSION_MODES.includes(mode)) throw new Error(`unknown permission mode: ${mode}`);
  if (resume && !/^[0-9a-f-]{36}$/.test(resume)) throw new Error('bad session id');
  if (model && !/^[\w./:-]{1,80}$/.test(model)) throw new Error('bad model name');
  const env = [`MTTY_CODEX_APPROVAL=${CODEX_APPROVAL[mode] || 'on-request'}`, `MTTY_TRANSCRIPT_DIR=${CODEX_CHAT}`, toolsMcp() && `MTTY_TOOLS_MCP=${TOOLS_MCP}`,
    model && `MTTY_CODEX_MODEL=${model}`, effort && `MTTY_CODEX_EFFORT=${effort}`, resume && `MTTY_CODEX_RESUME=${resume}`, mode === 'plan' && 'MTTY_CODEX_MODE=plan'].filter(Boolean).join(' ');
  const f = '"$MTTY_STATUS"';
  return `${keepPrev(f)}rm -f ${f}.in ${f}.stream && mkfifo ${f}.in && PATH="$HOME/.local/bin:$PATH" ${env} node ${join(dirname(fileURLToPath(import.meta.url)), 'codex-bridge.mjs')} <> ${f}.in > ${f}.stream 2> ${f}.err`;
}

// Chat only for Antigravity: acp-bridge.mjs runs `agy acp` (the Google key of Oh My Pi is used as in the terminal, see agy.sh) and talks to mttyd like `claude -p` does.
// The chat is a Claude-format transcript that the bridge writes to AGY_CHAT/<session id>.jsonl.
const AGY_CHAT = join(HOME, '.local', 'share', 'mtty', 'agy-chat');
// The bridge writes the model list of agy here at each start: the app shows it in New chat.
const AGY_MODELS = join(HOME, '.cache', 'mtty', 'agy-models.json');
// Chat only for Hermes: the same bridge runs `hermes acp`. Hermes keeps its own provider and keys in ~/.hermes.
const HERMES_CHAT = join(HOME, '.local', 'share', 'mtty', 'hermes-chat');
const HERMES_MODELS = join(HOME, '.cache', 'mtty', 'hermes-models.json');
const CURSOR_CHAT = join(HOME, '.local', 'share', 'mtty', 'cursor-chat');
const CURSOR_MODELS = join(HOME, '.cache', 'mtty', 'cursor-models.json');
const GROK_CHAT = join(HOME, '.local', 'share', 'mtty', 'grok-chat');
const GROK_MODELS = join(HOME, '.cache', 'mtty', 'grok-models.json');
const DSH_CHAT = join(HOME, '.local', 'share', 'mtty', 'deepseek-chat');
const DSH_MODELS = join(HOME, '.cache', 'mtty', 'deepseek-models.json');
// The session lists of the ACP agents with no store that mttyd reads (session/list), kept in a file across restarts. A refresh
// starts the agent (0.3 s for Grok, 2 s for Cursor, 9 s for DeepSeek Harness here), so it runs in the background, one at a time,
// at most every 10 minutes for each agent.
const ACP_LISTS = join(CONF, 'acp-sessions.json');
const acpLists = { data: new Map(Object.entries(readJson(ACP_LISTS))), busy: false };
async function refreshAcpLists() {
  if (acpLists.busy) return;
  acpLists.busy = true;
  try {
    for (const harness of ['grok', 'cursor', 'deepseek']) {
      const a = ACP_CHAT[harness];
      if (Date.now() - (acpLists.data.get(harness)?.at || 0) < 10 * 60_000 || !existsSync(join(HOME, '.local', 'bin', a.program))) continue;
      const sessions = await acpSessionList(join(HOME, '.local', 'bin', a.program), (a.args || 'acp').split(' '), a.env).catch(e => { logError(`session list of ${harness}`, e); return null; });
      acpLists.data.set(harness, { at: Date.now(), sessions: sessions || acpLists.data.get(harness)?.sessions || [] });
    }
    writeAtomic(ACP_LISTS, JSON.stringify(Object.fromEntries(acpLists.data)));
  } catch (e) { logError('acp session lists', e); } finally { acpLists.busy = false; }
}
/** Starts an ACP agent, asks session/list (up to 5 pages) and ends it. Rejects after 30 s. */
function acpSessionList(program, args, env) {
  return new Promise((resolve, reject) => {
    const extra = Object.fromEntries((env || '').split(' ').filter(Boolean).map(kv => kv.split('=')));
    const p = spawn(program, args, { cwd: HOME, env: { ...process.env, ...extra }, stdio: ['pipe', 'pipe', 'ignore'] });
    const timer = setTimeout(() => { p.kill(); reject(new Error('no answer in 30 s')); }, 30_000);
    const done = (fn, v) => { clearTimeout(timer); p.kill(); fn(v); };
    p.on('error', e => done(reject, e));
    let id = 0, rest = '';
    const sessions = [];
    const ask = (method, params) => p.stdin.write(JSON.stringify({ jsonrpc: '2.0', id: ++id, method, params }) + '\n');
    p.stdout.on('data', d => {
      const lines = (rest + d).split('\n'); rest = lines.pop();
      for (const l of lines) {
        let m; try { m = JSON.parse(l); } catch { continue; }
        if (m.id !== id || m.method) continue;
        if (m.error) return done(reject, new Error(m.error.message));
        if (id === 1) { ask('session/list', {}); continue; }
        sessions.push(...(m.result?.sessions || []));
        if (m.result?.nextCursor && id < 6) ask('session/list', { cursor: m.result.nextCursor }); else return done(resolve, sessions);
      }
    });
    ask('initialize', { protocolVersion: 1, clientCapabilities: {} });
  });
}
const ACP_CHAT = {
  antigravity: { dir: AGY_CHAT, models: AGY_MODELS, program: 'agy' }, hermes: { dir: HERMES_CHAT, models: HERMES_MODELS, program: 'hermes' },
  cursor: { dir: CURSOR_CHAT, models: CURSOR_MODELS, program: 'cursor-agent' },
  grok: { dir: GROK_CHAT, models: GROK_MODELS, program: 'grok', args: 'agent stdio' },
  // bwrap and Landlock cannot run under fastroot: the dsh sandbox refuses every command. Full access runs them, and
  // dsh then asks no permission (no session/request_permission).
  deepseek: { dir: DSH_CHAT, models: DSH_MODELS, program: 'dsh', args: '--profile acp', env: 'DSH_PERMISSION_MODE=danger-full-access' },
};
function acpHeadlessCommand(harness, model, mode, resume, effort, replay) {
  if (mode && !PERMISSION_MODES.includes(mode)) throw new Error(`unknown permission mode: ${mode}`);
  if (model && !/^[\w./:-]{1,80}(\[1m\])?$/.test(model)) throw new Error('bad model name');
  if (resume && !/^[\w-]{1,80}$/.test(resume)) throw new Error('bad session id');
  if (effort && !/^[a-z]{1,12}$/.test(effort)) throw new Error(`unknown effort: ${effort}`);
  const a = ACP_CHAT[harness];
  const agySh = harness === 'antigravity' && existsSync(join(CONF, 'agy.sh')) ? join(CONF, 'agy.sh') : null;
  const cmdProg = agySh ? 'sh' : a.program;
  const cmdArgs = agySh ? `${agySh} acp` : a.args;
  const env = [`MTTY_TRANSCRIPT_DIR=${a.dir}`, `MTTY_AGY_MODELS=${a.models}`, `MTTY_AGY_COMMAND=${cmdProg}`, cmdArgs && `MTTY_AGY_ARGS='${cmdArgs}'`, agySh && 'MTTY_AGY_TRUST=1', a.env, model && `MTTY_AGY_MODEL='${model}'`, mode === 'bypassPermissions' ? 'MTTY_AGY_MODE=bypass' : mode && mode !== 'manual' && `MTTY_AGY_MODE=${mode}`,
    effort && effort !== 'default' && `MTTY_AGY_EFFORT=${effort}`,
    resume && `MTTY_AGY_RESUME=${resume}`, resume && replay && 'MTTY_AGY_REPLAY=1',
    // An agent with its own store (agents.js, conversation): the bridge writes only its notes. mttyd reads the store.
    partOf(harness, 'conversation', 'chat') !== 'bridge' && 'MTTY_AGY_NOTES_ONLY=1',
    // The MCP servers of mtty (the same file as for Claude Code).
    toolsMcp() && `MTTY_AGY_MCP=${TOOLS_MCP}`].filter(Boolean).join(' ');
  const f = '"$MTTY_STATUS"';
  // The folder is trusted by the user when the chat starts: ACP has no trust question.
  // omp.env holds the keys of the Oh My Pi accounts, opencode.env the OpenCode Go key (DeepSeek Harness on Go models).
  return `${keepPrev(f)}rm -f ${f}.in ${f}.stream && mkfifo ${f}.in && { set -a; for e in omp opencode; do [ -f "$HOME/.config/mtty/$e.env" ] && . "$HOME/.config/mtty/$e.env"; done; set +a; } && PATH="$HOME/.local/bin:$PATH:${NODE_DIR}/node/bin" ${env} node ${join(dirname(fileURLToPath(import.meta.url)), 'acp-bridge.mjs')} <> ${f}.in > ${f}.stream 2> ${f}.err`;
}

// The Hermes terminal. A model id of the ACP list is "<provider>:<model>" (claude-subscription-...:claude-sonnet-5-5[1m]):
// the terminal takes the two parts as --provider and -m. With no model, Hermes uses model.default of ~/.hermes/config.yaml.
function hermesTerminalCommand(model, resume) {
  if (resume) {
    if (!/^[\w-]{1,80}$/.test(resume)) throw new Error('bad session id');
    return `hermes chat -r ${resume}`;
  }
  if (!model) return HARNESS.hermes;
  if (!/^[\w./:-]{1,80}(\[1m\])?$/.test(model)) throw new Error('bad model name');
  const at = model.indexOf(':');
  return at > 0 ? `hermes chat -m '${model.slice(at + 1)}' --provider '${model.slice(0, at)}'` : `hermes chat -m '${model}'`;
}
// The session of a Hermes terminal window: the first terminal session of its folder that started after the window and that is
// not in [taken] (the sessions of the other windows). Null if none.
// Hermes writes source "local" and created_source "cli" for a terminal session.
function hermesTerminalSession(createdSec, cwd, db, taken = new Set()) {
  const own = !db;
  try {
    db ??= sharedDb(HERMES_DB);
    return db.prepare("SELECT id FROM sessions WHERE created_source = 'cli' AND cwd = ? AND started_at >= ? ORDER BY started_at").all(cwd, createdSec - 5)
      .find(r => !taken.has(r.id))?.id || null;
  } catch { return null; } finally { if (own) { try { db?.close(); } catch {} } }
}
// Antigravity keeps an index of its conversations (id, folders as file URIs, times), for the terminal and ACP alike: an ACP session
// id is a conversation id of `agy --conversation`.
const AGY_INDEX = join(HOME, '.gemini', 'antigravity-cli', 'conversation_summaries.db');
const AGY_BRAIN = join(HOME, '.gemini', 'antigravity-cli', 'brain');
function agyRows(where, ...args) {
  let db;
  try {
    db = sharedDb(AGY_INDEX);
    return db.prepare(`SELECT conversation_id AS id, workspace_uris AS uris, last_user_input_time AS input, step_count AS steps FROM conversation_summaries WHERE nesting_depth = 0 AND ${where} ORDER BY last_modified_time DESC LIMIT 50`).all(...args);
  } catch { return []; } finally { try { db?.close(); } catch {} }
}
// The Antigravity chats of the terminal (and the ACP chats whose bridge transcript is gone) for History, from the index of agy.
// A chat with a bridge transcript is listed from that file.
function agyChats() {
  let db;
  try {
    db = sharedDb(AGY_INDEX);
    return db.prepare("SELECT conversation_id AS id, title, preview, workspace_uris AS uris, last_modified_time AS at FROM conversation_summaries WHERE nesting_depth = 0 AND step_count > 0 ORDER BY last_modified_time DESC LIMIT 200").all()
      .filter(r => /^[\w-]{1,80}$/.test(r.id) && !existsSync(join(AGY_CHAT, `${r.id}.jsonl`)) && (r.title || r.preview) && agyFolders(r.uris).length)
      .map(r => ({ file: AGY_INDEX, harness: 'antigravity', id: r.id, modified: agyTime(r.at), entry: { cwd: agyFolders(r.uris)[0], title: String(r.title || r.preview).trim().replace(/\s+/g, ' ').slice(0, 120) } }));
  } catch { return []; } finally { try { db?.close(); } catch {} }
}
// The conversation of an Antigravity terminal window: the newest one of its folder with a message of the user after the window
// started, that no other window follows.
function agyTerminalConversation(sinceMs, cwd, taken = new Set()) {
  return agyRows('step_count > 0').find(r => !taken.has(r.id) && agyFolders(r.uris).includes(cwd) && agyTime(r.input) >= sinceMs - 5000)?.id || null;
}
// The conversation ids that the windows other than [session] follow.
const otherChats = session => new Set([...chatIds].filter(([name]) => name !== session).map(([, id]) => id));
// The transcript that the bridge of a chat-only window writes (all of the chat, or only its notes when the agent has its own
// store), or the Claude Code transcript.
function bridgeTranscript(harness, cwd, id) {
  const dir = harness === 'codex' ? CODEX_CHAT : harness === 'opencode' ? OPENCODE_CHAT : isPi(harness) ? PI_CHAT : ACP_CHAT[harness]?.dir;
  return dir ? join(dir, `${id}.jsonl`) : join(CONFIG_DIR(harness), 'projects', (cwd || '').replace(/[^a-zA-Z0-9]/g, '-'), `${id}.jsonl`);
}

// Chat only for OpenCode: opencode-bridge.mjs runs `opencode serve` and talks to mttyd like `claude -p` does (pipe in, file out).
// The chat is in the database of OpenCode, as in the terminal. The bridge writes its notes to OPENCODE_CHAT/<session id>.jsonl (readNotes).
const OPENCODE_CHAT = join(HOME, '.local', 'share', 'mtty', 'opencode-chat');
function opencodeHeadlessCommand(model, effort, resume, mode) {
  if (model && !/^[\w./-]{1,80}$/.test(model)) throw new Error('bad model name');
  if (effort && effort !== 'default' && !OC_VARIANTS.includes(effort)) throw new Error(`unknown effort: ${effort}`);
  if (resume && !/^ses_[A-Za-z0-9]+$/.test(resume)) throw new Error('bad session id');
  const env = [`MTTY_TRANSCRIPT_DIR=${OPENCODE_CHAT}`, toolsMcp() && `MTTY_TOOLS_MCP=${TOOLS_MCP}`, model && `MTTY_OPENCODE_MODEL=${model}`, effort && effort !== 'default' && `MTTY_OPENCODE_EFFORT=${effort}`,
    resume && `MTTY_OPENCODE_RESUME=${resume}`, PERMISSION_MODES.includes(mode) && `MTTY_OPENCODE_MODE=${mode}`].filter(Boolean).join(' ');
  const f = '"$MTTY_STATUS"';
  // The keys of the OpenCode accounts (opencode.env) are the same as in the terminal window.
  return `${keepPrev(f)}rm -f ${f}.in ${f}.stream && mkfifo ${f}.in && { set -a; [ -f "$HOME/.config/mtty/opencode.env" ] && . "$HOME/.config/mtty/opencode.env"; set +a; } && PATH="$HOME/.opencode/bin:$HOME/.local/bin:$PATH" ${env} node ${join(dirname(fileURLToPath(import.meta.url)), 'opencode-bridge.mjs')} <> ${f}.in > ${f}.stream 2> ${f}.err`;
}

// Switch the model and the effort of a running Codex window through its `/model` screens. "s" applies the choice for this session only.
const CODEX_LEVEL_LABEL = { low: 'Low', medium: 'Medium', high: 'High', xhigh: 'Extra high', max: 'Max', ultra: 'Ultra' };
const cxChosen = durable.map('cxChosen', sessionStores.store()); // session -> the model and effort picked in the app, until a new turn reports its own
const cxLast = sessionStores.store(); // session -> the usage of the window that the app last saw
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

// mttyd writes the OpenCode config of the window: the model, and the effort as the model options.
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
  // One file for each config: two windows with other models must not share one file.
  const body = JSON.stringify(config) + '\n';
  const file = join(CONF, `opencode-run-${createHash('sha1').update(body).digest('hex').slice(0, 10)}.json`);
  mkdirSync(CONF, { recursive: true });
  writeFileSync(file, body);
  return `OPENCODE_CONFIG=${file} sh ${join(CONF, 'opencode.sh')}${tail}`;
}

// The local harness: llama.cpp serves one model on its own port and pi runs against it.
// pi is light: its prompt is about 1,300 tokens. OpenCode sends 7,900 and Claude Code more, too much for a model of this size.
// All models run on the CPU: the Linux userland cannot load the phone's GPU libraries.
// `sampling` holds the settings from the model card of the vendor (Liquid AI). Qwen3.5 and Gemma 4 have none yet: the server defaults apply.
const LOCAL_MODELS = {
  lfm3: {
    name: 'LFM3 1.7B', port: 8081, size: '1 GB', sampling: '--temp 0.1 --top-k 50 --repeat-penalty 1.1',
    file: 'LFM3-1.7B-QAD-Q4_0.gguf',
    url: 'https://huggingface.co/LiquidAI/LFM3-1.7B-GGUF/resolve/main/LFM3-1.7B-QAD-Q4_0.gguf',
  },
  'lfm2.5': {
    name: 'LFM2.5 1.2B', port: 8082, size: '0.7 GB', sampling: '--temp 0.1 --top-k 50 --repeat-penalty 1.05',
    file: 'LFM2.5-1.2B-Instruct-Q4_0.gguf',
    url: 'https://huggingface.co/LiquidAI/LFM2.5-1.2B-Instruct-GGUF/resolve/main/LFM2.5-1.2B-Instruct-Q4_0.gguf',
  },
  'lfm2.5-8b': {
    name: 'LFM2.5 8B A1B', port: 8083, size: '4.8 GB', sampling: '--temp 0.2 --top-k 80 --repeat-penalty 1.05',
    file: 'LFM2.5-8B-A1B-Q4_0.gguf',
    url: 'https://huggingface.co/LiquidAI/LFM2.5-8B-A1B-GGUF/resolve/main/LFM2.5-8B-A1B-Q4_0.gguf',
  },
  'granite4.2-3b': {
    name: 'Granite 4.2 3B', port: 8086, size: '2.1 GB', sampling: '--temp 1.0 --top-p 0.95 --chat-template-kwargs {"enable_thinking":false}',
    file: 'granite-4.2-3b-Q4_0.gguf',
    url: 'https://huggingface.co/ibm-granite/granite-4.2-3b-GGUF/resolve/main/granite-4.2-3b-Q4_0.gguf',
  },
  'granite4.2-8b': {
    name: 'Granite 4.2 8B (slow)', port: 8087, size: '5.1 GB', sampling: '--temp 1.0 --top-p 0.95 --chat-template-kwargs {"enable_thinking":false}',
    file: 'granite-4.2-8b-Q4_0.gguf',
    url: 'https://huggingface.co/ibm-granite/granite-4.2-8b-GGUF/resolve/main/granite-4.2-8b-Q4_0.gguf',
  },
  'qwen3.5-4b': {
    name: 'Qwen3.5 4B', port: 8084, size: '2.6 GB',
    file: 'Qwen3.5-4B-Q4_0.gguf',
    url: 'https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/resolve/main/Qwen3.5-4B-Q4_0.gguf',
  },
  // Uncensored Qwen3.5 (HauhauCS, refusals removed; the card claims no capability loss, with no numbers). Qwen3.5 mixes linear and full attention layers: its KV cache is small, so a 64K window is cheap. Thinking is off. NOT tested on the phone: speed and memory at 64K.
  'qwen3.5-2b-unc': {
    name: 'Qwen3.5 2B uncensored', port: 8088, size: '1.3 GB', ctx: 65536,
    sampling: '--temp 0.7 --top-p 0.8 --top-k 20 --chat-template-kwargs {"enable_thinking":false}',
    file: 'Qwen3.5-2B-Uncensored-HauhauCS-Aggressive-Q4_K_M.gguf',
    url: 'https://huggingface.co/HauhauCS/Qwen3.5-2B-Uncensored-HauhauCS-Aggressive/resolve/main/Qwen3.5-2B-Uncensored-HauhauCS-Aggressive-Q4_K_M.gguf',
  },
  'qwen3.5-4b-unc': {
    name: 'Qwen3.5 4B uncensored', port: 8089, size: '2.7 GB', ctx: 65536,
    sampling: '--temp 0.7 --top-p 0.8 --top-k 20 --chat-template-kwargs {"enable_thinking":false}',
    file: 'Qwen3.5-4B-Uncensored-HauhauCS-Aggressive-Q4_K_M.gguf',
    url: 'https://huggingface.co/HauhauCS/Qwen3.5-4B-Uncensored-HauhauCS-Aggressive/resolve/main/Qwen3.5-4B-Uncensored-HauhauCS-Aggressive-Q4_K_M.gguf',
  },
  'gemma4-e2b': {
    name: 'Gemma 4 E2B', port: 8085, size: '3.3 GB',
    file: 'gemma-4-E2B_q4_0-it.gguf',
    url: 'https://huggingface.co/google/gemma-4-E2B-it-qat-q4_0-gguf/resolve/main/gemma-4-E2B_q4_0-it.gguf',
  },
};
// Models the user added from Hugging Face. They live in local-models.json and join the list above.
const CUSTOM_LOCAL = join(homedir(), '.config', 'mtty', 'local-models.json');
const BUILTIN_LOCAL = new Set(Object.keys(LOCAL_MODELS));
// The ids go into a shell `case` pattern: keep only the ids that hfModelId can make.
const readCustomLocal = () => {
  try {
    const all = JSON.parse(readFileSync(CUSTOM_LOCAL, 'utf8'));
    return Object.fromEntries(Object.entries(all).filter(([id, m]) => /^[a-z0-9.-]{1,48}$/.test(id) && m && typeof m === 'object'));
  } catch { return {}; }
};
Object.assign(LOCAL_MODELS, readCustomLocal());
let LOCAL_ENTRIES = Object.entries(LOCAL_MODELS);

// The script builds llama.cpp, installs Oh My Pi and loads the model on the first start, then starts the server if it does not run.
// Usage: local-lfm.sh <model> [install]. With `install` it stops before it starts the server. The model `pi` installs only Oh My Pi.
// A file name comes from a Hugging Face repo: a third party. Single quotes keep `$(...)` and backticks in it from running.
const shq = v => `'${String(v ?? '').replace(/'/g, `'\\''`)}'`;
const localScript = () => `set -e
D="$HOME/.local/share/mtty/lfm3"
mkdir -p "$D"
ONLYPI=0
case "$1" in
  pi) ONLYPI=1; FILE=""; URL=""; PORT=0; SIZE=""; CTX=32768; SAMPLING="" ;;
${LOCAL_ENTRIES.map(([id, m]) => `  ${id}) FILE=${shq(m.file)}; URL=${shq(m.url)}; PORT=${Number(m.port) || 0}; SIZE=${shq(m.size)}; CTX=${Number(m.ctx) || 32768}; SAMPLING=${shq(m.sampling || '')} ;;`).join('\n')}
  *) echo "unknown model: $1"; exit 1 ;;
esac
BD="$D/llama.cpp/build/bin"
BIN="$BD/llama"
GGUF="$D/$FILE"
if [ $ONLYPI = 0 ] && [ ! -x "$BIN" ]; then
  echo "First start: building llama.cpp. This takes several minutes."
  if command -v apt-get >/dev/null; then apt-get -y install --no-install-recommends cmake g++ make git
  elif command -v dnf >/dev/null; then dnf -y install cmake gcc-c++ make git
  else pacman -S --noconfirm --needed cmake gcc make git; fi
  [ -d "$D/llama.cpp" ] || git clone --depth 1 https://github.com/ggml-org/llama.cpp "$D/llama.cpp"
  cmake -S "$D/llama.cpp" -B "$D/llama.cpp/build" -DCMAKE_BUILD_TYPE=Release -DLLAMA_CURL=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF
  cmake --build "$D/llama.cpp/build" --target llama-app -j 4
fi
# "pi install" installs Oh My Pi. A model install adds Oh My Pi only when neither Oh My Pi nor pi is there: Local AI uses the one that is there.
if [ ! -x "$HOME/.local/bin/omp" ] && { [ $ONLYPI = 1 ] || [ ! -x "$HOME/.local/bin/pi" ]; }; then
  echo "Installing Oh My Pi."
  curl -fsSL https://omp.sh/install -o /tmp/mtty-omp-install.sh && sh /tmp/mtty-omp-install.sh --binary </dev/null >"$D/omp.log" 2>&1 || {
    echo "Oh My Pi install failed: $(tail -2 "$D/omp.log" | tr '\\n' ' ')"
    exit 1
  }
fi
# Remove the old pi packages. The new pi package is its own agent (pimono) and stays.
if [ -d "$HOME/.local/lib/node_modules/@mariozechner/pi-coding-agent" ] || [ -d "$HOME/.local/share/mtty/pi" ]; then
  echo "Removing the old pi."
  PATH="$D/node/bin:$PATH" npm uninstall -g @mariozechner/pi-coding-agent >/dev/null 2>&1 || true
  rm -rf "$HOME/.local/share/mtty/pi"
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
  nohup $PIN "$BIN" serve -m "$GGUF" --alias "$1" --jinja -c $CTX -t $THREADS -fa on --metrics $SAMPLING --host 127.0.0.1 --port $PORT >"$D/server-$1.log" 2>&1 &
  for i in $(seq 120); do curl -sf http://127.0.0.1:$PORT/health >/dev/null && break; sleep 1; done
fi
`;

// omp.sh starts omp with the keys of mtty as environment variables (omp keeps its own logins in agent.db, not
// in auth.json), with no setup wizard and with our agent folder. omp has web search built in.
const OMP_SH = join(CONF, 'omp.sh');
// pimono.sh starts pi the same way: the same agent folder (auth.json, models.json, AGENTS.md) and keys.
const PIMONO_SH = join(CONF, 'pimono.sh');
const OMP_ENV = join(CONF, 'omp.env');
// With a Google key on the accounts page agy runs on that key (modelProvider gemini). Without one it asks for a Google sign-in, as before.
const AGY_SCRIPT = `#!/bin/sh
# Written by mttyd: runs Antigravity with the Google key of mtty, if there is one.
C="$HOME/.config/mtty"
S="$HOME/.gemini/antigravity-cli/settings.json"
[ -f "$C/omp.env" ] && { set -a; . "$C/omp.env"; set +a; }
if [ -n "$GEMINI_API_KEY" ]; then
  mkdir -p "$(dirname "$S")"; [ -f "$S" ] || echo '{}' > "$S"
  jq '.modelProvider="gemini"' "$S" > "$S.tmp" && cat "$S.tmp" > "$S"; rm -f "$S.tmp"; : > "$C/agy-key-mode"
elif [ -f "$C/agy-key-mode" ]; then
  [ -f "$S" ] && { jq 'del(.modelProvider)' "$S" > "$S.tmp" && cat "$S.tmp" > "$S"; rm -f "$S.tmp"; }
  rm -f "$C/agy-key-mode"
fi
# A resume (MTTY_AGY_TRUST, agyTerminalCommand): the folder joins trustedWorkspaces, so agy asks no trust question.
if [ -n "$MTTY_AGY_TRUST" ]; then
  mkdir -p "$(dirname "$S")"; [ -f "$S" ] || echo '{}' > "$S"
  jq --arg d "$PWD" '.trustedWorkspaces = (((.trustedWorkspaces // []) + [$d]) | unique)' "$S" > "$S.tmp" && cat "$S.tmp" > "$S"; rm -f "$S.tmp"
fi
exec agy "$@"
`;
const OMP_SCRIPT = `#!/bin/sh
# Written by mttyd: runs Oh My Pi with the keys of mtty.
C="${CONF}"
[ -f "$C/opencode.env" ] && { set -a; . "$C/opencode.env"; set +a; }
[ -f "$C/omp.env" ] && { set -a; . "$C/omp.env"; set +a; }
export OMP_SKIP_SETUP=1 PI_CODING_AGENT_DIR="$C/omp-agent"
exec "$HOME/.local/bin/omp" "$@"
`;
const PIMONO_SCRIPT = `#!/bin/sh
# Written by mttyd: runs pi with the keys of mtty.
C="${CONF}"
[ -f "$C/opencode.env" ] && { set -a; . "$C/opencode.env"; set +a; }
[ -f "$C/omp.env" ] && { set -a; . "$C/omp.env"; set +a; }
export PI_CODING_AGENT_DIR="$C/pi-agent"
exec "$HOME/.local/bin/pi" "$@"
`;
// The keys of auth.json as the environment variables that omp reads.
const OMP_KEY_ENV = { deepseek: 'DEEPSEEK_API_KEY', openrouter: 'OPENROUTER_API_KEY', anthropic: 'ANTHROPIC_API_KEY', openai: 'OPENAI_API_KEY', google: 'GEMINI_API_KEY' };
const modelMemo = new Map(); // name -> { at, list } or { run: Promise }: see memoModels
function writeOmpEnv() {
  const keys = readJson(join(PI_DIR, 'auth.json'));
  const lines = Object.entries(OMP_KEY_ENV).filter(([id]) => keys[id]?.key).map(([id, v]) => `${v}='${String(keys[id].key).replace(/'/g, "'\\''")}'`);
  mkdirSync(CONF, { recursive: true });
  writeFileSync(OMP_ENV, lines.join('\n') + (lines.length ? '\n' : ''), { mode: 0o600 });
  modelMemo.clear(); // a new key can add models
}

// The window command of the local harness for one model.
// Local AI runs on Oh My Pi when it is installed, else on pi.
// It runs at start, before piInstalled and pimonoInstalled exist: it checks the files itself.
const localSh = () => (!existsSync(join(HOME, '.local', 'bin', 'omp')) && existsSync(join(HOME, '.local', 'bin', 'pi')) ? PIMONO_SH : OMP_SH);
function localCommand(model = 'lfm3') {
  if (!LOCAL_MODELS[model]) throw new Error(`unknown local model: ${model}`);
  const sh = localSh();
  return `sh ${join(CONF, 'local-lfm.sh')} ${model} && MTTY_PI_SOCK="$MTTY_STATUS.pisock" sh ${sh}${sh === OMP_SH ? ' --allow-home' : ''} -e ${join(CONF, 'pi-bridge.ts')} --provider local-${model} --model ${model} --thinking off --session-dir "$MTTY_STATUS.pi"`;
}

// The pi config of the local harness: one OpenAI-compatible provider for each model, the llama.cpp server.
function setupLocal() {
  mkdirSync(PI_DIR, { recursive: true });
  // The keys live in the folder of pi first: Oh My Pi gets a copy (it also gets them as variables, writeOmpEnv).
  const auth = join(PI_DIR, 'auth.json');
  if (existsSync(auth)) toPiDirs('auth.json', readFileSync(auth, 'utf8'), 0o600);
  writeFileSync(join(CONF, 'local-lfm.sh'), localScript());
  copyFileSync(fileURLToPath(new URL('./pi-bridge.ts', import.meta.url)), join(CONF, 'pi-bridge.ts'));
  writeFileSync(OMP_SH, OMP_SCRIPT);
  writeFileSync(PIMONO_SH, PIMONO_SCRIPT);
  writeFileSync(join(CONF, 'agy.sh'), AGY_SCRIPT);
  writeOmpEnv();
  writeAgentNotes();
  toPiDirs('models.json', JSON.stringify({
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
HARNESS.pimono ??= piCommand(undefined, undefined, false, PIMONO_SH);

// The optional Local AI download: llama.cpp, pi and a model. The app starts it from Settings and shows the last output line.
const LOCAL_DIR = join(HOME, '.local', 'share', 'mtty');
const localReady = model => ['lfm3/llama.cpp/build/bin/llama', `lfm3/${LOCAL_MODELS[model].file}`].every(f => existsSync(join(LOCAL_DIR, f)))
  && (piInstalled() || pimonoInstalled());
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

// The login of each git host, for ACCOUNT_TTL: each `accounts` request ran `command -v` and `gh auth status` (about 1 s of
// spawns a minute in a profile). A change of a sign-in ([tellAccounts]) reads them again.
const accountLogins = new Map();
const ACCOUNT_TTL = 60_000;
async function accountLogin(id, h, fresh) {
  const hit = accountLogins.get(id);
  if (!fresh && hit && Date.now() - hit.at < ACCOUNT_TTL) return hit;
  const installed = (await capture('sh', ['-c', `command -v ${h.cli}`])).code === 0;
  let user = null;
  if (installed) {
    const r = await capture(h.cli, ['auth', 'status', '--hostname', h.host]);
    if (r.code === 0) user = r.text.match(/Logged in to \S+ (?:account|as) (\S+)/)?.[1] || 'connected';
    if (id === 'gitlab' && user) await gitlabHttps();
  }
  const got = { at: Date.now(), installed, user };
  accountLogins.set(id, got);
  return got;
}

async function accountList(fresh = false) {
  return Promise.all(Object.entries(GIT_HOSTS).map(async ([id, h]) => {
    const { installed, user } = await accountLogin(id, h, fresh);
    const { state, code, url, error } = acct[id];
    return { id, name: h.name, host: h.host, installed, user, state: installed ? state : state === 'installing' ? state : 'idle', code: code || null, url: url || null, error: error || null };
  }));
}

const tellAccounts = async () => { const list = await accountList(true); for (const c of clients) c({ t: 'accounts', list }); };

// Agents with no sign-in of their own: the API key goes into the env file that the agent reads.
const AGENT_KEYS = { deepseek: { name: 'DEEPSEEK_API_KEY', file: join(HOME, '.dsh', '.env') } };
function agentKeySet(id) {
  const k = AGENT_KEYS[id];
  try { return new RegExp(`^${k.name}=\\S`, 'm').test(readFileSync(k.file, 'utf8')); } catch { return false; }
}
function saveAgentKey(id, key) {
  const k = AGENT_KEYS[id];
  if (!k) throw new Error('This agent takes no key here');
  if (!/^[\x21-\x7e]{8,300}$/.test(key)) throw new Error('That does not look like a key');
  let old = '';
  try { old = readFileSync(k.file, 'utf8'); } catch {}
  const lines = old.split('\n').filter(l => l && !l.startsWith(`${k.name}=`));
  mkdirSync(dirname(k.file), { recursive: true });
  writeFileSync(k.file, [...lines, `${k.name}=${key}`].join('\n') + '\n', { mode: 0o600 });
}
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
  const script = `if command -v pacman >/dev/null; then pacman -S --noconfirm --needed github-cli glab
    elif command -v dnf >/dev/null; then dnf -y install gh glab
    else apt-get update && apt-get -y install --no-install-recommends gh glab; fi`;
  const r = await capture('sh', ['-c', script]);
  for (const st of Object.values(acct)) Object.assign(st, { state: 'idle', error: r.code === 0 ? null : (r.text.split('\n').pop() || 'Install failed') });
  tellAccounts();
}

const readyModels = () => LOCAL_ENTRIES.filter(([id]) => localReady(id));
const localInstalls = new Map(); // model -> { line } of a running install

// A `local` message: the model, with its name and size for the Settings row.
const localMsg = (model, state, line) => ({ model, name: LOCAL_MODELS[model].name, size: LOCAL_MODELS[model].size, state, line, custom: !BUILTIN_LOCAL.has(model) });

// Hugging Face (huggingface.js): search GGUF models, list the GGUF files of one repo, add one file as a local model.
const hf = createHuggingFace();
const hfSearch = q => hf.search(q);
const hfFiles = repo => hf.files(repo);
function hfAdd(repo, file, size) {
  const id = hfModelId(file);
  if (!LOCAL_MODELS[id]) {
    const used = new Set(Object.values(LOCAL_MODELS).map(m => m.port));
    let port = 8090; while (used.has(port)) port++;
    const entry = hfEntry(repo, file, size, port);
    const custom = readCustomLocal();
    custom[id] = entry;
    writeAtomic(CUSTOM_LOCAL, JSON.stringify(custom, null, 2) + '\n');
    LOCAL_MODELS[id] = entry;
    LOCAL_ENTRIES = Object.entries(LOCAL_MODELS);
    setupLocal();
  }
  installLocal(id);
  return id;
}
// Removes the model file. A model from Hugging Face also leaves the list.
function localRemove(id) {
  const m = LOCAL_MODELS[id];
  if (!m || localInstalls.has(id)) return false;
  run('pkill', ['-f', '--', `--alias ${id} `]).catch(() => {});
  rmSync(join(LOCAL_DIR, 'lfm3', m.file), { force: true });
  rmSync(join(LOCAL_DIR, 'lfm3', m.file + '.part'), { force: true });
  rmSync(join(LOCAL_DIR, 'lfm3', `server-${id}.log`), { force: true }); // the log of its llama.cpp server
  if (!BUILTIN_LOCAL.has(id)) {
    const custom = readCustomLocal();
    delete custom[id];
    writeAtomic(CUSTOM_LOCAL, JSON.stringify(custom, null, 2) + '\n');
    delete LOCAL_MODELS[id];
    LOCAL_ENTRIES = Object.entries(LOCAL_MODELS);
    setupLocal();
  }
  return true;
}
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
    tellHarnesses();
  });
}
/** Sends the list of harnesses again: it changes when the first local model arrives or the last one goes. */
async function tellHarnesses() {
  const list = await sessions();
  for (const c of clients) c({ t: 'sessions', list, harness: harnessList() });
}

// The pi harness for cloud providers: pi, its keys and its model list. The keys are in the auth.json of the pi agent dir.
const PI_PROVIDERS = [
  { id: 'deepseek', name: 'DeepSeek' }, { id: 'openrouter', name: 'OpenRouter' },
  { id: 'anthropic', name: 'Anthropic (API key)' }, { id: 'openai', name: 'OpenAI' }, { id: 'google', name: 'Google Gemini' },
];
const piAuthPath = () => join(PI_DIR, 'auth.json');
const piInstalled = () => existsSync(join(HOME, '.local', 'bin', 'omp'));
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
  toPiDirs('auth.json', JSON.stringify(keys, null, 2) + '\n', 0o600);
  writeOmpEnv();
}

function installPi() {
  if (piInstall || piInstalled()) return;
  piInstall = { line: 'Starting' };
  runInstall('pi', piInstall, tellPi, () => { piInstall = null; tellPi(); });
}

// The models of the providers that have a key, from `omp models --json`. A model id is "provider/model".
// The model lists of pi and Oh My Pi take some seconds (a process each). One run serves all the requests that come while it
// runs, and a full list stays for 10 min. An empty list is not kept: the next request tries again.
function memoModels(name, load) {
  const m = modelMemo.get(name);
  if (m?.run) return m.run;
  if (m && Date.now() - m.at < 10 * 60_000) return Promise.resolve(m.list);
  const run = load().then(list => { if (list.length) modelMemo.set(name, { at: Date.now(), list }); else modelMemo.delete(name); return list; });
  modelMemo.set(name, { run });
  return run;
}
const piModels = () => memoModels('pi', piModelsNow);
const pimonoModels = () => memoModels('pimono', pimonoModelsNow);
function piModelsNow() {
  return new Promise(resolve => {
    execFile('sh', [OMP_SH, 'models', '--json'], { timeout: 60000, maxBuffer: 16 * 1024 * 1024 }, (_err, out) => {
      let models = [];
      try { models = JSON.parse(String(out || '')).models || []; } catch {}
      resolve(models.filter(m => m.kind === 'chat' && !m.provider.startsWith('local-')).map(m => ({
        id: m.selector || `${m.provider}/${m.id}`, name: m.name || m.id, group: PI_PROVIDERS.find(p => p.id === m.provider)?.name || m.provider,
        note: m.contextWindow ? `${Math.round(m.contextWindow / 1000)}K context` : '',
      })));
    });
  });
}

// The models of pi: `pi --list-models` prints a table (provider, model, context, ...). Local models belong to the local harness.
function pimonoModelsNow() {
  return new Promise(resolve => {
    execFile('sh', [PIMONO_SH, '--offline', '--list-models'], { timeout: 60000, maxBuffer: 16 * 1024 * 1024 }, (_err, out) => {
      resolve(parsePiModelTable(String(out || '')).filter(m => !m.provider.startsWith('local-')).map(m => ({
        id: `${m.provider}/${m.model}`, name: m.model, group: PI_PROVIDERS.find(p => p.id === m.provider)?.name || m.provider,
        note: m.context ? `${m.context} context` : '',
      })));
    });
  });
}

// The window command of the pi harness. [model] is "provider/model".
// pi thinking levels. The level applies to models that can reason; pi ignores it for the others.
const PI_EFFORTS = ['off', 'minimal', 'low', 'medium', 'high', 'xhigh'];

// [sh] is omp.sh (Oh My Pi) or pimono.sh (pi). --allow-home is a flag of Oh My Pi only.
function piCommand(model, effort, resume, sh = OMP_SH) {
  if (model && !/^[\w./:-]{1,120}$/.test(model)) throw new Error('bad model name');
  if (effort && !PI_EFFORTS.includes(effort)) throw new Error(`unknown effort: ${effort}`);
  return `MTTY_PI_SOCK="$MTTY_STATUS.pisock" sh ${sh}${sh === OMP_SH ? ' --allow-home' : ''} -e ${join(CONF, 'pi-bridge.ts')}${model ? ` --model ${model}` : ''}${effort ? ` --thinking ${effort}` : ''} --session-dir "$MTTY_STATUS.pi"${resume ? ' -c' : ''}`;
}

// Chat only for pi and Oh My Pi: pi-rpc-bridge.mjs runs `<omp.sh|pimono.sh> --mode rpc` on the session folder of the window, the
// store of the terminal too (readPi reads it in both modes). The bridge writes only the replies to its own slash commands (notes).
const PI_CHAT = join(HOME, '.local', 'share', 'mtty', 'pi-chat');
function piHeadlessCommand(model, effort, resume, sh = OMP_SH) {
  if (model && !/^[\w./:-]{1,120}$/.test(model)) throw new Error('bad model name');
  if (effort && !PI_EFFORTS.includes(effort)) throw new Error(`unknown effort: ${effort}`);
  const env = [`MTTY_TRANSCRIPT_DIR=${PI_CHAT}`, `MTTY_PI_SCRIPT=${sh}`, 'MTTY_PI_SESSIONS="$MTTY_STATUS.pi"',
    model && `MTTY_PI_MODEL='${model}'`, effort && `MTTY_PI_THINKING=${effort}`, resume && 'MTTY_PI_CONTINUE=1'].filter(Boolean).join(' ');
  const f = '"$MTTY_STATUS"';
  return `${keepPrev(f)}rm -f ${f}.in ${f}.stream && mkfifo ${f}.in && PATH="$HOME/.local/bin:$PATH:${NODE_DIR}/node/bin" ${env} node ${join(dirname(fileURLToPath(import.meta.url)), 'pi-rpc-bridge.mjs')} <> ${f}.in > ${f}.stream 2> ${f}.err`;
}

// The OpenCode Go key is read from two places: pi's auth.json and opencode.env (OpenCode and Codex).
// Either counts. Saving one fills the other, and mttyd copies an existing key into the missing one at startup.
function goKey() {
  const fromEnv = (() => { try { return readFileSync(OPENCODE_ENV, 'utf8').match(/^OPENCODE_API_KEY=(\S+)$/m)?.[1]; } catch { return null; } })();
  return fromEnv || null;
}
const goReady = () => !!goKey();

// The Go key goes into opencode.env, never to the app.
function saveGoKey(key) {
  // The shell sources opencode.env: a key with `$`, `;` or a quote would run or break there.
  if (!/^[\w.~+\/=-]{10,300}$/.test(key || '')) throw new Error('The key has 10 to 300 letters, digits and . _ ~ + / = -');
  mkdirSync(CONF, { recursive: true });
  writeFileSync(OPENCODE_ENV, `OPENCODE_API_KEY=${key}\n`, { mode: 0o600 });
  modelMemo.clear(); // a new key can add models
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
  writeAtomic(orSettingsPath(), JSON.stringify(settings, null, 2) + '\n', { mode: 0o600 });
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
// The effort levels of OpenCode are "variants". Not every model has them.
const OC_VARIANTS = ['none', 'low', 'medium', 'high', 'xhigh', 'max'];
const ocModelNames = new Map(); // "provider/model" -> the name on the screen
const ocChosen = durable.map('ocChosen', sessionStores.store()); // session -> the model and effort picked in the app, until OpenCode reports its own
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
    // OpenCode may open its variant list after a model with variants: the effort has its own control, so close it. The list
    // covers the footer: close it before the check.
    if ((await screen(session)).includes('Select variant')) { await tmux('send-keys', '-t', session, 'Escape'); await ocSleep(400); }
    const text = await screen(session);
    const foot = text.split('\n').find(l => /^\s*┃\s+(?:Build|Plan)\b/.test(l)) || '';
    if (foot.includes(name) && (!label || foot.includes(label))) {
      ocChosen.set(session, { modelId: id, model: name, effort: null });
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

// A Claude Code window without a login shows the sign-in screen, and a message sent into it is lost.
function claudeSignedIn(harness = 'claude') {
  if (process.env.ANTHROPIC_API_KEY) return true;
  try {
    const settings = readJson(join(CONFIG_DIR(harness), 'settings.json'));
    if (settings.env?.ANTHROPIC_AUTH_TOKEN || settings.env?.ANTHROPIC_API_KEY) return true;
  } catch {}
  // Only the file is there: mttyd does not read a login file of an agent.
  return existsSync(join(CONFIG_DIR(harness), '.credentials.json'));
}

async function modelList(harness) {
  return adapterOf(harness).models(harness);
}

async function opencodeModelList() {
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

// `/model` also saves the model as the default for new sessions, as in the terminal.
async function switchModel(session, model) {
  if (!/^[\w./:-]{1,100}(\[1m\])?$/.test(model || '')) throw new Error('bad model name');
  const window = (await tmux('display-message', '-p', '-t', session, '#{window_name}')).trim();
  const hl = await headlessOf(session);
  const how = need(kindOf(window), 'setModel', modeOf(hl));
  // The answer of Claude Code sets the model (headless.js, control_response): the stream keeps it, so a restart of mttyd reads it again.
  if (how === 'control') return headlessWrite(hl, controlRequest(`model-${Date.now()}`, { subtype: 'set_model', model }));
  if (how === 'opencode-tui') return ocSwitchModel(session, model);
  if (how === 'codex-tui') return codexSwitch(session, model, null);
  return send(session, `/model ${model}`); // slash
}

// The newest plan limits of an agent account, from the status line files of its windows: a new chat shows them before
// its first request (seedLimits). [except]: the file of the window that asks.
// The last limits of each account, kept on disk: a chat only window writes no status line file, and a restart of mttyd
// keeps them.
const LIMITS_FILE = join(STATUS, '..', 'limits.json');
// [at] is the time of the numbers (ms), not of their arrival: an older sample never overwrites a newer one.
// mttyd is the only writer of limits.json: it reads the file once and keeps it in memory (the usage of each reader asks
// for it many times a second).
let limitsAll = null;
const keptLimits = () => (limitsAll ??= readJson(LIMITS_FILE));
function rememberLimits(harness, fiveHour, sevenDay, at) {
  if (!fiveHour && !sevenDay) return;
  const all = keptLimits();
  const old = all[harness];
  if (old && (at <= (old.at || 0))) return;
  all[harness] = { fiveHour: fiveHour || null, sevenDay: sevenDay || null, at };
  accountLimitsMemo.clear();
  try { writeAtomic(LIMITS_FILE, JSON.stringify(all)); } catch {}
}
// The context window of each model, from the last turn end that named it. A chat-only session learns its window only at the
// end of a turn: until then this file gives it, so the context ring shows from the first reply.
const WINDOWS_FILE = join(STATUS, '..', 'context-windows.json');
let knownWindows = null;
/** Adds known windows ([id, size] pairs) that the file does not have yet. A window from a turn end stays the truth. */
function seedWindows(pairs) {
  knownWindows ??= readJson(WINDOWS_FILE);
  let changed = false;
  for (const [id, size] of pairs) if (size > 0 && !knownWindows[id]) { knownWindows[id] = { contextWindow: size }; changed = true; }
  if (changed) try { writeAtomic(WINDOWS_FILE, JSON.stringify(knownWindows)); } catch {}
}
function modelWindows(modelUsage) {
  knownWindows ??= readJson(WINDOWS_FILE);
  let changed = false;
  for (const [id, m] of Object.entries(modelUsage || {})) {
    if (m?.contextWindow && knownWindows[id]?.contextWindow !== m.contextWindow) { knownWindows[id] = { contextWindow: m.contextWindow }; changed = true; }
  }
  if (changed) try { writeAtomic(WINDOWS_FILE, JSON.stringify(knownWindows)); } catch {}
  return { ...knownWindows, ...modelUsage };
}
// Load the catalog once at start: the windows of the OpenCode models are known before the first chat.
setTimeout(() => goModels().catch(() => {}), 5000).unref();
// The status files change once a turn at most: their newest limits are kept for 2 s.
const accountLimitsMemo = new Map();
function accountLimits(harness, except) {
  const key = `${harness}\0${except || ''}`, hit = accountLimitsMemo.get(key);
  if (hit && Date.now() - hit.at < 2000) return hit.best;
  const best = accountLimitsNow(harness, except);
  accountLimitsMemo.set(key, { at: Date.now(), best });
  return best;
}
function accountLimitsNow(harness, except) {
  const kept = keptLimits()[harness];
  let best = kept ? { fiveHour: kept.fiveHour, sevenDay: kept.sevenDay } : null, at = kept?.at || 0;
  try {
    for (const f of readdirSync(STATUS)) {
      if (!f.endsWith(`.${harness}.json`) || join(STATUS, f) === except) continue;
      const st = readJson(join(STATUS, f)), m = statusSampleAt(st);
      if (m <= at) continue;
      const rl = st.rate_limits;
      if (rl?.five_hour || rl?.seven_day) { best = { fiveHour: rl.five_hour || null, sevenDay: rl.seven_day || null }; at = m; }
    }
  } catch {}
  return best;
}

// Live plan usage. While an app is connected, mttyd asks the usage API of each signed-in Claude Code account every 30 s
// (60 s after a 429 or a 401), and at once on `usage-refresh` (the app opens the Usage screen). The answer goes to limits.json
// (accountLimits) and, by `planVersion`, to the usage message of each reader: the newest of poll and status line wins (planusage.js).
// The token never leaves planusage.js; a 401 marks the data stale, and mttyd does not refresh the login.
const planPoll = new Map(); // harness -> { data, at, stale, next, busy }
let planVersion = 0;
async function pollPlanUsage(harness) {
  const old = planPoll.get(harness);
  if (old?.busy) return;
  planPoll.set(harness, { ...old, busy: true });
  const { status, data } = await fetchPlanUsage(CONFIG_DIR(harness));
  const next = pollStep(old, status, data, Date.now());
  planPoll.set(harness, next);
  // Each answer is newer than a status line that came before it, so each answer counts, even with the same numbers.
  if (next.stale !== !!old?.stale || next.at !== old?.at) planVersion++;
  if (status === 200 && data) rememberLimits(harness, data.fiveHour, data.sevenDay, next.at);
}
function pollPlanAll(force) {
  if (!clients.size) return;
  for (const a of claudeAccountList()) {
    if (a.signedIn && (force || Date.now() >= (planPoll.get(a.harness)?.next || 0))) pollPlanUsage(a.harness).catch(() => {});
  }
  if (agySignedIn() && (force || (agyBusyNow() && Date.now() >= (agyPlanPoll.next || 0)) || (agyPlanPoll.at === 0 && agyOpenNow()))) agyUsage(force).catch(() => {});
}
setInterval(() => pollPlanAll(false), 5000).unref();

// The Usage page of all agents (usage-all): the plan limits of each Claude Code account, Antigravity and Codex, with no chat open.
// Each signed-in Claude account and Antigravity are asked again now (at most USAGE_ALL_WAIT ms); an account with no answer shows its kept
// limits (limits.json) with their time. Codex has no usage API: the limits of its newest chat (its rollout) show.
const USAGE_ALL_WAIT = 8000;
async function usageAll() {
  const accounts = claudeAccountList();
  const tasks = accounts.filter(a => a.signedIn).map(a => pollPlanUsage(a.harness).catch(() => {}));
  if (agySignedIn()) tasks.push(agyUsage(false).catch(() => {}));
  await Promise.race([
    Promise.all(tasks),
    new Promise(r => setTimeout(r, USAGE_ALL_WAIT)),
  ]);
  const kept = keptLimits();
  const list = accounts.map(a => {
    const poll = planPoll.get(a.harness);
    const k = kept[a.harness];
    const data = poll?.data || k;
    return {
      harness: a.harness, agent: 'claude', name: a.name, signedIn: a.signedIn, stale: !!poll?.stale || !poll?.data,
      fiveHour: data?.fiveHour || null, sevenDay: data?.sevenDay || null, windows: poll?.data?.windows || [], at: poll?.at || k?.at || 0,
    };
  });
  if (agySignedIn() || agyPlanPoll.data) {
    const ad = agyPlanPoll.data;
    list.push({
      harness: 'antigravity', agent: 'antigravity', name: 'Antigravity', signedIn: agySignedIn(), stale: !!agyPlanPoll.stale || !ad,
      fiveHour: ad?.fiveHour || null, sevenDay: ad?.sevenDay || null, windows: ad?.windows || [], at: agyPlanPoll.at || 0,
    });
  }
  const codex = chatFiles().find(f => f.harness === 'codex');
  const cu = codex && codexUsage(codex.file);
  if (cu && (cu.fiveHour || cu.sevenDay || cu.windows.length)) {
    list.push({ harness: 'codex', agent: 'codex', name: 'Codex', signedIn: true, stale: true, fiveHour: cu.fiveHour, sevenDay: cu.sevenDay, windows: cu.windows, at: codex.modified });
  }
  return list;
}

// Follows one window: its transcript (new lines only) and its status JSON. Calls send with app messages.
function reader(out, images) {
  let key = '', statusMtime = 0, sentUsage;
  // The chat, usage and working messages name the session that they belong to. The app drops a message of a session that
  // it no longer shows: after a tab switch, a message of the tab before can still be on the way (ghost bubbles).
  let keySession = null;
  const emit = m => out(m.t === 'chat' || m.t === 'usage' || m.t === 'working' || m.t === 'delegates' ? { ...m, session: keySession } : m);
  // Every chat message passes the sent images layer (attachments.js): the pictures the user sent show for every agent.
  let shownCwd = null, sentSt = { used: new Set(), prevImage: false };
  const notesTail = createTail(); // chat only, an agent with its own store: the notes of its bridge (readNotes)
  let notes = [];
  const aliases = new Map(); // the text that the agent got for a skill -> the "/name args" that the user typed
  const shownText = i => (i.kind === 'user' && aliases.has(i.text?.trim()) ? { ...i, text: aliases.get(i.text.trim()) } : i);
  // The usage message carries the newest plan limits: the poll (planPoll) or the numbers of the agent, by time. [usageBase]
  // is the last message of the agent and [usageSrcAt] the time of its numbers (statusSampleAt; the live limit event; 0 when
  // unknown, so the poll wins); a new poll answer sends it again with the new limits. Only Claude Code accounts have a poll.
  let usageBase = null, usageBaseAt = 0, usageSrcAt = 0, usageOut, usageHarness = null, planSeen = 0;
  const sendPlanUsage = () => {
    const poll = usageHarness && isClaude(usageHarness) ? planPoll.get(usageHarness)
      : usageHarness && kindOf(usageHarness) === 'antigravity' ? agyPlanPoll : null;
    const usage = poll ? overlayUsage(usageBase, usageBaseAt, poll) : usageBase;
    const sig = JSON.stringify(usage);
    if (sig !== usageOut) { usageOut = sig; emit({ t: 'usage', usage }); }
  };
  const send = msg => {
    if (msg.t === 'usage') { usageBase = msg.usage; usageBaseAt = usageSrcAt; return sendPlanUsage(); }
    if (msg.t !== 'chat' || !msg.items) return emit(msg);
    if (msg.reset) sentSt = { used: new Set(), prevImage: false };
    const items = (msg.reset ? mergeByTime(msg.items, turnError ? [...notes, turnError] : notes) : msg.items).map(shownText);
    for (const [n, i] of items.entries()) if (i.kind === 'user' && !i.cid) { const cid = cidMatcher.cidOf(keySession, i.id, i.text); if (cid) items[n] = { ...i, cid }; }
    return emit({ ...msg, items: withSubagentMarks(withSentImages(items, SENT.records(), shownCwd, sentSt), usageHarness ? kindOf(usageHarness) : null) });
  };
  const tail = createTail(); // the chat file that this reader follows (transcript.js)
  let hlWorking, hlLive; // the last working state and the last live text sent for a headless window
  let hlStartError; // the last turn error sent for a headless window (count and text)
  let turnError = null; // its chat item: a reset sends it again
  let statusTranscript; // transcript_path from the status JSON: the file exists only after the first message. Undefined: no status file.
  const live = new Map(); // session -> { at, sig }: the spinner last sent from the screen
  let hmId, hmLast = 0, hmStamp = 0; // Hermes terminal: the session id on screen (undefined: none sent), its last row, the database time
  let agyReader = null; // Antigravity terminal: the reader of its transcript (it pairs results with calls, so one for each read from the start)
  // The spinner of a terminal window comes from the screen. Its text comes only from the transcript, as in a chat-only window.
  async function liveClaude(session) {
    const st = live.get(session) ?? { at: 0, sig: 'null' };
    live.set(session, st);
    if (Date.now() - st.at < 600) return;
    st.at = Date.now();
    // The spinner and the status live at the foot of the visible screen: the scrollback can hold an old one.
    const shown = await screen(session);
    const busy = screenState(shown, 'claude').busy;
    const status = busy ? { detail: retryLine(shown) } : null; // the retry line of Claude Code, if any
    if (session !== keySession) return; // the app shows another session now
    for (const msg of liveStep(st, { busy, status })) send(msg);
  }
  // The usage message is sent again only when it changed.
  const sendUsage = usage => {
    const sig = JSON.stringify(usage);
    if (usage && sig !== sentUsage) { sentUsage = sig; send({ t: 'usage', usage }); }
  };
  // A new window with the name and harness of a killed one is a new chat: its start time is part of the key.
  const windowKey = (session, harness) => `${session}.${harness}.${createdAt.get(session) || 0}.${spawns.get(session) || 0}`;
  // For the windows that have no chat to show: the shell, or no session.
  function clearChat() {
    if (key !== '-') { key = '-'; tail.file = null; send({ t: 'chat', reset: true, items: [], available: false }); send({ t: 'usage', usage: null }); }
  }
  // One function for each kind of window. They share the state above: the key, the file followed and the last usage sent.
  // Codex: the rollout of the chat. Chat only names its thread [id] (app-server writes the same rollout as the terminal), and
  // takes its usage from the stream.
  function readCodex(session, cwd, id) {
    if (id) return follow(session, codexResumeFile(id), codexItems);
    const want = codexWindowRollout(session, cwd);
    if (want) {
      const shown = codexShownUsage(codexUsage(want), cxChosen.get(session), codexOwnModels());
      if (shown.dropChosen) cxChosen.delete(session);
      if (shown.usage) cxLast.set(session, shown.usage);
      sendUsage(shown.usage);
    }
    return follow(session, want, codexItems);
  }
  // pi: the session file in both modes. The terminal gets the live text and the usage from the socket of its extension; chat only
  // gets them from the stream of the bridge (headlessState).
  function readPi(session, sf) {
    if (!headless) {
      piBridge(`${sf}.pisock`);
      sendUsage(piShownUsage(piUsage.get(`${sf}.pisock`), piCost.get(`${sf}.pisock`)));
      const pending = piLivePending.get(`${sf}.pisock`);
      const thinking = piThinkPending.get(`${sf}.pisock`);
      if (thinking != null) send({ t: 'chat', items: [{ id: 'live-think', kind: 'thinking', text: thinking }] });
      if (pending != null) send({ t: 'chat', items: [{ id: 'live', kind: 'text', text: pending }] });
    }
    const piFile = newestPiSession(`${sf}.pi`);
    return follow(session, piFile, line => { piAddCost(`${sf}.pisock`, piFile, line); return piItems(line); });
  }
  // Chat only: the state comes from the stream of the process, with no screen and no status line: the usage, the working
  // line, the turn error and the live text. [hasChat]: the chat has begun in its store.
  function headlessState(harness, st, hasChat, storeErrors) {
    const hu = headlessUsage({ ...st, modelUsage: modelWindows(st.modelUsage) });
    usageSrcAt = st.limitsAt || 0;
    if (isClaude(harness) && hu) rememberLimits(harness, hu.fiveHour, hu.sevenDay, usageSrcAt);
    // Claude Code names its model only at the first message, and the plan limits after the first request: the default
    // model and the limits of an earlier chat show until then.
    const now = Date.now() / 1000;
    sendUsage(withModelWindows(harness, !isClaude(harness) || (hu?.fiveHour && hu?.sevenDay) ? hu
      : hu ? seedLimits(hu, accountLimits(harness), now) : claudeSeedUsage(readJson(join(CONFIG_DIR(harness), 'settings.json')).model, accountLimits(harness), now)));
    const { working: w, sig: wsig } = headlessWorking(st, Date.now(), { retries: ['claude', 'codex', 'pi'].includes(kindOf(harness)) });
    if (wsig !== hlWorking) { hlWorking = wsig; send({ t: 'working', working: w }); }
    // A failed turn. Claude Code and Codex write their errors into their store ([storeErrors]), so the chat has them once it
    // has begun. The other agents keep no record of a failed turn: the error of the stream is the only answer the user gets.
    // A reset of the chat (a switch, a new file) sends it again after the items of the store (`send`).
    const errSig = st.error && `${st.errors}|${st.error}`;
    if (errSig && errSig !== hlStartError && (!hasChat || !storeErrors)) {
      hlStartError = errSig;
      turnError = { id: `turn-error-${st.errors}`, kind: 'error', text: plainError(st.error), ts: st.errorAt };
      send({ t: 'chat', items: [turnError] });
    }
    const liveSig = `${st.live.length}|${st.think.length}|${st.toolLive?.id}|${st.toolLive?.text.length}`;
    if (liveSig !== hlLive) {
      hlLive = liveSig;
      if (st.think) send({ t: 'chat', items: [{ id: 'live-think', kind: 'thinking', text: st.think }] });
      if (st.live) send({ t: 'chat', items: [{ id: 'live', kind: 'text', text: st.live }] });
      // The output of a command that runs now: the result of its tool card, marked running, until the real result comes.
      if (st.toolLive) send({ t: 'chat', items: [{ id: `${st.toolLive.id}.live`, kind: 'result', tool: st.toolLive.id, text: st.toolLive.text, running: true, images: [] }] });
    }
  }
  // The replies of a bridge to its own slash commands (/status, /model, /help): the bridge writes them, and only them, to
  // its transcript when the agent has its own store. They go into the chat by their time (mergeByTime in `send`).
  // An alias line names the text that the agent got for a skill of Claude Code, and the "/name args" that the chat shows.
  const noteItems = line => {
    if (line.includes('"mtty-alias"')) {
      try { const e = JSON.parse(line); if (e.type === 'mtty-alias') { aliases.set(String(e.text).trim(), String(e.shown)); return []; } } catch {}
    }
    return chatItems(line, images);
  };
  function readNotes(path) {
    if (path !== notesTail.file) {
      notesTail.switchTo(path);
      aliases.clear();
      notes = path ? notesTail.read(noteItems) : [];
      if (notes.length) emit({ t: 'chat', items: notes });
      return;
    }
    if (!path) return;
    const more = notesTail.read(noteItems);
    if (more.length) { notes.push(...more); emit({ t: 'chat', items: more }); }
  }
  // Claude Code in a terminal window: the status line JSON gives usage and the transcript path, the screen gives the live text.
  function readClaude(session, harness, cwd, sf) {
    let status = null;
    let hasStatus = false;
    try {
      const m = statSync(sf).mtimeMs;
      hasStatus = true;
      if (m !== statusMtime) { statusMtime = m; status = readJson(sf); }
    } catch {}
    // A status write without the path (a turn that just started) keeps the chat of the window on screen.
    if (status?.transcript_path) statusTranscript = status.transcript_path;
    // A new window has an empty status file: it has no transcript yet. The newest transcript of the folder is an old chat.
    else if (hasStatus && statusTranscript === undefined) statusTranscript = null;
    // Before its first request a window reports no plan limits (its first status line has the model only, or is empty):
    // the limits of an earlier chat of the account show, and the default model.
    if (status) usageSrcAt = status.rate_limits ? statusSampleAt(status) : 0; // seeded limits are older than a poll
    if (status?.model) {
      const u = claudeStatusUsage(status);
      rememberLimits(harness, status.rate_limits?.five_hour, status.rate_limits?.seven_day, usageSrcAt);
      send({ t: 'usage', usage: withModelWindows(harness, u.fiveHour && u.sevenDay ? u : seedLimits(u, accountLimits(harness, sf), Date.now() / 1000)) });
    } else if (status) {
      const seed = claudeSeedUsage(readJson(join(CONFIG_DIR(harness), 'settings.json')).model, accountLimits(harness, sf), Date.now() / 1000);
      if (seed) send({ t: 'usage', usage: withModelWindows(harness, seed) });
    }

    liveClaude(session);
    return follow(session, statusTranscript !== undefined
      ? (statusTranscript && existsSync(statusTranscript) ? statusTranscript : null)
      : (tail.file && existsSync(tail.file) ? tail.file : newestTranscript(cwd, CONFIG_DIR(harness))), line => chatItems(line, images), true);
  }

  // Hermes: the chat comes from ~/.hermes/state.db, the store of both modes. Chat only names its session [id]. A terminal
  // follows the session that it resumed, else the first session of its folder that started after it and that no other
  // window follows.
  function readHermes(session, cwd, id) {
    let stamp = 0;
    for (const f of [HERMES_DB, `${HERMES_DB}-wal`]) { try { stamp = Math.max(stamp, statSync(f).mtimeMs); } catch {} }
    if (hmId !== undefined && stamp === hmStamp && (!id || id === hmId)) return;
    hmStamp = stamp;
    let db;
    try {
      db = sharedDb(HERMES_DB);
      if (!id) {
        id = chatIds.get(session) || hermesTerminalSession(startOf(session) / 1000 + 5, cwd, db, otherChats(session));
        if (id) id = hermesFollow(db, id, cwd, otherChats(session));
        if (id) chatIds.set(session, id);
      }
      if (id !== hmId) {
        hmId = id; hmLast = 0;
        const r = id ? hermesItems(db, id) : { items: [], last: 0 };
        hmLast = r.last;
        send({ t: 'chat', reset: true, items: r.items.slice(-MAX_HISTORY), available: true });
      } else if (id) {
        const r = hermesItems(db, id, hmLast);
        hmLast = r.last;
        if (r.items.length) send({ t: 'chat', items: r.items });
      }
      const model = id && db.prepare('SELECT model FROM sessions WHERE id = ?').get(id)?.model;
      if (model && !headless) sendUsage({ fiveHour: null, sevenDay: null, context: null, model, modelId: model, effort: null, cache: null });
    } catch {} finally { try { db?.close(); } catch {} }
  }

  // Antigravity terminal: agy writes each conversation to brain/<id>/.system_generated/logs/transcript.jsonl. The window follows
  // the conversation that it resumed, else the one of its folder that started after it (agyTerminalConversation).
  function readAgy(session, cwd) {
    let id = chatIds.get(session);
    if (!id) { id = agyTerminalConversation(startOf(session), cwd, otherChats(session)); if (id) chatIds.set(session, id); }
    const file = id && /^[\w-]{1,80}$/.test(id) ? join(AGY_BRAIN, id, '.system_generated', 'logs', 'transcript.jsonl') : null;
    const want = file && existsSync(file) ? file : null;
    if (want && want !== tail.file) agyReader = agyTranscript(); // follow reads this file from its start
    if (!headless && agyPlanPoll.data) sendUsage({ fiveHour: null, sevenDay: null, context: null, model: null, modelId: null, effort: null, cache: null });
    return follow(session, want, line => (agyReader ? agyReader.feed(line) : []));
  }

  let headless = false; // the window that this reader shows runs chat only
  let delegatesOut = '';
  const delegateScan = {};
  // Only the delegates that the chat on screen started: a new chat in the same session shows none of the old ones.
  const checkDelegates = session => {
    const mine = delegateIdsIn(tail.file || null, delegateScan);
    const list = session ? listDelegates(session).filter(d => mine.has(d.id)).map(({ id, harness, role, model, effort, done, error, startedAt, endedAt }) => ({ id, harness, role, model, effort, done: !!done, error: error || null, startedAt, endedAt })) : [];
    const sig = JSON.stringify(list);
    if (sig !== delegatesOut) { delegatesOut = sig; emit({ t: 'delegates', list }); }
  };
  function check(session, harness, cwd) {
    keySession = session || null;
    shownCwd = cwd;
    usageHarness = harness;
    if (planSeen !== planVersion) { planSeen = planVersion; if (usageBase) sendPlanUsage(); } // a new poll answer
    if (!session || !hasChat(harness)) return clearChat();
    checkDelegates(session);
    // A session that the list does not hold (killed, or new and not listed yet) has no start time: read nothing until the
    // list names it.
    if (!createdAt.has(session)) return;
    const sf = statusFile(session, harness);
    const hl = headlessFor(sf);
    headless = !!hl;
    // The conversation part of the agent (agents.js) names the store of this mode. An agent with none has no chat to show.
    const src = partOf(kindOf(harness), 'conversation', modeOf(hl));
    if (isUnsupported(src)) return clearChat();
    // The key is the window. A switch between chat only and the terminal keeps it, and it keeps the conversation id: the
    // reader goes on in the same store, so the chat stays and nothing comes twice.
    const k = windowKey(session, harness);
    if (k !== key) {
      key = k; tail.file = undefined; statusMtime = 0; statusTranscript = undefined; sentUsage = undefined; usageSrcAt = 0; hlStartError = undefined; turnError = null; hmId = undefined; delegatesOut = '';
      live.clear(); // the new session sends its own spinner, even when the word is the same
      for (const [name, st] of ocState) if (name.startsWith(`${session}.opencode.`)) { st.sent?.delete(send); st.chat?.delete(send); }
      send({ t: 'usage', usage: null }); send({ t: 'working', working: null });
    }
    // Chat only: the conversation id that the bridge names (its init), else the one that the window started with.
    const st = hl && headlessSync(hl).parser.state;
    const id = hl ? st.sessionId || readJson(`${sf}.headless`).sessionId || null : null;
    const native = ['codex', 'opencode', 'hermes', 'pi'].includes(src);
    if (hl) headlessState(harness, st, native ? !!st.sessionId : !!(id && existsSync(bridgeTranscript(harness, cwd, id))), src === 'claude' || src === 'codex' || src === 'pi');
    readNotes(hl && native && id ? bridgeTranscript(harness, cwd, id) : null);
    if (src === 'opencode') return opencodeRead(send, session, cwd, () => key === k, id);
    if (src === 'codex') return readCodex(session, cwd, id);
    if (src === 'hermes') return readHermes(session, cwd, id);
    if (src === 'agy') return readAgy(session, cwd);
    if (src === 'pi') return readPi(session, sf);
    // 'bridge': the transcript that the bridge writes. Chat-only Claude Code: its own transcript, at the same place for both modes.
    if (src === 'bridge' || (hl && src === 'claude')) return follow(session, id && existsSync(bridgeTranscript(harness, cwd, id)) ? bridgeTranscript(harness, cwd, id) : null, line => chatItems(line, images), true);
    if (src === 'claude') return readClaude(session, harness, cwd, sf);
    return clearChat();
  }
  // After a new attach: the app dropped its chat, so the next read sends everything again.
  check.forget = () => { key = ''; };

  // Sends the new items of [want], or all of them after a change of file.
  function follow(session, want, parse, fromEnd = false) {
    // The transcript of the window is gone for a moment, or its status write lost the path: keep the chat.
    if (want === null && tail.file) return;
    if (want !== tail.file) {
      tail.switchTo(want);
      const items = tail.file ? tail.read(parse, fromEnd, MAX_HISTORY) : [];
      send({ t: 'chat', reset: true, items: items.slice(-MAX_HISTORY), available: true });
      return;
    }
    if (!tail.file) return;
    const items = tail.read(parse);
    if (!items.length) return;
    send({ t: 'chat', items });
  }

  return check;

}

// The chat feed of each session that a link shows (chatfeed.js): one reader for all links of a session.
const chatFeeds = new Map();
function chatFeedJoin(session, reply, state) {
  let f = chatFeeds.get(session);
  if (!f) {
    const images = new Map(); // the image blocks of the transcript of this feed, by id
    f = { ...createFeed(out => reader(out, images)), images };
    chatFeeds.set(session, f);
  }
  f.join(reply, state);
  return f;
}
function chatFeedLeave(session, reply) {
  const f = chatFeeds.get(session);
  if (f?.leave(reply)) chatFeeds.delete(session);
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
  ['exit', 'Quit Claude Code'], ['quit', 'Quit Claude Code'], ['fast', 'Turn fast mode on or off'], ['plan', 'Enter plan mode'],
  ['theme', 'Change the theme'], ['diff', 'Show the changes of this session'], ['copy', 'Copy the last reply'],
  ['branch', 'Branch the conversation'], ['btw', 'Ask a side question'], ['rename', 'Rename the conversation'],
  ['recap', 'Recap the conversation'], ['tasks', 'Show the background tasks'], ['skills', 'List the skills'],
  ['plugin', 'Manage plugins'], ['output-style', 'Change the output style'], ['color', 'Set the prompt bar color'],
  ['ide', 'Connect to an IDE'], ['terminal-setup', 'Set up the terminal keys'], ['feedback', 'Send feedback'],
  ['upgrade', 'Upgrade the plan'], ['security-review', 'Review the changes for security problems'],
  ['ultrareview', 'Review the branch in the cloud'], ['remote-control', 'Control this session from another device'],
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
  ['login', 'Sign in'], ['logout', 'Sign out'], ['quit', 'Quit Oh My Pi'],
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
// A chat-only Codex or OpenCode window: the commands of its bridge, then the skills and commands that the bridge read from the agent
// (the init message of the stream names them: strings, or { name, description }).
function bridgeCommands(own, fromAgent) {
  const out = [...own], seen = new Set(own.map(c => c.name));
  for (const c of fromAgent || []) {
    const name = typeof c === 'string' ? c : c?.name;
    if (!name || seen.has(name)) continue;
    seen.add(name);
    out.push({ name, description: typeof c === 'string' ? '' : String(c.description || '').replace(/\s+/g, ' ').slice(0, 160) });
  }
  return out;
}
const BUILTIN_NAMES = new Set(BUILTIN.map(c => c.name));
const commands = (cwd, harness, headless = false, fromAgent = null) => adapterOf(harness).slash(cwd, harness, headless, fromAgent);
// The slash commands of a Claude Code window: the probe, the skills and the command files.
function claudeSlashCommands(cwd, harness) {
  const configDir = CONFIG_DIR(harness);
  const key = `${configDir}\n${cwd || ''}`;
  probeClaudeCommands(key, configDir, cwd);
  // The names come from Claude Code itself (a probe, cached). The descriptions come from our list and the skill files.
  const known = new Map(BUILTIN.map(c => [c.name, c.description]));
  const dirs = [configDir, join(HOME, '.claude'), ...(cwd ? [join(cwd, '.claude')] : [])];
  for (const d of dirs) {
    for (const name of safeList(join(d, 'skills'))) {
      const f = join(d, 'skills', name, 'SKILL.md');
      if (existsSync(f)) known.set(name, described(f));
    }
    for (const f of safeList(join(d, 'commands')).filter(f => f.endsWith('.md'))) known.set(f.slice(0, -3), described(join(d, 'commands', f)));
  }
  // The probe is cached for 12 h: a skill or a command file added since then is not in it. The files on disk join the probed names.
  const probed = claudeCommandCache.get(key)?.names;
  const names = probed ? [...new Set([...probed, ...[...known.keys()].filter(n => !BUILTIN_NAMES.has(n))])] : [...known.keys()];
  return names.map(name => ({ name, description: known.get(name) || '' }));
}

// One adapter for each kind of agent (harness.js says which kinds exist). A call site asks the adapter, not the harness name:
// command(harness, options) is the shell command of the window, models(harness) the model list of the app,
// slash(cwd, harness, headless, fromAgent) the slash hints. A new agent adds one entry here.
const NO_MODELS = { list: [], efforts: [], ready: true };
const piAdapter = {
  command: (h, { model, effort, resume, headless }) => (headless ? piHeadlessCommand(model, effort, !!resume) : model || resume ? piCommand(model, effort, !!resume) : HARNESS[h]),
  models: async () => {
    const list = piInstalled() ? await piModels() : [];
    return { list, efforts: PI_EFFORTS, ready: list.length > 0, info: 'Set a key for a provider in Settings, section Pi providers.' };
  },
  slash: (cwd, h, headless, fromAgent) => (headless ? bridgeCommands([], fromAgent) : PI_COMMANDS),
};
// pi: the same bridge and commands as Oh My Pi; the model list comes from `pi --list-models` (a table).
const pimonoInstalled = () => existsSync(join(HOME, '.local', 'bin', 'pi'));
const pimonoAdapter = {
  command: (h, { model, effort, resume, headless }) => (headless ? piHeadlessCommand(model, effort, !!resume, PIMONO_SH) : model || resume ? piCommand(model, effort, !!resume, PIMONO_SH) : HARNESS[h]),
  models: async () => {
    const list = pimonoInstalled() ? await pimonoModels() : [];
    return { list, efforts: PI_EFFORTS, ready: list.length > 0, info: 'pi uses the keys of Settings, section Pi providers.' };
  },
  slash: (cwd, h, headless, fromAgent) => (headless ? bridgeCommands([], fromAgent) : PI_COMMANDS),
};
const claudeAdapter = {
  command: claudeHarnessCommand,
  models: async h => ({ list: claudeModels(h), efforts: EFFORTS, ready: claudeSignedIn(h) }),
  slash: claudeSlashCommands,
};
function acpAdapter(harness, name, info) {
  return {
    command: (h, { resume, headless, model, mode, effort, replay }) => {
      if (headless) return acpHeadlessCommand(harness, model, mode, resume, effort, replay);
      if (harness === 'hermes') return hermesTerminalCommand(model, resume);
      if (harness === 'antigravity') return agyTerminalCommand(HARNESS[h], { resume, model, mode, effort });
      if (resume) throw new Error(`${name} resumes a chat only in chat only mode`);
      return HARNESS[h];
    },
    models: async () => {
      const list = (() => { try { return JSON.parse(readFileSync(ACP_CHAT[harness].models, 'utf8')); } catch { return []; } })();
      // The bridge writes the thinking levels of each model (ACP thought_level); empty array means fixed effort (Orchestrator).
      return list.length ? { list: list.map(m => ({ id: m.id, ...acpModelLabel(m.name || m.id, name), usable: true, ...(Array.isArray(m.efforts) && { efforts: m.efforts }) })), efforts: list.find(m => Array.isArray(m.efforts) && m.efforts.length)?.efforts || [], ready: true, info } : NO_MODELS;
    },
    slash: (cwd, h, headless, fromAgent) => (headless ? bridgeCommands(AGY_SLASH, fromAgent) : []),
  };
}
const ADAPTERS = {
  shell: {
    // A shell command from harness.json stays as the user wrote it.
    command: (h, { shell }) => (HARNESS[h] === 'shell' ? userShell(shell) : HARNESS[h]),
    models: async () => NO_MODELS,
    slash: () => [],
    },
  opencode: {
    command: (h, { model, effort, resume, headless, mode }) => (headless ? opencodeHeadlessCommand(model, effort, resume, mode) : opencodeCommand(model, effort, resume)),
    models: opencodeModelList,
    slash: (cwd, h, headless, fromAgent) => (headless ? bridgeCommands(OPENCODE_SLASH, fromAgent) : OPENCODE_COMMANDS),
  },
  codex: {
    command: (h, { mode, model, effort, resume, headless }) => (headless ? codexHeadlessCommand(model, effort, mode, resume) : codexCommand(model, effort, mode, resume)),
    models: async () => ({ list: codexOwnModels(), efforts: CODEX_EFFORTS, ready: true, info: 'Codex models need your Codex sign-in.' }),
    slash: (cwd, h, headless, fromAgent) => (headless ? bridgeCommands(CODEX_SLASH, fromAgent) : []),
  },
  // Antigravity and Hermes: chat only runs them over ACP (acp-bridge.mjs). It resumes a chat (session/load) and has a model list
  // (from the last start). The terminal mode has neither.
  hermes: acpAdapter('hermes', 'Hermes', 'The models of your last Hermes chat. Hermes sets its provider in `hermes model`.'),
  antigravity: acpAdapter('antigravity', 'Antigravity', 'The models of your last Antigravity chat. Orchestrator uses the Planner and Executor in Settings.'),
  deepseek: acpAdapter('deepseek', 'DeepSeek', 'The models of your last DeepSeek chat. Set providers in ~/.dsh/cordis.patch.yml.'),
  cursor: acpAdapter('cursor', 'Cursor', 'The models of your last Cursor chat. Cursor needs a Cursor sign-in: run cursor-agent login in a Cursor terminal.'),
  grok: acpAdapter('grok', 'Grok', 'The models of your last Grok chat. Grok needs a sign-in: run grok in a Grok terminal once.'),
  // harness.json can point `openrouter` or `local` at any command: the command decides, as for a Claude Code account.
  openrouter: {
    command: (h, opts) => (isClaude(h) ? claudeHarnessCommand(h, opts) : ADAPTERS.custom.command(h, opts)),
    models: async () => ({ list: orReady() ? await orModels() : [], efforts: EFFORTS, ready: orReady(), info: 'Free OpenRouter models that can call tools. Set the OpenRouter key in Settings.' }),
    slash: (cwd, h) => (isPi(h) ? PI_COMMANDS : claudeSlashCommands(cwd, h)),
  },
  pi: piAdapter,
  pimono: pimonoAdapter,
  local: {
    command: (h, opts) => {
      // Chat only: the llama.cpp server starts as for the terminal, then the pi bridge runs on its model.
      if (opts.headless && !isClaude(h)) {
        const model = opts.model || 'lfm3';
        if (!LOCAL_MODELS[model]) throw new Error(`unknown local model: ${model}`);
        return `sh ${join(CONF, 'local-lfm.sh')} ${model} && ${piHeadlessCommand(`local-${model}/${model}`, 'off', !!opts.resume, localSh())}`;
      }
      if (opts.model) { if (opts.resume && !isClaude(h)) throw new Error('This harness cannot resume a chat yet'); return localCommand(opts.model); }
      return isClaude(h) ? claudeHarnessCommand(h, opts) : ADAPTERS.custom.command(h, opts);
    },
    models: async () => ({ list: readyModels().map(([id, m]) => ({ id, name: m.name })), efforts: PI_EFFORTS, ready: readyModels().length > 0 }),
    slash: (cwd, h) => (isPi(h) ? PI_COMMANDS : claudeSlashCommands(cwd, h)),
  },
  // A harness from harness.json that is none of the above: it runs as the user wrote it and cannot resume.
  custom: {
    command: (h, { resume }) => { if (resume) throw new Error('This harness cannot resume a chat yet'); return HARNESS[h]; },
    models: async () => NO_MODELS,
    slash: () => [],
  },
};
/** The adapter of a harness: by name for the known ones, then by command (Claude Code accounts, an Oh My Pi command). */
function adapterOf(harness) {
  if (Object.hasOwn(ADAPTERS, harness)) return ADAPTERS[harness];
  if (isClaude(harness)) return claudeAdapter;
  if (isPi(harness)) return { ...ADAPTERS.custom, slash: piAdapter.slash }; // an Oh My Pi command under another name
  return ADAPTERS.custom;
}

// Claude Code names its own slash commands (built-ins, skills, plugins) in the first message of `claude -p --output-format stream-json`.
// The probe stops the process at that message. A cache file keeps the names between runs; a probe runs when they are older than 12 h.
const COMMANDS_FILE = join(CONF, 'claude-commands.json');
const claudeCommandCache = new Map(Object.entries(readJson(COMMANDS_FILE)));
const probing = new Set();
// The probes save no session (--no-session-persistence).
function probeClaudeCommands(key, configDir, cwd) {
  const hit = claudeCommandCache.get(key);
  if (probing.size || (hit && Date.now() - hit.at < 12 * 3600_000)) return;
  probing.add(key);
  const child = spawn('claude', ['-p', 'x', '--output-format', 'stream-json', '--verbose', '--no-session-persistence'], {
    cwd: cwd && existsSync(cwd) ? cwd : HOME, env: { ...process.env, CLAUDE_CONFIG_DIR: configDir, IS_SANDBOX: '1' }, stdio: ['ignore', 'pipe', 'ignore'],
  });
  let buf = '', done = false;
  const finish = names => {
    if (done) return;
    done = true; probing.delete(key); clearTimeout(timer); child.kill();
    if (!names?.length) return;
    claudeCommandCache.set(key, { at: Date.now(), names });
    try { writeAtomic(COMMANDS_FILE, JSON.stringify(Object.fromEntries(claudeCommandCache))); } catch {}
  };
  const timer = setTimeout(() => finish(null), 90_000);
  child.on('error', () => finish(null));
  child.on('close', () => finish(null));
  child.stdout.on('data', d => {
    buf += d;
    const lines = buf.split('\n');
    buf = lines.pop();
    for (const line of lines) {
      try { const e = JSON.parse(line); if (e.subtype === 'init' && Array.isArray(e.slash_commands)) return finish(e.slash_commands); } catch {}
    }
  });
}

// The weekly windows of one model (Fable) come only from the usage request of Claude Code (`get_usage`), not from the
// status line or the stream. A short `claude -p` answers it with the account's own login: mttyd reads no token.
// One probe for each config folder, at most every 5 min, while a Claude session shows.
const scopedLimits = new Map(); // config folder -> { at, windows: [{ label, used_percentage, resets_at }] }
function probeClaudeUsage(configDir) {
  const hit = scopedLimits.get(configDir);
  if (hit && (hit.busy || Date.now() - hit.at < 5 * 60_000)) return;
  scopedLimits.set(configDir, { ...hit, at: hit?.at || 0, windows: hit?.windows || [], busy: true });
  const child = spawn('claude', ['-p', '--input-format', 'stream-json', '--output-format', 'stream-json', '--verbose', '--no-session-persistence'], {
    cwd: HOME, env: { ...process.env, CLAUDE_CONFIG_DIR: configDir, IS_SANDBOX: '1' }, stdio: ['pipe', 'pipe', 'ignore'],
  });
  let buf = '', done = false;
  const finish = windows => {
    if (done) return;
    done = true; clearTimeout(timer); child.kill();
    const old = scopedLimits.get(configDir);
    scopedLimits.set(configDir, { at: Date.now(), windows: windows || old?.windows || [], busy: false });
  };
  const timer = setTimeout(() => finish(null), 60_000);
  child.on('error', () => finish(null));
  child.on('close', () => finish(null));
  child.stdin.on('error', () => {});
  child.stdin.write(JSON.stringify(controlRequest('usage', { subtype: 'get_usage' })) + '\n');
  child.stdout.on('data', d => {
    buf += d;
    const lines = buf.split('\n');
    buf = lines.pop();
    for (const line of lines) {
      try { const e = JSON.parse(line); if (e.type === 'control_response' && e.response?.request_id === 'usage') return finish(scopedWindows(e.response.response?.rate_limits)); } catch {}
    }
  });
}
/** [usage] of a Claude Code session plus the model windows of its account. Starts a probe when they are old. */
function withModelWindows(harness, usage) {
  if (!usage || !isClaude(harness)) return usage;
  const dir = CONFIG_DIR(harness);
  probeClaudeUsage(dir);
  const add = (scopedLimits.get(dir)?.windows || []).filter(w => !(usage.windows || []).some(o => o.label === w.label));
  return add.length ? { ...usage, windows: [...(usage.windows || []), ...add] } : usage;
}

function safeList(dir) {
  try { return readdirSync(dir); } catch { return []; }
}

const sessionPath = async s => (await tmux('display', '-p', '-t', s, '#{session_path}')).trim();

const MAX_IMAGE = 15 * 1024 * 1024;

// An image from the transcript ("tx:<id>"), or an image file named in a reply, relative to the session folder.
async function image(src, images, session) {
  if (src?.startsWith('tx:')) {
    const img = images.get(src.slice(3));
    if (!img) throw new Error('image no longer in memory');
    return img;
  }
  const mime = IMAGE_MIME[(src || '').split('.').pop().toLowerCase()];
  if (!mime) throw new Error('not an image file');
  const file = await filePath(src, session);
  const stat = statSync(file);
  if (!stat.isFile()) throw new Error('not an image file'); // a pipe would block the read
  if (stat.size > MAX_IMAGE) throw new Error('image larger than 15 MB');
  return { mime, data: readFileSync(file).toString('base64') };
}

// Picks option `index` of the choice on the screen: arrow keys from the selected option, then Enter.
async function answer(session, index, answers, typed) {
  const window = (await tmux('display-message', '-p', '-t', session, '#{window_name}')).trim();
  const text = await screen(session);
  const perm = isClaude(window) || (headlessCapable(window) && headlessFor(statusFile(session, window))) ? pendingPermission(statusFile(session, window), text) : null;
  if (perm?.headless) {
    let out;
    if (perm.tool === 'AskUserQuestion') {
      out = answers && typeof answers === 'object' ? { behavior: 'allow', updatedInput: { ...perm.input, answers } } : { behavior: 'deny', message: 'The user closed the questions without an answer' };
    } else {
      const choice = perm.choices[index];
      if (!choice) throw new Error('no such option');
      out = choice.answer.behavior === 'allow' ? { ...choice.answer, updatedInput: perm.input } : choice.answer;
    }
    perm.headless.parser.state.pending.delete(perm.requestId);
    return await headlessWrite(perm.headless, permissionAnswer(perm.requestId, out));
  }
  if (perm?.tool === 'AskUserQuestion') {
    const out = answers && typeof answers === 'object'
      ? { behavior: 'allow', updatedInput: { ...perm.input, answers } }
      : { behavior: 'deny', message: 'The user closed the questions without an answer' };
    return writeAtomic(`${perm.base}.answer`, JSON.stringify(out));
  }
  if (perm) {
    const choice = perm.choices[index];
    if (!choice) throw new Error('no such option');
    return writeAtomic(`${perm.base}.answer`, JSON.stringify(choice.answer));
  }
  const prompt = parsePrompt(text) || opencodeNews(text);
  if (!prompt) throw new Error('no question on the screen');
  if (prompt.escape) return tmux('send-keys', '-t', session, 'Escape');
  if (!(index >= 0 && index < prompt.options.length)) throw new Error('no such option');
  const moves = index - prompt.selected;
  for (let i = 0; i < Math.abs(moves); i++) await tmux('send-keys', '-t', session, moves > 0 ? 'Down' : 'Up');
  // A "Type something" option takes the text in its own row.
  if (typeof typed === 'string' && typed) await tmux('send-keys', '-t', session, '-l', typed);
  await tmux('send-keys', '-t', session, 'Enter');
}

// Presses Shift+Tab until the screen shows the wanted permission mode. The cycle has at most 5 modes.
async function setMode(session, mode) {
  if (!PERMISSION_MODES.includes(mode)) throw new Error(`unknown permission mode: ${mode}`);
  const hl = await headlessOf(session);
  if (hl) {
    const sdk = mode === 'manual' ? 'default' : mode;
    await headlessWrite(hl, controlRequest(`mode-${Date.now()}`, { subtype: 'set_permission_mode', mode: sdk }));
    hl.parser.state.permissionMode = sdk;
    return;
  }
  for (let i = 0; i < 6; i++) {
    if (screenState(await screen(session)).mode === mode) return;
    await tmux('send-keys', '-t', session, 'BTab');
    await new Promise(r => setTimeout(r, 300));
  }
  throw new Error(mode === 'bypassPermissions'
    ? 'Bypass permissions is not in the cycle. Turn on "Allow bypass permissions" in Settings, then start a new window.'
    : `The session has no ${mode} mode`);
}

// session name -> polls in a row with no such session. newSession clears the count of its name.
const missingPolls = new Map();
// Drops all that mttyd keeps for the session [name]: a new session with this name is a new instance and starts empty.
// A session that is killed and started again must not get the queue, the chosen model or the last prompt of the old one.
function forgetSession(name) {
  mcpStates.delete(name);
  missingPolls.delete(name);
  sessionStores.forget(name); cidMatcher.forget(name);
  restoredQueues.delete(name);
  saveQueues();
  busyHold.forget(name);
  for (const sf of [...headlessRuns.keys()]) if (basename(sf).startsWith(`${name}.`)) dropHeadless(sf);
}

// Alerts for the app notifications: a session that finished its work, or one that waits for an answer.
// "Finished" comes from the Stop hook, which adds a line to `<status file>.events`.
// The open sessions in a file (opensessions.js): the next start of mttyd after the end of the whole app opens them again.
const OPEN_FILE = join(CONF, 'open-sessions.json');
let openReady = false; // false until the start has opened the saved sessions: an empty first list must not clear the file
let openSig = '', openAt = 0;
async function saveOpenSessions(all) {
  const sig = all.map(s => `${s.name}:${s.window}:${s.chat}:${s.headless}`).sort().join(',');
  if (!openReady || (sig === openSig && Date.now() - openAt < 60_000)) return;
  openSig = sig; openAt = Date.now();
  const entries = [];
  for (const s of all) {
    if (s.external) continue; // a chat of another process is not ours to start
    const hl = s.headless ? headlessFor(statusFile(s.name, s.window)) : null;
    const st = hl ? headlessSync(hl).parser.state : null;
    let id = s.chat;
    if (!id && !hl && s.window !== 'shell') id = (await terminalConversation(s.name, s.window, kindOf(s.window), s.path, statusFile(s.name, s.window)).catch(() => ({}))).id;
    entries.push(entryOf(s, id, st ? { ...(st.model ? { model: st.model } : {}), ...(st.effort ? { effort: st.effort } : {}) } : {}));
  }
  saveOpen(OPEN_FILE, entries);
}
function forgetOpen(name) {
  const saved = readOpen(OPEN_FILE);
  if (!saved.some(e => e.name === name)) return;
  openSig = '';
  try { saveOpen(OPEN_FILE, saved.filter(e => e.name !== name)); } catch (e) { logError('open sessions save', e); }
}
async function restoreOpenSessions() {
  try {
    for (const e of toRestore(readOpen(OPEN_FILE), await sessions())) {
      // A harness that was removed since: the entry goes, with no error.
      if (!Object.hasOwn(HARNESS, e.harness) || !HARNESS[e.harness]) { forgetOpen(e.name); continue; }
      await newSession({ name: e.name, cwd: e.cwd, harness: e.harness, headless: e.headless, resume: e.resume, mode: e.mode, bypass: e.mode === 'bypassPermissions', model: e.model, effort: e.effort })
        .catch(err => logError(`reopen ${e.name}`, err));
    }
  } finally { openReady = true; }
  // The saved state of a session that ended while mttyd was down goes.
  const list = await sessions().catch(() => null);
  const live = new Set(list?.map(s => s.name) || []);
  if (list) for (const m of [firstMessages, lastSent, limitWaits, cxChosen, ocChosen]) for (const k of [...m.keys()]) if (!live.has(String(k).split('.')[0])) m.delete(k);
}

let wakeSentAt = 0;
let wakeBusy = true; // an agent of some session works (watchSessions); true until the first look
// The watcher looks at the sessions each WATCH_FAST while an agent works and for WATCH_AWAKE after an action (a message, a key in
// a terminal, a session that starts or ends, a hook file). Else it looks each WATCH_SLOW: an idle phone spawns and reads less.
// No done alert waits for the slow look: an agent works when a turn ends, and a hook file (Stop, a permission) pokes it.
const WATCH_FAST = 1500, WATCH_SLOW = 15_000, WATCH_AWAKE = 30_000;
let watchActiveAt = Date.now(), watchNext = null, watchPass = null;
/** An action came: the watcher looks fast again, from its next look. */
function watchActive() {
  watchActiveAt = Date.now();
  if (watchNext && watchNext.slow) { clearTimeout(watchNext.t); watchNext = { t: setTimeout(() => watchPass?.(), WATCH_FAST), slow: false }; }
}
const lastSeen = new Map(); // session name -> { events, prompt, busy, turns }: what the watcher saw at its last look
/** The events of a window so far are old: a Stop hook of the process that ended must not give a done alert (a switch of interface). */
function baselineEvents(session, win) {
  let events = 0;
  try { events = statSync(statusFile(session, win) + '.events').size; } catch {}
  const was = lastSeen.get(session);
  if (was) lastSeen.set(session, { ...was, events });
}
function watchSessions() {
  const missing = missingPolls;
  const last = lastSeen;
  let shape = null;
  let lastCount = 0; // the sessions of the last pass: a drop to 0 cleans /tmp
  // The first look runs at once: a session that starts before the first timer tick is a change too.
  sessions().then(all => { if (shape === null) shape = all.map(s => `${s.name}:${s.window}`).sort().join(','); }, () => {});
  // One look at a time: a poke during a look runs one more look after it.
  let running = false, again = false;
  watchPass = async () => {
    if (running) { again = true; return; }
    running = true;
    clearTimeout(watchNext?.t);
    let busy = true;
    try { busy = await look(); } catch (e) { logError('session watcher', e); }
    running = false;
    if (again) { again = false; return watchPass(); }
    const slow = !busy && Date.now() - watchActiveAt > WATCH_AWAKE;
    watchNext = { t: setTimeout(() => watchPass(), slow ? WATCH_SLOW : WATCH_FAST), slow };
  };
  pokes.add(() => watchPass());
  watchNext = { t: setTimeout(() => watchPass(), WATCH_FAST), slow: false };
  // Returns true while an agent of some session works.
  async function look() {
    const all = await sessions();
    // A session that another client started or ended (an agent, another device) must reach every open app.
    const now = all.map(s => `${s.name}:${s.window}`).sort().join(',');
    if (shape !== null && now !== shape && clients.size) for (const reply of clients) reply({ t: 'sessions', list: all, harness: harnessList() });
    shape = now;
    // The app holds its wake lock only while an agent works (wake): an idle phone can sleep.
    // The last session closed: /tmp is cleaned of what is an hour old (tmpclean.js).
    if (lastCount > 0 && all.length === 0) tmpClean(TMP_AGE_CLOSED, 'closed');
    lastCount = all.length;
    const busy = all.some(x => x.busy);
    // Sent again each minute: the app sets it to true by itself for a schedule alarm.
    if (busy !== wakeBusy || Date.now() - wakeSentAt > 60_000) { wakeBusy = busy; wakeSentAt = Date.now(); for (const reply of clients) reply({ t: 'wake', busy }); }
    saveOpenSessions(all).catch(e => logError('open sessions save', e));
    // A session that is gone for 3 polls in a row has ended: forget its state. This holds when the last session ended too.
    const names = new Set(all.map(s => s.name));
    // A queue from the file for a chat that no longer exists has nowhere to go.
    for (const name of [...restoredQueues]) if (!names.has(name)) { restoredQueues.delete(name); queues.delete(name); saveQueues(); }
    for (const name of [...last.keys()]) {
      if (names.has(name)) { missing.delete(name); continue; }
      const n = (missing.get(name) || 0) + 1;
      if (n < 3) { missing.set(name, n); continue; }
      missing.delete(name); last.delete(name); forgetSession(name);
    }
    for (const s of all) {
      try { rememberTitle(s); } catch {}
      const was = last.get(s.name) || { events: -1, prompt: '', busy: false, turns: -1 };
      let events = 0;
      try { events = statSync(statusFile(s.name, s.window) + '.events').size; } catch {}
      const prompt = s.prompt ? JSON.stringify([s.prompt.question, s.prompt.options]) : '';
      // Chat only of an agent with no Stop hook (all but Claude Code): the stream counts the turns that ended. A count sees a turn
      // that is shorter than a poll. A new run starts the count again at 0.
      const run = s.headless && !isClaude(s.window) ? headlessFor(statusFile(s.name, s.window)) : null;
      const parsed = run ? headlessSync(run).parser.state : null;
      // A pi terminal counts its turns from the socket of its extension (agent_end).
      const piTurn = !s.headless && isPi(s.window) ? piTurns.get(`${statusFile(s.name, s.window)}.pisock`) || { n: 0, reply: '' } : null;
      const turns = parsed ? parsed.turns : piTurn ? piTurn.n : -1;
      const streamDone = (!!parsed || !!piTurn) && was.turns >= 0 && turns > 0 && turns !== was.turns && !s.prompt;
      // The Codex terminal has no Stop hook: its screen going from busy to idle is the end of a turn.
      const codexTurnEnd = s.window === 'codex' && !s.headless && was.busy && !s.busy && !s.prompt;
      if ((was.events >= 0 && events > was.events && !s.prompt) || codexTurnEnd || streamDone) {
        // The reply goes with the alert: the shade shows it, not only "Done".
        const transcript = isClaude(s.window) ? readJson(statusFile(s.name, s.window)).transcript_path || (s.chat && bridgeTranscript(s.window, s.path, s.chat)) : null;
        const text = parsed ? parsed.reply : piTurn ? piTurn.reply : transcript ? claudeLastReply(transcript) : codexTurnEnd && s.chat ? codexLastReply(codexResumeFile(s.chat)) : null;
        const reply = text && text.length > 300 ? `${text.slice(0, 297)}...` : text;
        lastReplies.set(s.name, { text: reply || '', at: Date.now() });
        // A turn that a finished subagent or background task started is no answer to the user: no done alert.
        if (!(transcript && claudeTurnOrigin(transcript) === 'task-notification')) alert({ session: s.name, kind: 'done', title: s.title.replace(/^[^\p{L}\p{N}]+\s*/u, ''), text: `${s.window} finished in ${basename(s.path)}`, ...(reply ? { reply } : {}) });
      }
      if (prompt && prompt !== was.prompt) {
        alert({ session: s.name, kind: 'waiting', title: s.prompt.question || 'Needs your answer', text: `${s.window} waits in ${basename(s.path)}` });
      }
      // The messages that the user sent during a turn go in when the agent is idle (drainDue): at the end of the turn, and at any
      // later look if one is still there (a short turn, or a turn that ended with a question, left it).
      if (restoredQueues.has(s.name) && s.ready && !s.busy && !s.prompt) restoredQueues.delete(s.name);
      if (drainDue({ q: queues.get(s.name), s, was, sentAt: drainSentAt.get(s.name) || 0 })) drainQueue(s.name).catch(() => {});
      claudeQueueCheck(s.name).catch(() => {});
      last.set(s.name, { events, prompt, busy: s.busy, turns });
    }
    return busy;
  }
}

// Plan limits come only from the status line of Claude Code (rate_limits). mttyd reads no login file of an agent.
// The companies of the agents do not allow other software to use their logins.

// An alert with no app link (the app starts, or Android stopped it) waits here, and the next link gets it. At most 20, at most 10 minutes old; a session keeps its newest.
const missedAlerts = [];
function alert(a) {
  if (!clients.size) {
    const i = missedAlerts.findIndex(x => x.a.session === a.session);
    if (i >= 0) missedAlerts.splice(i, 1);
    missedAlerts.push({ at: Date.now(), a });
    if (missedAlerts.length > 20) missedAlerts.shift();
    return;
  }
  for (const reply of clients) reply({ t: 'alert', ...a });
}
function replayAlerts(reply) {
  const fresh = missedAlerts.splice(0).filter(x => Date.now() - x.at < 10 * 60 * 1000);
  for (const x of fresh) reply({ t: 'alert', ...x.a });
}

function run(cmd, args, opts = {}) {
  return new Promise((resolve, reject) => {
    execFile(cmd, args, { maxBuffer: 8 * 1024 * 1024, ...opts }, (err, out, errOut) =>
      err ? reject(new Error(errOut.trim() || err.message)) : resolve(out));
  });
}

// Storage (the size of folders, build caches, deletes): storage.js.
const { storageScan, storageCaches, storageDelete, storageProjects, storageSafe, storageClean, pathBytes } = createStorage({ home: HOME, conf: CONF, fast, run });

// The Tools page: the version, the newest version, the sign-in state and the size of each installed agent and module. One answer
// for each item (`tools-info`), so the rows of the page fill in as they come. The answers stay 10 minutes; `fresh` asks again.
const TOOL_BIN = { claude: 'claude', pi: 'omp', pimono: 'pi', opencode: 'opencode', codex: 'codex', hermes: 'hermes', cursor: 'cursor-agent', grok: 'grok', deepseek: 'dsh', antigravity: 'agy' };
const TOOL_NPM = { codex: '@openai/codex', pimono: PI_PKG, grok: '@xai-official/grok', deepseek: '@deepseek-ai/dsh@latest' };
const TOOL_PATHS = {
  claude: ['.local/share/claude'], opencode: ['.opencode'], hermes: ['.hermes/hermes-agent'], cursor: ['.local/share/cursor-agent'], grok: ['.grok'], pi: ['.local/bin/omp'],
  codex: [join(NPM_ROOT, '@openai/codex')], pimono: [join(NPM_ROOT, PI_PKG)], deepseek: [join(NPM_ROOT, '@deepseek-ai/dsh')], antigravity: ['.local/bin/agy', '.gemini/antigravity-cli'],
};
// A sign-in that a file shows: only that the file exists, never its content. null: mttyd cannot tell.
const toolSignedIn = id => {
  if (id === 'claude') return claudeSignedIn('claude');
  if (id === 'deepseek') return agentKeySet('deepseek');
  if (id === 'codex') return existsSync(join(HOME, '.codex', 'auth.json'));
  if (id === 'opencode') return existsSync(join(HOME, '.local', 'share', 'opencode', 'auth.json'));
  if (id === 'antigravity') return agySignedIn();
  return null;
};
const toolMemo = new Map(); // id -> { at, info }
async function toolAgentInfo(id, fresh) {
  const hit = toolMemo.get(id);
  if (hit && !fresh && Date.now() - hit.at < 600_000) return hit.info;
  const bin = TOOL_BIN[id];
  const shell = cmd => capture('timeout', ['30', 'sh', '-c', `PATH="$HOME/.local/bin:$HOME/.opencode/bin:${NODE_DIR}/node/bin:$PATH"; ${cmd}`]);
  const [ver, newest, bytes] = await Promise.all([
    bin ? shell(`${bin} --version 2>&1 | head -1`) : { text: '' },
    TOOL_NPM[id] ? shell(`npm view ${TOOL_NPM[id]} version 2>/dev/null | tail -1`) : { text: '' },
    Promise.all((TOOL_PATHS[id] || []).map(p => pathBytes(p.startsWith('/') ? p : join(HOME, p), false))).then(l => l.reduce((a, b) => a + b, 0)),
  ]);
  const version = firstVersion(ver.text);
  const latest = firstVersion(newest.text);
  const info = { kind: 'agent', id, version, latest, update: isNewer(latest, version), signedIn: toolSignedIn(id), bytes };
  toolMemo.set(id, { at: Date.now(), info });
  return info;
}
// The modules (Settings, Developer tools): their size on disk, and the version of the Android build tools.
async function toolModuleInfo(id) {
  const paths = { 'android-builds': [join(HOME, 'android-sdk'), '/usr/lib/jvm/java-21-openjdk-arm64'], agentadb: [join(HOME, '.local', 'share', 'agentADB')] }[id] || [];
  const bytes = (await Promise.all(paths.filter(existsSync).map(p => pathBytes(p, false)))).reduce((a, b) => a + b, 0);
  let version = null;
  if (id === 'android-builds') { try { version = readdirSync(join(HOME, 'android-sdk', 'build-tools')).sort().pop() || null; } catch {} }
  return { kind: 'module', id, version, latest: null, update: false, signedIn: null, bytes };
}

// A model server runs only while a window uses it. Two empty checks in a row stop it: the server starts before its window does.
const idleLocal = new Map();
// The command lines of all processes, from one read of /proc. A pgrep for each local model every 15 s spawned a process
// that scanned /proc each time: the biggest part of the CPU time of an idle mttyd.
function procLines() {
  const out = [];
  for (const pid of safeList('/proc')) {
    if (!/^\d+$/.test(pid) || Number(pid) === process.pid) continue;
    try { out.push(readFileSync(`/proc/${pid}/cmdline`, 'utf8').split('\0').join(' ')); } catch {}
  }
  return out;
}
async function reapLocal(force, lines = procLines()) {
  const alive = pattern => lines.some(l => l.includes(pattern));
  for (const [id] of LOCAL_ENTRIES) {
    if (!alive(`--alias ${id} `)) { idleLocal.delete(id); continue; }
    if (alive(`--provider local-${id} `)) { idleLocal.delete(id); continue; }
    if (force || idleLocal.get(id)) { idleLocal.delete(id); run('pkill', ['-f', '--', `--alias ${id} `]).catch(() => {}); } else idleLocal.set(id, true);
  }
}
// OpenCode starts a background service of its own. It stops when no window runs OpenCode.
async function reapOpenCode(force, all = procLines()) {
  const lines = all.filter(l => l.includes('opencode'));
  if (!lines.length) { idleLocal.delete('opencode'); return; }
  if (!lines.some(l => /opencode serve --service/.test(l))) return idleLocal.delete('opencode');
  if (lines.some(l => !/opencode serve --service/.test(l))) return idleLocal.delete('opencode');
  if (force || idleLocal.get('opencode')) { idleLocal.delete('opencode'); run('opencode', ['service', 'stop'], { env: ocEnv() }).catch(() => {}); } else idleLocal.set('opencode', true);
}
const reapAll = force => { const lines = procLines(); return Promise.all([reapLocal(force, lines), reapOpenCode(force, lines)]).catch(() => {}); };
setInterval(() => reapAll(), 15_000).unref();

// Branch and the count of changed files, from one `git status` call.
async function gitState(path) {
  if (!existsSync(join(path, '.git'))) return null;
  try {
    const lines = (await run(...fast('git', ['-C', path, '--no-optional-locks', 'status', '--porcelain=v1', '-b']))).split('\n').filter(Boolean);
    const branch = lines[0].replace(/^## /, '').split('...')[0].replace(/^No commits yet on /, '');
    return { branch, changed: lines.length - 1 };
  } catch { return null; }
}

// The saved workspaces outside ~/projects (Settings: New chat, Add folder or Find repos).
const WORKSPACES = join(CONF, 'workspaces.json');
const WORKTREES = join(HOME, '.local', 'share', 'mtty', 'worktrees');

async function projects() {
  mkdirSync(PROJECTS, { recursive: true });
  const dirs = readdirSync(PROJECTS, { withFileTypes: true }).filter(d => d.isDirectory() && !d.name.startsWith('.'));
  const paths = dirs.map(d => join(PROJECTS, d.name));
  const saved = loadWorkspaces(WORKSPACES).filter(p => !paths.includes(p));
  // A folder can go between the read of the list and its stat (moved, or a saved workspace deleted): it is not in the list.
  const modified = dir => { try { return statSync(dir).mtimeMs; } catch { return null; } };
  const list = await Promise.all([...paths.map(p => [p, false]), ...saved.map(p => [p, true])].filter(([dir]) => modified(dir) != null).map(async ([dir, own]) => {
    const group = own ? null : repoGroup(dir);
    // A group of repos is one project: a new chat opens in its main repo, the other repos are a choice under it.
    const path = group?.main || dir;
    const repos = group ? await Promise.all(group.repos.filter(r => r !== path).map(async r => ({ name: basename(r), path: r, git: await gitState(r) }))) : undefined;
    const icon = projectIcon(path) || (group ? projectIcon(dir) : null);
    return { name: basename(dir), path, git: await gitState(path), modified: modified(dir) ?? 0, saved: own, ...(icon ? { icon } : {}), ...(group ? { dir, repos } : {}) };
  }));
  return list.sort((a, b) => b.modified - a.modified);
}

// A folder of ~/projects with no git of its own that holds git repos (~/projects/mtty with mtty, mtty-sync, ...) is a group.
// Its main repo has the name of the folder; with no such repo, the folder itself is the main choice. Null: not a group.
function repoGroup(dir) {
  if (existsSync(join(dir, '.git'))) return null;
  let repos;
  try {
    repos = readdirSync(dir, { withFileTypes: true })
      .filter(d => d.isDirectory() && !d.name.startsWith('.') && existsSync(join(dir, d.name, '.git'))).map(d => join(dir, d.name));
  } catch { return null; }
  if (!repos.length) return null;
  const main = repos.find(r => basename(r) === basename(dir)) || null;
  return { main, repos };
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

// The CLIs for shells and agents: the same files for every install, and /usr/local/bin runs them.
// Modules: big optional installs (mttyd/modules/<id>.sh). `mtty-module` lists them and runs one.
function installModuleCli() {
  try {
    const dir = join(dirname(fileURLToPath(import.meta.url)), 'modules');
    writeFileSync('/usr/local/bin/mtty-module', `#!/bin/sh
# mtty-module list | install <id>
dir='${dir}'
case "\$1" in
  list) for f in "\$dir"/*.sh; do printf '%s\\t%s\\n' "\$(basename "\$f" .sh)" "\$(sed -n '2s/^# *//p' "\$f")"; done ;;
  install) [ -f "\$dir/\$2.sh" ] || { echo "no module: \$2" >&2; exit 1; }; exec sh "\$dir/\$2.sh" ;;
  *) echo "usage: mtty-module list | install <id>"; exit 1 ;;
esac
`, { mode: 0o755 });
  } catch {}
}

function installSvcCli() {
  for (const name of ['mtty-svc', 'mtty-screen', 'mtty-run', 'mtty-api', 'mtty-browser', 'mtty-help', 'mtty-metrics', 'mtty-delegate']) {
    try {
      const script = join(dirname(fileURLToPath(import.meta.url)), `${name}.mjs`);
      if (existsSync(script)) writeFileSync(`/usr/local/bin/${name}`, `#!/bin/sh\nexec node ${script} "$@"\n`, { mode: 0o755 });
    } catch {}
  }
  // No systemd: systemctl and journalctl run units as mtty services (mtty-systemctl.mjs). /usr/local/bin is before /usr/bin.
  const sysctl = join(dirname(fileURLToPath(import.meta.url)), 'mtty-systemctl.mjs');
  for (const as of ['systemctl', 'journalctl']) {
    try { if (existsSync(sysctl)) writeFileSync(`/usr/local/bin/${as}`, `#!/bin/sh\nMTTY_SYSTEMCTL_AS=${as} exec node ${sysctl} "$@"\n`, { mode: 0o755 }); } catch {}
  }
  try { copyFileSync(join(dirname(fileURLToPath(import.meta.url)), 'mtty-as-user.sh'), '/usr/local/bin/mtty-as-user'); chmodSync('/usr/local/bin/mtty-as-user', 0o755); } catch {}
}

// ---- The screen as data (for agents, pt and the app) ----

const MAX_OUTPUT = 64 * 1024;

/**
 * The visible screen of a session (its active pane) as rows of styled runs, with the cursor and the modes.
 * history: also that many rows of tmux history above the screen.
 */
async function paneScreen(session, history = 0) {
  if (await hostedNow(session)) {
    const n = Math.max(0, Math.min(Number(history) || 0, 10000));
    const r = await (await host()).request('screen', { id: session, from: -n, styled: true });
    return {
      session, cols: r.cols, rows: r.rows, history: Math.min(n, r.history), cursor: r.cursor,
      alternate: r.alternate, copyMode: false, command: '', title: r.title,
      lines: parseStyled(r.lines.join('\n')).map(row => ({ text: rowText(row).trimEnd(), runs: row })),
    };
  }
  const fmt = ['pane_width', 'pane_height', 'cursor_x', 'cursor_y', 'cursor_flag', 'alternate_on', 'pane_in_mode', 'history_size', 'pane_current_command', 'pane_title']
    .map(f => `#{${f}}`).join('\t');
  const info = (await tmux('display', '-p', '-t', session, fmt)).replace(/\n$/, '').split('\t');
  const [cols, rows, cx, cy, cursor, alt, mode, hist] = info.slice(0, 8).map(Number);
  const n = Math.max(0, Math.min(Number(history) || 0, 10000));
  const text = await tmux('capture-pane', '-p', '-e', '-t', session, ...(n ? ['-S', `-${n}`] : []));
  const parsed = parseStyled(text);
  return {
    session, cols, rows, history: Math.min(n, hist),
    cursor: { x: cx, y: cy, visible: cursor === 1 },
    alternate: alt === 1, copyMode: mode === 1, command: info[8], title: info[9],
    lines: parsed.map(r => ({ text: rowText(r).trimEnd(), runs: r })),
  };
}

/**
 * The commands of a shell session from its command log (mttyd/shell writes it), newest last. Each one has
 * cmd, exit, time, seconds, and for the last `outputs` commands the output text (cut at 64 KB).
 */
async function paneCommands(session, count = 20, outputs = 1) {
  let log = '';
  try { log = readFileSync(`${statusFile(session, 'shell')}.cmds`, 'utf8'); } catch {}
  const list = [];
  for (const line of log.split('\n')) {
    let e;
    try { e = JSON.parse(line); } catch { continue; }
    if (!e || typeof e !== 'object') continue;
    if ('start' in e) list.push({ cmd: e.cmd, start: e.start, time: e.time });
    else if ('end' in e && list.length && !('end' in list[list.length - 1])) Object.assign(list[list.length - 1], { end: e.end, exit: e.exit, seconds: e.time - list[list.length - 1].time });
  }
  const last = list.slice(-Math.max(1, Math.min(Number(count) || 20, 500)));
  if (await hostedNow(session)) return hostCommands(session, last, outputs);
  const hist = Number((await tmux('display', '-p', '-t', session, '#{history_size}').catch(() => '0')).trim());
  const withOutput = Math.max(0, Math.min(Number(outputs) || 0, last.length));
  for (const c of last.slice(last.length - withOutput)) {
    // Absolute lines (history plus screen row) to tmux lines (0 = the top of the screen, negative = history).
    const end = c.end ?? hist + 10000;
    if (c.start < 0 || end <= c.start) { c.output = ''; continue; }
    const from = c.start - hist;
    const to = end - 1 - hist;
    try {
      const text = (await tmux('capture-pane', '-p', '-J', '-t', session, '-S', String(from), '-E', String(to))).replace(/\s+$/, '');
      c.output = text.length > MAX_OUTPUT ? text.slice(-MAX_OUTPUT) : text;
      if (text.length > MAX_OUTPUT) c.cut = true;
    } catch { c.output = null; }
  }
  return last.map(({ start, end, ...rest }) => ({ ...rest, running: end === undefined }));
}

// The commands of a host session: the command log gives the text and the times, the OSC 133 marks of the host give the lines.
// The newest marks belong to the newest log entries.
async function hostCommands(session, last, outputs) {
  const c = await host();
  const marks = (await c.request('commands', { id: session }).catch(() => ({ list: [] }))).list;
  const withOutput = Math.max(0, Math.min(Number(outputs) || 0, last.length));
  const out = [];
  for (let i = 0; i < last.length; i++) {
    const { start, end, ...rest } = last[i];
    const m = marks[marks.length - last.length + i];
    const e = { ...rest, running: end === undefined };
    if (i >= last.length - withOutput) {
      if (!m || m.start == null) e.output = null;
      else {
        const r = await c.request('screen', { id: session, from: m.start, to: m.end == null ? 100000 : m.end - 1, joined: true });
        const text = r.lines.join('\n').replace(/\s+$/, '');
        e.output = text.length > MAX_OUTPUT ? text.slice(-MAX_OUTPUT) : text;
        if (text.length > MAX_OUTPUT) e.cut = true;
      }
    }
    out.push(e);
  }
  return out;
}

// The messages after which the state of a session changes.
const ACTIONS = new Set(['send', 'answer', 'mode', 'interface', 'account', 'kill', 'new', 'window', 'back', 'model', 'effort', 'stop', 'unqueue']);
// The files of a session that change its state: the status line (.json), the Stop hook (.events), a permission request and
// its answer, a notification. Other files (the stream of a chat-only window) change all the time and are left out.
const POKE_FILE = /\.(json|events|answer|notify)$/;
function watchStatus() {
  try { mkdirSync(STATUS, { recursive: true }); watch(STATUS, (_e, f) => { if (f && POKE_FILE.test(f)) poke(); }).on('error', () => {}); } catch {}
}

// One call of the phone through the app (the same way as `mtty-api`): { ok, text?, data?, error? }.
// `delegate` runs locally inside mttyd via mtty-delegate.mjs so every MCP-capable agent can delegate to another CLI harness.
async function runDelegateMcp(text, session) {
  let req;
  try { req = JSON.parse(String(text || '{}')); } catch { return { ok: false, error: 'Bad delegate JSON' }; }
  const script = join(dirname(fileURLToPath(import.meta.url)), 'mtty-delegate.mjs');
  const cwd = req.cwd || (session ? await sessionPath(session).catch(() => HOME) : HOME) || HOME;
  const args = [script, String(req.harness || ''), '--cwd', cwd];
  if (req.role) args.push('--role', String(req.role));
  if (req.model) args.push('--model', String(req.model));
  if (req.effort) args.push('--effort', String(req.effort));
  args.push(String(req.prompt || ''));
  return new Promise(done => {
    const child = spawn(process.execPath, args, {
      cwd,
      env: { NODE_COMPILE_CACHE: join(HOME, '.cache', 'mtty', 'node-compile'), ...process.env, ...(session ? { MTTY_SESSION: session } : {}) },
      stdio: ['ignore', 'pipe', 'pipe'],
    });
    let out = '', err = '';
    const timer = setTimeout(() => { try { child.kill('SIGTERM'); } catch {} }, 10 * 60_000);
    child.stdout.on('data', d => { out += d; });
    child.stderr.on('data', d => { err += d; });
    child.on('error', e => { clearTimeout(timer); done({ ok: false, error: e.message }); });
    child.on('close', code => {
      clearTimeout(timer);
      if (code === 0) done({ ok: true, text: out.trim() || 'Done' });
      else done({ ok: false, error: (err || out || `Delegate exited with ${code}`).trim().slice(-2000) });
    });
  });
}

function phoneApi(cmd, text, from, session) {
  if (cmd === 'delegate') return runDelegateMcp(text, session);
  return new Promise(done => {
    const req = ++apiSeq;
    const timer = setTimeout(() => { apiWait.delete(req); done({ ok: false, error: 'The app did not answer. Open mtty and try again.' }); }, cmd === 'dialog' ? 310000 : 18000);
    apiWait.set(req, { reply: m => done(m), timer });
    for (const c of clients) c({ t: 'api', req, cmd, text, from: String(from || '').slice(0, 40), session });
  });
}

// The phone tools (mcp-phone.mjs) as an MCP server over HTTP: POST /mcp, one JSON-RPC message, a JSON answer (MCP streamable
// HTTP with no event stream). An agent session gives its chat in X-Mtty-Session and the token of mttyd in X-Mtty-Token.
// It replaces one `mtty-api mcp` node process for each chat (27 to 64 MB each; Android allows 32 child processes in all).
const mcpStates = new Map(); // chat -> the MCP state of its agent (its name from initialize)
function phoneMcpHttp(req, res, goodToken) {
  const end = (code, body) => { res.writeHead(code, body ? { 'content-type': 'application/json' } : {}); res.end(body ? JSON.stringify(body) : undefined); };
  let url;
  try { url = new URL(req.url, 'http://x'); } catch { return end(400); }
  if (url.pathname !== '/mcp') return end(404);
  if (req.headers.origin || !goodToken(req.headers['x-mtty-token'])) return end(403);
  if (req.method === 'DELETE') return end(200);
  if (req.method !== 'POST') return end(405);
  const session = /^[\w.-]{1,80}$/.test(req.headers['x-mtty-session'] || '') ? req.headers['x-mtty-session'] : '';
  const chunks = [];
  let size = 0;
  req.on('data', c => { size += c.length; if (size > 1 << 20) req.destroy(); else chunks.push(c); });
  req.on('end', async () => {
    let msg;
    try { msg = JSON.parse(Buffer.concat(chunks).toString('utf8')); } catch { return end(400, { jsonrpc: '2.0', id: null, error: { code: -32700, message: 'Parse error' } }); }
    if (!mcpStates.has(session)) mcpStates.set(session, {});
    const state = mcpStates.get(session);
    const api = (cmd, text, from) => phoneApi(cmd, text, from, session);
    try {
      const out = Array.isArray(msg) ? (await Promise.all(msg.map(m => phoneMcpHandle(m, api, state)))).filter(Boolean) : await phoneMcpHandle(msg, api, state);
      if (!out || (Array.isArray(out) && !out.length)) return end(202);
      end(200, out);
    } catch (e) { end(500, { jsonrpc: '2.0', id: msg?.id ?? null, error: { code: -32603, message: e.message } }); }
  });
}

function serve(key) {
  watchStatus();
  // Any app on the phone, and a web page in a browser, can reach a loopback port: the token is the gate. A browser always sends
  // Origin and our clients (the app, pt, the mtty-* commands) never do, so a request with Origin is refused before the upgrade.
  // The token compare takes the same time for every wrong token.
  const goodToken = t => { const a = Buffer.from(String(t ?? '')), b = Buffer.from(key); return a.length === b.length && timingSafeEqual(a, b); };
  // One HTTP server: the WebSocket link of the clients, and the phone tools for the agents as an MCP server (POST /mcp).
  const http = createHttpServer((req, res) => phoneMcpHttp(req, res, goodToken));
  const wss = new WebSocketServer({
    server: http,
    verifyClient: ({ req }) => {
      // A bad URL must refuse the request, not throw: a throw here ends the daemon.
      try { return !req.headers.origin && goodToken(new URL(req.url, 'http://x').searchParams.get('token')); } catch { return false; }
    },
  });
  // A node that finds the port taken is a second copy: it can never serve, and it holds the userland open.
  http.listen(PORT, '127.0.0.1');
  http.on('error', e => {
    console.error(`mttyd: ${e.message}. Another node holds the port: this copy stops.`);
    process.exit(1);
  });
  wss.on('error', e => {
    console.error(`mttyd: ${e.message}. Another node holds the port: this copy stops.`);
    process.exit(1);
  });
  wss.on('connection', (ws, req) => {
    let term = null; // the PTY of `tmux attach` for this connection
    let session = null;
    let lastStatus = '';
    let window = null; // the active window of the attached session, from the last status
    let cwd = null;

    const reply = msg => ws.readyState === ws.OPEN && ws.send(JSON.stringify(msg));
    const storageRun = { n: 0 }, cacheRun = { n: 0 }, projRun = { n: 0 }, safeRun = { n: 0 }, fileSearchRun = { n: 0 }; // the newest scan of this connection
    clients.add(reply);
    reply({ t: 'wake', busy: wakeBusy });
    replayAlerts(reply);
    // A client that Android froze (the app in the background) or a link that died answers no ping: it goes after 2 pings,
    // so its send buffer does not grow without end. The app pings too, and opens a new link when mttyd does not answer.
    let alive = true;
    ws.on('pong', () => { alive = true; });
    const pinger = setInterval(() => {
      if (!alive) { clearInterval(pinger); return ws.terminate(); }
      alive = false;
      try { ws.ping(); } catch {}
    }, 30_000);
    ws.on('close', () => clearInterval(pinger));
    let attachGen = 0; // a newer attach or a detach ends an attach that still waits
    const detach = () => { attachGen++; if (term) { term.removeAllListeners?.(); term.kill(); term = null; } if (session) sessionReply.get(session)?.delete(reply); };

    const statusTick = async () => {
      if (!session) return;
      const s = (await sessions()).find(x => x.name === session);
      window = s?.window || null;
      cwd = s?.path || null;
      const status = JSON.stringify(s || null);
      if (status !== lastStatus) { lastStatus = status; reply({ t: 'status', session: s || null }); }
    };
    // A client that no screen shows (visible false) reads its status every 5 s and its chat every 2 s, not every 1 s and 200 ms.
    let visible = true, statusSkip = 0;
    const tick = setInterval(() => { if (visible || ++statusSkip % 5 === 0) statusTick(); }, 1000);
    pokes.add(statusTick);

    // The chat of the session comes from its shared feed (chatFeedJoin). The image blocks of its transcript, by id, belong to
    // the feed; a link with no session has its own empty map.
    let feed = null;
    const noImages = new Map();
    const images = () => feed?.images || noImages;
    const linkState = () => ({ session, window, cwd, visible });

    const follow = m => {
      detach();
      // The app drops its chat and usage on a switch: the feed of the new session sends them again (its replay or a first read).
      if (m.session !== session) {
        if (feed) chatFeedLeave(session, reply);
        feed = m.session ? chatFeedJoin(m.session, reply, linkState) : null;
      }
      session = m.session;
      if (session) { if (!sessionReply.has(session)) sessionReply.set(session, new Set()); sessionReply.get(session).add(reply); }
      lastStatus = '';
      window = null;
      // The messages that wait from an earlier look at this session.
      // The chat is read once the status names the window, not at the next chat tick: a tab switch shows its chat at once.
      if (session) {
        reply({ t: 'queue', session, list: queueList(session) });
        const s = session;
        statusTick().then(() => { if (session === s && window) feed?.read(); }).catch(() => {});
      }
    };

    const dictation = voice.dictation(reply);
    let liveVoice = null; // voice mode of this link (voice.live): the audio goes to it while it runs
    const handlers = {
      visible: m => { visible = m.on !== false; if (visible) { statusTick().catch(() => {}); } },
      list: async () => reply({ t: 'sessions', list: await sessions(), harness: harnessList() }),
      // [text]: a first message (a chat moved from another agent). It goes in when the window is ready.
      new: async m => {
        const created = Date.now();
        const s = await newSession(m);
        reply({ t: 'created', session: s });
        if (m.resume) firstMessages.delete(s); else firstMessages.set(s, ''); // '': a new chat that waits for its first message
        const text = typeof m.text === 'string' ? m.text.slice(0, 200_000) : '';
        if (text.trim() && await readySoon(s, undefined, created)) await sendInOrder(s, { text }, undefined, reply).catch(e => reply({ t: 'error', session: s, message: e.message }));
      },
      // A chat view follows a session with no terminal: the status, the chat and the usage, but no tmux client. So it never
      // resizes the window. The first status comes at once, not after the next tick: the chat waits for it.
      follow: async m => follow(m),
      attach: async m => {
        follow(m);
        const mine = attachGen;
        if (await hostedNow(session)) {
          // A host session: this view gets its own connection to the host, the kept output first, then the live bytes.
          const s = session;
          let t = null;
          const c = await hostConnect(PTYHOST_SOCK, {
            onData: (id, b) => { if (id === s && ws.readyState === ws.OPEN) ws.send(b, { binary: true }); },
            onEvent: e => { if (e.op === 'exit' && e.id === s && term === t) { term = null; reply({ t: 'detached', session: s }); } },
          });
          // Each view keeps its size. The session takes the size of the view that the user touched last (attach, resize, tap).
          if (mine !== attachGen || ws.readyState !== ws.OPEN) { c.close(); return; }
          const size = { cols: m.cols || 80, rows: m.rows || 24 };
          t = term = {
            hosted: true, write: d => c.write(s, d), kill: () => c.close(),
            resize: (cols, rows) => { Object.assign(size, { cols, rows }); c.request('resize', { id: s, cols, rows }).catch(() => {}); },
            claim: () => c.request('resize', { id: s, ...size }).catch(() => {}),
          };
          await c.request('resize', { id: s, ...size });
          if (term === t) await c.request('attach', { id: s });
          return;
        }
        if (mine !== attachGen) return;
        // Raw bytes (encoding null): no decode to a string and back. Output waits up to 4 ms for more, so a fast program
        // sends a few big frames, not many small ones (the PTY host does the same).
        term = pty.spawn('tmux', ['-L', SOCK, 'attach', '-t', `=${session}`], {
          name: 'xterm-256color', cols: m.cols || 80, rows: m.rows || 24, cwd: HOME, env: process.env, encoding: null,
        });
        const t = term;
        setTimeout(() => { if (term === t) t.write(LATEST_KEY); }, 300);
        let out = [], size = 0, timer = null;
        const flush = () => {
          clearTimeout(timer); timer = null;
          if (size && term === t && ws.readyState === ws.OPEN) ws.send(out.length === 1 ? out[0] : Buffer.concat(out, size), { binary: true });
          out = []; size = 0;
        };
        t.onData(d => {
          if (term !== t) return; // the view moved to another session
          out.push(d); size += d.length;
          if (size >= 65536) flush(); else timer ??= setTimeout(flush, 4);
        });
        t.onExit(() => { if (term === t) { term = null; reply({ t: 'detached', session }); } });
      },
      resize: m => { term?.resize(m.cols, m.rows); if (!term?.hosted) term?.write(LATEST_KEY); },
      window: m => selectWindow(m.session || session, m.harness, m),
      answer: m => answer(m.session || session, m.index, m.answers, m.text),
      interface: async m => { await switchInterface(m.session || session, m.to); reply({ t: 'interface', session: m.session || session, to: m.to }); },
      // [retry] (the limit card): the message that hit the limit goes again on the new account.
      account: async m => {
        const s = m.session || session;
        const last = m.retry ? lastSent.get(s) : null;
        await switchAccount(s, String(m.to || ''));
        reply({ t: 'interface', session: s, to: m.to });
        if (last?.trim()) await send(s, last);
      },
      report: async m => reply({ t: 'reported', path: await glitchReport(m.session || session) }),
      back: m => tmux('send-keys', '-t', m.session || session, 'Escape'), // a screen that has a Back: the Codex sign-in
      mode: m => setMode(m.session || session, m.mode),
      // A message for a working window of another harness waits in the mttyd queue until the turn ends.
      // [cid]: the id that the app gives a message. The answer "sent" or "send-failed" names it, so the app marks the bubble.
      // A retry sends the same cid: a cid seen before is not typed again (the first try may have reached the agent).
      // The limit card: go on with the last message when the limit resets ([on] false: no longer).
      // The limit card: every limit waits by itself (autoWait). [on] false: Don't Continue; [on] true: continue at [resetsAt].
      'limit-wait': m => {
        const s = m.session || session, at = Number(m.resetsAt);
        if (m.on && Number.isFinite(at) && at > 0) { limitWaits.set(s, at); limitDeclined.delete(s); }
        else { limitWaits.delete(s); limitDeclined.add(s); }
      },
      send: async m => {
        const s = m.session || session;
        limitWaits.delete(s);
        limitDeclined.delete(s); // a new message of the user: the next limit waits by itself again
        const cid = m.cid ? String(m.cid) : undefined;
        if (cid && sentCids.has(cid)) return reply({ t: 'sent', session: s, cid, queued: sentCids.get(cid) });
        try {
          if (cid && sendChain.inflight(cid)) { await sendInOrder(s, m, cid, reply); return reply({ t: 'sent', session: s, cid, queued: sentCids.get(cid) ?? false }); }
          await sendInOrder(s, m, cid, reply);
        }
        catch (e) {
          if (!cid) throw e;
          if (!expectedError(e, 'send')) logError('send failed', e);
          reply({ t: 'send-failed', session: s, cid, error: e.message || String(e) });
        }
      },
      unqueue: async m => {
        const s = m.session || session;
        const item = queueOf(s).find(x => x.id === m.id);
        if (item?.claude && item.uuid) {
          const hl = await headlessOf(s);
          if (hl) {
            // Chat only: Claude Code withdraws the waiting message itself. The chip goes at once; the app has the text for its box.
            await headlessWrite(hl, controlRequest(`cancel-${Date.now()}`, { subtype: 'cancel_async_message', message_uuid: item.uuid }));
            const rest = queueOf(s).filter(x => x.id !== m.id);
            if (rest.length) queues.set(s, rest); else queues.delete(s);
            return tellQueue(s);
          }
        }
        if (item?.claude) return claudeUnqueue(s, m.id);
        const q = queueOf(s).filter(x => x.id !== m.id);
        if (q.length) queues.set(s, q); else queues.delete(s);
        tellQueue(s);
      },
      stop: async m => {
        const s = m.session || session;
        const hl = await headlessOf(s);
        if (hl) return await headlessWrite(hl, controlRequest(`stop-${Date.now()}`, { subtype: 'interrupt' }));
        // Esc stops the turn; the queued messages go in after it.
        await tmux('send-keys', '-t', s, 'Escape');
        // A cancel that comes before the turn ran puts the prompt back in the input box of Claude Code.
        // The app moves that text from its bubble to its own chat box, so the user can edit it there.
        const win = (await tmux('display-message', '-p', '-t', s, '#{window_name}').catch(() => '')).trim();
        const last = lastSent.get(s);
        if (!isClaude(win) || !last) return;
        await new Promise(r => setTimeout(r, 400));
        const box = inputBox(await screen(s));
        const norm = x => x.replace(/\s+/g, ' ').trim();
        if (box && norm(box) === norm(last)) {
          lastSent.delete(s);
          reply({ t: 'taken-back', session: s, text: last });
        }
      },
      // The scroll state of the pane: the app draws a position indicator from it. `pos` counts lines up from the bottom.
      scrollbar: async m => reply(await paneScrollbar(m.session || session)),
      // A tap on the terminal: leave copy mode, so the keys go to the program again and the view is back at the bottom.
      'scroll-end': async m => {
        const s = m.session || session;
        if (term?.hosted) { term.claim(); return reply(await paneScrollbar(s)); } // a tap: this view takes the session size again
        term?.write(LATEST_KEY); // the same for tmux
        const mode = (await tmux('display', '-p', '-t', s, '#{pane_in_mode}').catch(() => '0')).trim();
        if (mode === '1') await tmux('send-keys', '-t', s, '-X', 'cancel').catch(() => {});
        reply(await paneScrollbar(s));
      },
      // A drag on the thumb of the slider: show the pane `pos` lines up from the bottom (tmux copy mode, goto-line).
      'scroll-to': async m => {
        const s = m.session || session;
        const pos = Math.max(0, Math.floor(Number(m.pos) || 0));
        const mode = (await tmux('display', '-p', '-t', s, '#{pane_in_mode}').catch(() => '0')).trim();
        if (mode !== '1') await tmux('copy-mode', '-t', s).catch(() => {});
        await tmux('send-keys', '-t', s, '-X', 'goto-line', String(pos)).catch(() => {});
        reply(await paneScrollbar(s));
      },
      screen: async m => {
        try { reply({ t: 'screen', ...(await paneScreen(m.session || session, m.history)) }); }
        catch (e) { reply({ t: 'screen', session: m.session || session, error: e.message }); }
      },
      'shell-commands': async m => {
        try { reply({ t: 'shell-commands', session: m.session || session, list: await paneCommands(m.session || session, m.count, m.outputs) }); }
        catch (e) { reply({ t: 'shell-commands', session: m.session || session, error: e.message }); }
      },
      capture: async m => {
        const s = m.session || session;
        const text = await hostedNow(s)
          ? (await (await host()).request('screen', { id: s, from: -(m.lines || 2000), joined: true })).lines.join('\n')
          : await tmux('capture-pane', '-p', '-J', '-S', `-${m.lines || 2000}`, '-t', s);
        reply({ t: 'capture', text: text.trimEnd() });
      },
      upload: async m => reply({ t: 'uploaded', path: await upload(m.session || session, m.name, m.data) }),
      projects: async () => reply({ t: 'projects', list: await projects() }),
      history: async () => reply({ t: 'history', list: visibleChats(await withExternal(withOpenCodeChats(chatHistory(HISTORY_MAX)))) }),
      // The skills page of an agent: its skill files, and the switch "only by /name" where the agent reads it.
      skills: m => reply(skillsReply(String(m.harness || ''))),
      // The MCP servers of the user for an agent (mcp.mjs): action list|save|remove|toggle.
      mcp: m => reply({ t: 'mcp', ...mcpRequest(m, HOME) }),
      // The safe CLI settings of an agent (agent-config.mjs): `set` holds the keys to change.
      agent_config: m => reply({ t: 'agent_config', ...configRequest(m, HOME) }),
      'skill-text': m => {
        const file = String(m.path || '');
        let text = null;
        if (isSkillFile(HOME, file)) try { text = readFileSync(file, 'utf8').slice(0, 256 * 1024); } catch {}
        reply({ t: 'skill-text', path: file, text });
      },
      'skill-command-only': m => {
        const file = String(m.path || '');
        if (!isSkillFile(HOME, file)) return reply({ t: 'skills', harness: String(m.harness || ''), error: 'Not a skill file.' });
        try { setCommandOnly(file, !!m.on); reply(skillsReply(String(m.harness || ''))); }
        catch (e) { reply({ ...skillsReply(String(m.harness || '')), error: e.message }); }
      },
      'history-peek': m => reply({ t: 'history-peek', harness: String(m.harness || ''), id: String(m.id || ''), messages: peekChat(String(m.harness || ''), String(m.id || '')) }),
      'history-hide': async m => { if (m.id) hideChat(m.id); reply({ t: 'history', list: visibleChats(await withExternal(withOpenCodeChats(chatHistory(HISTORY_MAX)))) }); },
      schedules: () => reply({ t: 'schedules', list: scheduleView() }),
      'schedule-save': m => {
        const s = cleanSchedule(m.schedule);
        if (!s) throw new Error('This schedule cannot run: check the prompt, the folder and the time.');
        const list = schedules(), i = list.findIndex(x => x.id === s.id);
        if (i >= 0) list[i] = { ...s, last: list[i].last }; else list.push({ ...s, last: 0 });
        saveSchedules(list);
        tellSchedules();
      },
      'schedule-remove': m => { saveSchedules(schedules().filter(x => x.id !== m.id)); tellSchedules(); },
      // An alarm of the app started it at [at] (ScheduleAlarm.kt): run what is due. A schedule that never ran is due when its
      // time came after the alarm was set; mttyd started after that time, so its own start (the 30 s tick) misses it.
      'schedule-wake': m => {
        const at = Number(m.at) || Date.now();
        for (const s of schedules()) if (isDue(s, Date.now(), Math.min(mttydStart, at - 60_000))) runSchedule(s).catch(e => logError(`schedule ${s.id}`, e));
      },
      'schedule-run': async m => { const s = schedules().find(x => x.id === m.id); if (!s) throw new Error('No such schedule'); await runSchedule(s); },
      'usage-history': async m => {
        const n = Math.min(Math.max(Number(m.days) || 14, 1), USAGE_DAYS);
        const { days, facets } = await scanUsage();
        const list = lastDays(days, n, dayOf(Date.now()));
        reply({ t: 'usage-history', days: list, ...sumFacets(facets, list[0].day) });
      },
      // The size of a saved chat before a resume: the app warns about a big one.
      'chat-size': m => reply({ t: 'chat-size', id: m.id, harness: m.harness, ...chatSize(String(m.harness || ''), String(m.id || '')) }),
      'history-search': m => { const q = String(m.q || '').trim(); if (q.length >= 2 && q.length <= 200) { const r = searchChats(q); reply({ t: 'history-search', ...r, list: visibleChats(r.list) }); } },
      subagent: async m => {
        const s = (await sessions()).find(x => x.name === (m.session || session));
        reply({ t: 'subagent', tool: m.tool, ...(s ? subagentsOf(s, m.tool, images()) : NO_STEPS) });
      },
      'subagent-stop': m => {
        const target = m.session || session;
        if (target && m.id) stopDelegate(target, String(m.id));
        if (target) reply({ t: 'delegates', session: target, list: listDelegates(target).map(({ id, harness, role, model, effort, done, error, startedAt, endedAt }) => ({ id, harness, role, model, effort, done: !!done, error: error || null, startedAt, endedAt })) });
      },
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
      // Workspaces: a saved list of folders outside ~/projects, and the branch of a workspace.
      'workspace-add': async m => { addWorkspace(WORKSPACES, String(m.path || '')); for (const r of clients) r({ t: 'projects', list: await projects() }); },
      'workspace-remove': async m => { removeWorkspace(WORKSPACES, String(m.path || '')); for (const r of clients) r({ t: 'projects', list: await projects() }); },
      'workspace-find': async () => {
        const known = [...(await projects()).map(p => p.path)];
        reply({ t: 'workspace-found', list: await findRepos(HOME, known, [PROJECTS, WORKTREES]) });
      },
      branches: async m => reply({ t: 'branches', path: m.path, ...(await branchInfo(String(m.path))) }),
      'branch-use': async m => {
        const path = await useBranch(String(m.path), String(m.branch), m.mode, WORKTREES);
        for (const r of clients) r({ t: 'projects', list: await projects() });
        reply({ t: 'branch-ready', path, branch: m.branch });
      },
      procs: () => reply(procsMessage()),
      metrics: m => reply(metricsMessage(String(m.range || '24h'))),
      // A CPU profile of mttyd itself for [secs] (1 to 120) with the built-in inspector: the file opens in Chrome DevTools,
      // and `node mttyd/profile-top.mjs <file>` lists the functions by own time. For a measured fix, not a guess.
      'cpu-profile': async m => {
        const secs = Math.min(120, Math.max(1, Number(m.secs) || 20));
        const { Session } = await import('node:inspector/promises');
        const s = new Session();
        s.connect();
        try {
          await s.post('Profiler.enable');
          await s.post('Profiler.start');
          await new Promise(r => setTimeout(r, secs * 1000));
          const { profile } = await s.post('Profiler.stop');
          const file = join(HOME, '.cache', 'mtty', `mttyd-${Date.now()}.cpuprofile`);
          writeFileSync(file, JSON.stringify(profile));
          reply({ t: 'cpu-profile', file });
        } catch (e) { reply({ t: 'error', error: `Profile failed: ${e.message}` }); } finally { s.disconnect(); }
      },
      // The app's numbers of the last minute (frames, memory, battery, network): the next sample takes them.
      'metrics-app': m => { if (m.data && typeof m.data === 'object' && JSON.stringify(m.data).length < 8000) metricApp = m.data; },
      'proc-stop': m => {
        const p = procList.find(x => x.pid === m.pid && x.start === m.start);
        if (!p || p.self) return reply({ t: 'error', error: 'That process ended already.' });
        stopProc(p.pid, p.start);
        setTimeout(() => reply(procsMessage()), 600);
      },
      ls: m => reply({ t: 'dir', ...listDir(m.path) }),
      // One scan at a time for each connection: a new one stops sending the old one.
      // `fresh`: measure again ("Scan again"). Without it, the sizes of the last scan come back at once.
      'storage-scan': m => { const id = ++storageRun.n; storageScan(m.path, r => reply({ t: 'storage', ...r }), () => storageRun.n === id, !!m.fresh); },
      'storage-caches': m => { const id = ++cacheRun.n; storageCaches(r => reply({ t: 'storage-caches', ...r }), () => cacheRun.n === id, !!m.fresh); },
      'storage-projects': m => { const id = ++projRun.n; storageProjects(r => reply({ t: 'storage-projects', ...r }), () => projRun.n === id, !!m.fresh); },
      'usage-all': async () => reply({ t: 'usage-all', list: await usageAll() }),
      'tmp-clean-state': () => reply({ t: 'tmp-clean', ...tmpCleanState(), running: tmpCleaning }),
      'tmp-clean': m => {
        if (typeof m.off === 'boolean') tmpCleanSave({ off: m.off });
        if (m.now) tmpClean(TMP_AGE_CLOSED, 'manual', st => reply({ t: 'tmp-clean', ...st, running: false }));
        reply({ t: 'tmp-clean', ...tmpCleanState(), running: tmpCleaning });
      },
      'storage-safe': () => { const id = ++safeRun.n; storageSafe(r => reply({ t: 'storage-safe', ...r }), () => safeRun.n === id); },
      'storage-clean': async m => { const freed = await storageClean(String(m.id)); reply({ t: 'storage-cleaned', id: m.id, freed }); },
      'tools-info': async m => {
        const installed = (await agentList()).filter(a => a.installed).map(a => a.id);
        const jobs = [...installed.map(id => toolAgentInfo(id, !!m.fresh)), ...['android-builds', 'agentadb'].map(toolModuleInfo)];
        await Promise.all(jobs.map(j => j.then(info => reply({ t: 'tools-info', ...info })).catch(() => {})));
      },
      'storage-delete': m => { const freed = storageDelete(m.path); reply({ t: 'storage-deleted', path: m.path, freed }); },
      cat: async m => reply({ t: 'file', ...(await readTextFile(m.path, session)) }),
      save: m => {
        try { reply({ t: 'saved', ...saveTextFile(m.path, m.text, m.mtime) }); }
        catch (e) { reply({ t: 'save-error', path: m.path, error: e.message }); }
      },
      // Text search in the files of a folder (grepfiles.js). One search at a time for each connection: an older answer is dropped.
      'file-search': async m => {
        const id = ++fileSearchRun.n;
        try { const r = await searchFiles(homePath(m.path), m.q, !!m.case); if (id === fileSearchRun.n) reply({ t: 'file-search', ...r }); }
        catch (e) { if (id === fileSearchRun.n) reply({ t: 'file-search', path: homePath(m.path), q: String(m.q || ''), case: !!m.case, hits: [], more: false, error: e.message }); }
      },
      // The Changes screen (git.js). A failed git call answers git-error with the action, so the screen shows why.
      'git-status': async m => {
        try { reply({ t: 'git-status', ...(await gitWork.status(homePath(m.path))) }); }
        catch (e) { reply({ t: 'git-error', op: 'status', path: m.path, error: e.message }); }
      },
      'git-diff': async m => {
        try { reply({ t: 'git-diff', ...(await gitWork.diff(homePath(m.path), m.file, { staged: !!m.staged, full: !!m.full })) }); }
        catch (e) { reply({ t: 'git-error', op: 'diff', path: m.path, file: m.file, error: e.message }); }
      },
      'git-apply': async m => {
        const hunk = Number.isInteger(m.hunk) ? m.hunk : null;
        try { reply({ t: 'git-applied', ...(await gitWork.apply(homePath(m.path), m.file, String(m.action), { hunk, header: m.header ?? null, trash: TRASH })) }); }
        catch (e) { reply({ t: 'git-error', op: String(m.action), path: m.path, file: m.file, error: e.message }); }
      },
      // Resolves a path that an agent named in a reply (relative to the session folder, ~ or absolute, with an optional :line).
      open: m => {
        const raw = String(m.path || '').replace(/:\d+(?::\d+)?$/, '');
        const base = m.cwd ? resolve(HOME, m.cwd) : HOME;
        // Also a phone storage path ("Download/x.apk") and a bare file name, found under the folder (openpath.js).
        const full = resolveNamed(raw, base, HOME, OPEN_FS);
        if (!full) throw new Error(`Cannot find ${basename(raw)}. It is not in this chat folder, your home folder or the phone storage.`);
        // A :line suffix ("Main.kt:42") opens the viewer at that line.
        const line = Number(String(m.path || '').match(/:(\d+)(?::\d+)?$/)?.[1]) || null;
        reply({ t: 'opened', path: full, dir: OPEN_FS.isDir(full), line });
      },
      'project-trash': m => {
        const to = trashProject(m.name);
        reply({ t: 'trashed', name: m.name, to });
      },
      commands: async () => { const hl = session ? await headlessOf(session) : null; reply({ t: 'commands', list: commands(session ? await sessionPath(session) : null, window, !!hl, hl?.parser.state.commands) }); },
      image: async m => {
        try { reply({ t: 'image', src: m.src, ...(await image(m.src, images(), session)) }); }
        catch (e) { reply({ t: 'image', src: m.src, error: e.message }); }
      },
      'local-status': () => LOCAL_ENTRIES.forEach(([id]) => reply({ t: 'local', ...localStatus(id) })),
      'local-stats': async () => { for (const [id] of readyModels()) { const st = await localStats(id); localStatsCache.set(id, st); reply({ t: 'local-stats', ...st }); } },
      agents: async () => reply({ t: 'agents', list: await agentList() }),
      system: () => reply(systemState()),
      'system-update': () => { systemUpdate(); },
      'agent-install': m => agentRun(m.id, 'install'),
      'agy-usage': async () => reply({ t: 'agy-usage', ...(await agyUsage(true)) }),
      'agy-orchestrator': () => reply({ t: 'agy-orchestrator', ...agyOrchestratorState() }),
      'agy-orchestrator-set': m => reply({ t: 'agy-orchestrator', ...agyOrchestratorSave(m.planner, m.executor) }),
      'agent-login-start': async m => { await agentLoginStart(m.id, m.target, m.action); await new Promise(r => setTimeout(r, 1500)); reply({ t: 'agent-login', id: m.id, ...(await agentLoginRead()) }); },
      'agent-login-state': async m => reply({ t: 'agent-login', id: m.id, ...(await agentLoginRead()) }),
      'agent-login-choose': async m => {
        const st = await agentLoginRead();
        if (st.kind !== 'choice' || !(m.index >= 0 && m.index < st.options.length)) throw new Error('no such option');
        // A typed choice (a line wizard: "Choice [1/2/3]:", "[K]eep / [R]eplace"): the key of the row, then Enter.
        if (st.keys) { await tmux('send-keys', '-t', LOGIN_WIN, '-l', st.keys[m.index]); return tmux('send-keys', '-t', LOGIN_WIN, 'Enter'); }
        const moves = m.index - st.selected;
        for (let i = 0; i < Math.abs(moves); i++) await tmux('send-keys', '-t', LOGIN_WIN, moves > 0 ? 'Down' : 'Up');
        await tmux('send-keys', '-t', LOGIN_WIN, 'Enter');
      },
      'agent-login-text': async m => {
        await tmux('send-keys', '-t', LOGIN_WIN, '-l', String(m.text ?? '').trim().slice(0, 2000));
        await tmux('send-keys', '-t', LOGIN_WIN, 'Enter');
      },
      'agent-login-cancel': async () => { await tmux('kill-session', '-t', LOGIN_WIN).catch(() => {}); },
      'oc-auth-list': async () => {
        let out = '';
        try { out = await run('sh', ['-c', `${OC_PATH}; opencode auth list 2>&1`], { timeout: 20000 }); } catch (e) { out = String(e.message || ''); }
        reply({ t: 'ocauth-list', lines: out.split('\n').map(l => l.replace(/\x1b\[[0-9;]*m/g, '').replace(/^[│◇◆└┌●○\s]+/, '').trim()).filter(Boolean).slice(0, 40) });
      },
      'agent-remove': m => agentRun(m.id, 'remove'),
      accounts: async () => reply({ t: 'accounts', list: await accountList() }),
      'claude-accounts': () => reply({ t: 'claude-accounts', list: claudeAccountList() }),
      'usage-refresh': () => pollPlanAll(true),
      // Offline speech (voice.js). The install runs on and tells every app each step in `voice-status`.
      'voice-status': () => reply(voice.status()),
      'voice-install': m => { voice.install(m.model || undefined); },
      'voice-remove': () => voice.remove(),
      'voice-start': m => { try { dictation.start(m.model || undefined); } catch (e) { reply({ t: 'voice-text', text: '', final: true, error: e.message }); } },
      'voice-audio': m => { if (liveVoice) liveVoice.audio(m.pcm); else dictation.audio(m.pcm); },
      'voice-stop': () => dictation.stop(),
      'voice-live-start': () => { try { liveVoice = voice.live(reply); reply({ t: 'voice-live', ev: 'ready' }); } catch (e) { liveVoice = null; reply({ t: 'voice-live', ev: 'error', error: e.message }); } },
      'voice-live-stop': () => { liveVoice?.stop(); liveVoice = null; },
      'voice-say': async m => {
        const id = String(m.id || '');
        try { await voice.speak(String(m.text || ''), String(m.dir || ''), m.speed, a => reply({ t: 'voice-speech', id, ...a })); } catch (e) { reply({ t: 'voice-speech', id, error: e.message, last: true }); }
      },
      'claude-account-add': m => { claudeAccountAdd(m.name); tellClaudeAccounts(); },
      'claude-account-remove': async m => { await claudeAccountRemove(m.id); tellClaudeAccounts(); },
      'account-login': m => { if (m.id !== 'github') throw new Error('Only GitHub has a browser code'); githubLogin(); },
      'account-token': m => tokenLogin(m.id, m.token),
      'account-logout': m => accountLogout(m.id),
      'account-cancel': m => { acct[m.id].state = 'idle'; acctProc[m.id]?.kill(); Object.assign(acct[m.id], { code: null }); return tellAccounts(); },
      'account-install': () => { installGitCli(); },
      'pi-status': () => reply(piStatus()),
      'pi-install': () => { installPi(); reply(piStatus()); },
      'pi-key': m => { savePiKey(m.provider, m.key); tellPi(); },
      'local-install': m => { installLocal(m.model); reply({ t: 'local', ...localStatus(m.model) }); },
      'local-remove': m => {
        const custom = LOCAL_MODELS[m.model] && !BUILTIN_LOCAL.has(m.model);
        if (!localRemove(m.model)) return;
        for (const c of clients) c(custom ? { t: 'local-gone', model: m.model } : { t: 'local', ...localStatus(m.model) });
        tellHarnesses();
      },
      'hf-search': async m => {
        // A pasted link goes straight to its files, or adds the one file it names.
        const link = /huggingface\.co|hf\.co|^[\w.-]+\/[\w.-]+$/.test(m.q.trim()) ? hfParse(m.q) : null;
        try {
          if (link?.file) { const id = hfAdd(link.repo, link.file, 0); reply({ t: 'hf-added', model: id }); for (const c of clients) c({ t: 'local', ...localStatus(id) }); return; }
          if (link) { reply({ t: 'hf-files', repo: link.repo, files: await hfFiles(link.repo), ram: totalmem() }); return; }
          reply({ t: 'hf-results', q: m.q, models: await hfSearch(m.q) });
        } catch (e) { reply({ t: 'hf-error', text: e.message || String(e) }); }
      },
      'hf-files': async m => {
        try { reply({ t: 'hf-files', repo: m.repo, files: await hfFiles(m.repo), ram: totalmem() }); }
        catch (e) { reply({ t: 'hf-error', text: e.message || String(e) }); }
      },
      'hf-add': m => {
        const id = hfAdd(m.repo, m.file, m.size || 0);
        reply({ t: 'hf-added', model: id });
        for (const c of clients) c({ t: 'local', ...localStatus(id) });
      },
      shells: async () => reply({ t: 'shells', list: await shells() }),
      models: async m => reply({ t: 'models', harness: m.harness, ...(await modelList(m.harness)) }),
      model: m => switchModel(m.session || session, m.model),
      // The setEffort part of the agent of m.session (agents.js) names the way.
      effort: async m => {
        const s = m.session || session;
        const win = (await tmux('display-message', '-p', '-t', s, '#{window_name}')).trim();
        const hl = await headlessOf(s);
        const how = need(kindOf(win), 'setEffort', modeOf(hl));
        if (how === 'opencode-tui') return ocSwitchEffort(s, m.level);
        if (how === 'codex-tui') return codexSwitch(s, null, m.level);
        if (how === 'control') {
          hl.parser.state.effort = m.level; // the bridge takes it for the next turn
          return await headlessWrite(hl, controlRequest(`effort-${Date.now()}`, { subtype: 'set_effort', effort: m.level }));
        }
        if (how === 'pi') {
          if (!PI_EFFORTS.includes(m.level)) throw new Error(`unknown thinking level: ${m.level}`);
          return piSend(`${statusFile(s, win)}.pisock`, { t: 'thinking', level: m.level });
        }
        if (!EFFORTS.includes(m.level)) throw new Error(`unknown effort: ${m.level}`);
        if (hl) hl.parser.state.effort = m.level; // `/effort` works as a message in a headless chat too
        return send(s, `/effort ${m.level}`); // slash
      },
      'openrouter-key': async m => {
        saveOrKey(m.key || '');
        reply({ t: 'models', harness: 'openrouter', ...(await modelList('openrouter')) });
        tellPi();
      },
      // The API key of an agent with no sign-in (AGENT_KEYS): the sign-in sheet of the app asks for it.
      'agent-key': async m => {
        try { saveAgentKey(String(m.id), String(m.key || '')); reply({ t: 'agent-key', id: m.id, ok: true }); }
        catch (e) { reply({ t: 'agent-key', id: m.id, ok: false, error: e.message }); }
        reply({ t: 'agents', list: await agentList() });
      },
      'go-key': async m => {
        saveGoKey(m.key);
        reply({ t: 'models', harness: 'opencode', ...(await modelList('opencode')) });
      },
      // A session that already exited gets the same answer: the app drops the row in both cases.
      kill: async m => {
        if (await hostedNow(m.session)) { await (await host()).request('kill', { id: m.session }).catch(() => {}); sessionsCache = null; }
        else await tmux('kill-session', '-t', `=${m.session}`).catch(() => {});
        forgetOpen(m.session);
        forgetSession(m.session);
        respawned(m.session);
        reply({ t: 'killed', session: m.session }); setTimeout(() => reapAll(true), 1500); },
    };

    ws.on('message', async (raw, isBinary) => {
      metricMsgs++;
      if (isBinary) { watchActive(); return term?.write(raw.toString('utf8')); } // keys from the terminal view
      let m;
      try { m = JSON.parse(raw); } catch { return reply({ t: 'error', error: 'bad json' }); }
      if (!m || typeof m !== 'object' || Array.isArray(m)) return reply({ t: 'error', error: 'bad message' });
      // The services CLI: a request without `req` comes from the CLI, an answer with `req` comes from the app.
      if (m.t === 'svc') {
        if (m.req != null) {
          const w = svcWait.get(m.req);
          if (w) { svcWait.delete(m.req); clearTimeout(w.timer); w.reply({ ...m, t: 'svc-res' }); }
          return;
        }
        const req = ++svcSeq;
        const timer = setTimeout(() => {
          svcWait.delete(req);
          reply({ t: 'svc-res', req, ok: false, error: 'The app did not answer. Open mtty and try again.' });
        }, 20000); // the app answers when the service really started or stopped: a stop can wait 5 s, a restart 10 s
        svcWait.set(req, { reply, timer });
        for (const c of clients) if (c !== reply) c({ t: 'svc', req, cmd: m.cmd, id: m.id, lines: m.lines });
        return;
      }
      // mtty-api: the same way as the services CLI. The app does the call and answers once.
      if (m.t === 'api') {
        if (m.req != null) {
          const w = apiWait.get(m.req);
          if (w) { apiWait.delete(m.req); clearTimeout(w.timer); w.reply({ ...m, t: 'api-res' }); }
          return;
        }
        // delegate runs inside mttyd, not in the app: `mtty-api mcp` (stdio) needs the same route as the HTTP MCP server.
        if (m.cmd === 'delegate') {
          const sess = /^[\w.-]{1,80}$/.test(m.session || '') ? m.session : '';
          runDelegateMcp(m.text, sess).then(r => reply({ ...r, t: 'api-res' }));
          return;
        }
        const req = ++apiSeq;
        const timer = setTimeout(() => {
          apiWait.delete(req);
          reply({ t: 'api-res', req, ok: false, error: 'The app did not answer. Open mtty and try again.' });
        }, m.cmd === 'dialog' ? 310000 : 18000); // location waits up to 8 s for a fix; dialog up to 5 minutes for the user
        apiWait.set(req, { reply, timer });
        // from: the agent that asks (MCP); session: its chat. The app names both when the call asks the user or reads the location.
        const from = String(m.from || '').slice(0, 40), session = /^[\w.-]{1,80}$/.test(m.session || '') ? m.session : '';
        for (const c of clients) if (c !== reply) c({ t: 'api', req, cmd: m.cmd, text: m.text, from, session });
        return;
      }
      // mtty-run: the same way. The app streams lines back ({line}, then {done}); the CLI closing the link cancels it.
      if (m.t === 'run') {
        if (m.req != null) {
          const w = runWait.get(m.req);
          if (w) {
            clearTimeout(w.timer);
            if (m.done) runWait.delete(m.req); else w.timer = w.idle();
            w.reply({ ...m, t: 'run-res' });
          }
          return;
        }
        const app = [...clients].filter(c => c !== reply);
        if (!app.length) return reply({ t: 'run-res', done: true, code: 3, error: 'The app did not answer. Open mtty and try again.' });
        const req = ++runSeq;
        // The app may never answer (it closed, or hangs): a quiet run ends after 15 minutes.
        const idle = () => setTimeout(() => {
          if (!runWait.delete(req)) return;
          for (const c of clients) c({ t: 'run', req, cancel: true });
          reply({ t: 'run-res', req, done: true, code: 3, error: 'The app did not answer.' });
        }, 15 * 60 * 1000);
        runWait.set(req, { reply, idle, timer: idle() });
        ws.once('close', () => {
          clearTimeout(runWait.get(req)?.timer);
          if (!runWait.delete(req)) return;
          for (const c of clients) c({ t: 'run', req, cancel: true });
        });
        for (const c of app) c({ t: 'run', req, op: m.op, distro: m.distro, command: m.command, what: m.what });
        return;
      }
      const h = Object.hasOwn(handlers, m.t) ? handlers[m.t] : null; // not "constructor" or "toString"
      if (!h) return reply({ t: 'error', id: m.id, error: `unknown message: ${m.t}` });
      try { await h(m); } catch (e) { if (!expectedError(e, m.t)) logError(`${m.t} failed`, e); reply({ t: 'error', id: m.id, error: e.message }); }
      if (ACTIONS.has(m.t)) poke();
    });
    ws.on('close', () => { dictation.end(); liveVoice?.stop(); liveVoice = null; clients.delete(reply); pokes.delete(statusTick); clearInterval(tick); detach(); if (feed) chatFeedLeave(session, reply); feed = null; });
  });
  ensureNpmPrefix();
  ensureGitDefaults();
  ensureTools();
  ensureDesktopShell();
  ensureFastCommand();
  wss.on('listening', () => console.log(`mttyd on ws://127.0.0.1:${PORT}, token in ${join(CONF, 'token')}`));
}

// The daemon starts only when node runs this file. A test imports it (in a HOME of its own) for its functions.
const MAIN = !!process.argv[1] && realpathSync(process.argv[1]) === fileURLToPath(import.meta.url);
if (MAIN) {
  installSvcCli();
  installModuleCli();
  await setup();
  // The services CLI finds mttyd by this file: a shell may have no MTTY_PORT.
  writeFileSync(join(CONF, 'mttyd.port'), String(PORT));
  // One port file: a file of the older daemon name goes (the mtty-* commands read this one).
  for (const f of safeList(CONF)) if (f.endsWith('.port') && f !== 'mttyd.port') rmSync(join(CONF, f), { force: true });
  watchProjects();
  watchSessions();
  // /tmp: a minute after the start, then every hour (tmpclean.js).
  setTimeout(() => tmpClean(TMP_AGE_IDLE, 'hourly'), 60_000).unref?.();
  setInterval(() => tmpClean(TMP_AGE_IDLE, 'hourly'), 3600_000).unref?.();
  fakeProcLive();
  // The official node build starts 3-4 times faster than the distribution's (fastnode.js). Two minutes after the start, so
  // the download does not slow the first screens; once, then only after a failure.
  setTimeout(() => ensureFastNode({ mark: join(CONF, 'fastnode'), log: m => console.log(m) }).catch(e => console.log(`fastnode: ${e.message}`)), 120_000).unref?.();
  setInterval(metricTick, 60_000).unref?.();
  process.on('exit', () => metrics.flush());
  process.once('SIGTERM', () => process.exit(0)); // the exit handlers run (by default SIGTERM ends node with none)
  setTimeout(procRules, 5000).unref?.();
  setInterval(procRules, 30_000).unref?.();
  serve(token());
  restoreOpenSessions();
}

export { headlessFor, headlessSync };
