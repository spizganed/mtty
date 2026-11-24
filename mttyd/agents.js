// The feature table of each kind of agent (D2 of docs/audits/2026-11-15-agent-parity.md). Pure data, no I/O.
// Each part is a value that says how mttyd does it for that agent, or unsupported(reason). A part that differs between the
// terminal (TUI) and chat only is { terminal, chat }. There is no default: a kind must name every part (agents.test.js checks it).
// server.js dispatches on these values (adapterOf), and the app gets the `caps` booleans from them.
// Was: a name check in each function, and an agent with no branch took the Claude Code path.

/** The parts of an adapter. */
export const PARTS = ['terminal', 'chat', 'conversation', 'live', 'switchTo', 'subagents', 'attach', 'stop', 'setModel', 'setEffort', 'slash', 'history', 'resume'];

/** A part that the agent does not have, with the reason (the error text of a request for it). */
export const unsupported = reason => Object.freeze({ unsupported: String(reason) });
export const isUnsupported = v => !!v && typeof v === 'object' && typeof v.unsupported === 'string';

const both = (terminal, chat) => ({ terminal, chat });
const NO_CHAT = unsupported('This agent has no chat-only mode');
const NO_TUI = unsupported('DeepSeek Harness has no terminal');
const ACP_TUI_STORE = unsupported('This agent writes no chat that mttyd can read in its terminal');
const ACP_STOP = both('Escape', 'interrupt');

// An ACP agent in chat only: acp-bridge.mjs. Its terminal (if it has one) is a plain TUI. [store]: the store of the chat in chat
// only: 'bridge' is the transcript that the bridge writes (the agent has no store that mttyd can read).
// [effort]: the agent has an ACP thinking level (configOptions category thought_level) in chat only. Checked live for Antigravity only.
const acp = (name, { tui = true, store = 'bridge', subagents, tuiStore = ACP_TUI_STORE, switchTo, tuiResume, effort = false } = {}) => ({
  terminal: tui ? true : NO_TUI,
  chat: true,
  conversation: both(tui ? tuiStore : NO_TUI, store),
  live: both(unsupported(`${name} shows no live text in its terminal`), 'stream'),
  switchTo: switchTo || both(unsupported(`${name} has no shared chat between chat only and the terminal`), unsupported(`${name} has no shared chat between the terminal and chat only`)),
  subagents: subagents || unsupported(`${name} has no subagents that mttyd can read`),
  attach: { terminal: tui ? 'mention' : NO_TUI, chat: 'path' },
  stop: tui ? ACP_STOP : both(NO_TUI, 'interrupt'),
  setModel: both(tui ? 'slash' : NO_TUI, 'control'),
  setEffort: effort ? both(unsupported(`Set the thinking level of ${name} in its terminal`), 'control') : unsupported(`${name} has no effort level`),
  slash: true,
  history: true,
  resume: both(tuiResume || (tui ? unsupported(`${name} resumes a chat only in chat only mode`) : NO_TUI), 'acp'),
});

// pi and Oh My Pi. Chat only runs `--mode rpc` through pi-rpc-bridge.mjs on the same session folder: one store for both modes.
const PI = {
  terminal: true,
  chat: true,
  conversation: both('pi', 'pi'),
  live: both('pi-socket', 'stream'),
  switchTo: both('resume', 'resume'),
  subagents: 'pi',
  attach: both('mention', 'path'),
  stop: both('Escape', 'interrupt'),
  setModel: both('slash', 'control'),
  setEffort: both('pi', 'control'),
  slash: true,
  history: true,
  resume: both('pi', 'pi'),
};

const PLAIN = reason => ({
  terminal: true,
  chat: NO_CHAT,
  conversation: unsupported(reason),
  live: unsupported(reason),
  switchTo: unsupported(reason),
  subagents: unsupported(reason),
  attach: both('mention', NO_CHAT),
  stop: unsupported(reason),
  setModel: unsupported(reason),
  setEffort: unsupported(reason),
  slash: unsupported(reason),
  history: unsupported(reason),
  resume: unsupported('This harness cannot resume a chat yet'),
});

export const AGENT_PARTS = {
  claude: {
    terminal: true,
    chat: true,
    conversation: both('claude', 'claude'),
    live: both('screen', 'stream'),
    switchTo: both('resume', 'resume'),
    subagents: 'claude',
    attach: both('paste', 'base64'),
    stop: both('Escape', 'interrupt'),
    setModel: both('slash', 'control'),
    setEffort: both('slash', 'slash'),
    slash: true,
    history: true,
    resume: both('claude', 'claude'),
  },
  codex: {
    terminal: true,
    chat: true,
    conversation: both('codex', 'codex'),
    live: both(unsupported('Codex shows no live text in its terminal'), 'stream'),
    // switchTo is { terminal: the way to the terminal, chat: the way to chat only }. 'resume': the other mode resumes the
    // conversation id (switchInterface in server.js).
    switchTo: both('resume', 'resume'),
    // spawn_agent: the output names the thread of the child, which has its own rollout (codexSubagent in server.js).
    subagents: 'codex',
    attach: both('paste', 'path'),
    stop: both('Escape', 'interrupt'),
    setModel: both('codex-tui', 'control'),
    setEffort: both('codex-tui', 'control'),
    slash: true,
    history: true,
    resume: both('codex', 'codex'),
  },
  opencode: {
    terminal: true,
    chat: true,
    conversation: both('opencode', 'opencode'),
    live: both('db', 'stream'),
    switchTo: both('resume', 'resume'),
    subagents: 'opencode',
    attach: both('paste', 'path'),
    stop: both('Escape', 'interrupt'),
    setModel: both('opencode-tui', 'control'),
    setEffort: both('opencode-tui', 'control'),
    slash: true,
    history: true,
    resume: both('opencode', 'opencode'),
  },
  pi: PI,
  hermes: acp('Hermes', { tuiStore: 'hermes', store: 'hermes', subagents: 'hermes', switchTo: both('resume', 'resume'), tuiResume: 'hermes' }),
  // agy --conversation resumes an ACP session in the terminal; the conversation of a terminal window comes from its index.
  antigravity: acp('Antigravity', { subagents: 'agy', effort: true, switchTo: both('resume', 'resume'), tuiResume: 'agy', tuiStore: 'agy' }),
  cursor: acp('Cursor'),
  grok: acp('Grok', { effort: true }),
  deepseek: acp('DeepSeek', { tui: false }),
  shell: PLAIN('A shell is not an agent'),
  custom: PLAIN('mttyd does not know this harness: it runs as harness.json says'),
};

/** The kinds that are known by their harness name. The others come from the command (Claude Code, pi) or are custom. */
export const NAMED_KINDS = ['codex', 'opencode', 'hermes', 'antigravity', 'cursor', 'grok', 'deepseek', 'shell'];

/** The value of [part] of [kind] in [mode] ('terminal' or 'chat'; null: the part as a whole). Can be unsupported(...). */
export function partOf(kind, part, mode = null) {
  const parts = AGENT_PARTS[kind] || AGENT_PARTS.custom;
  if (!Object.hasOwn(parts, part)) throw new Error(`unknown part: ${part}`);
  const v = parts[part];
  if (mode && v && typeof v === 'object' && !isUnsupported(v)) return v[mode] ?? unsupported(`No ${part} in ${mode} mode`);
  return v;
}

/** Like partOf, but throws the reason of an unsupported part. */
export function need(kind, part, mode = null) {
  const v = partOf(kind, part, mode);
  if (isUnsupported(v)) throw new Error(v.unsupported);
  return v;
}

const has = (kind, part, mode) => {
  const v = partOf(kind, part, mode);
  if (isUnsupported(v)) return false;
  if (mode || !v || typeof v !== 'object') return true;
  return Object.values(v).some(x => !isUnsupported(x));
};

/**
 * The capability booleans of the protocol (`caps` of a session and of an agent). [mode]: 'terminal' or 'chat' for a running
 * session (a switch then means: to the other mode), null for the agent as a whole. A missing key means false in the app.
 */
export function capsOf(kind, mode = null) {
  const other = mode === 'chat' ? 'terminal' : 'chat';
  return {
    chat: has(kind, 'chat'),
    terminal: has(kind, 'terminal'),
    // mttyd reads the chat of a terminal window (the chat view of the old way in the app).
    terminalChat: has(kind, 'conversation', 'terminal'),
    switch: mode ? has(kind, 'switchTo', other) && has(kind, other) : has(kind, 'switchTo'),
    attach: has(kind, 'attach', mode),
    model: has(kind, 'setModel', mode),
    effort: has(kind, 'setEffort', mode),
    subagents: has(kind, 'subagents'),
    history: has(kind, 'history'),
    resume: has(kind, 'resume', mode),
    slash: has(kind, 'slash'),
    stop: has(kind, 'stop', mode),
  };
}
