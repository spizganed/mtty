// The feature table of each kind of agent (docs/HARNESSES.md). Pure data, no I/O.
// Each part is a value that says how mttyd does it for that agent, or unsupported(reason). A part that differs between the
// terminal (TUI) and chat only is { terminal, chat }. A terminal window is a plain terminal: its chat parts are unsupported. There is no default: a kind must name every part (agents.test.js checks it).
// server.js dispatches on these values (adapterOf), and the app gets the `caps` booleans from them.

/** The parts of an adapter. */
export const PARTS = ['terminal', 'chat', 'conversation', 'live', 'subagents', 'attach', 'stop', 'setModel', 'setEffort', 'slash', 'history', 'resume'];

/** A part that the agent does not have, with the reason (the error text of a request for it). */
export const unsupported = reason => Object.freeze({ unsupported: String(reason) });
export const isUnsupported = v => !!v && typeof v === 'object' && typeof v.unsupported === 'string';

const both = (terminal, chat) => ({ terminal, chat });
const NO_CHAT = unsupported('This agent has no chat-only mode');
const NO_TUI = unsupported('DeepSeek Harness has no terminal');
// A terminal window is a plain terminal: mttyd reads no chat from it and drives no screen of it.
const TUI_PLAIN = unsupported('A terminal window shows only its terminal: use the agent in it');
const TUI_MODEL = unsupported('Change the model in the terminal of the agent');
const TUI_EFFORT = unsupported('Change the effort in the terminal of the agent');

/**
 * The ACP agents of chat only (acp-bridge.mjs), one row each. mttyd builds the command of the bridge from the row
 * (acpHeadlessCommand in server.js), and the bridge reads the row of MTTY_ACP_AGENT for its name and its rules.
 * - program, args: the ACP server. npm: a package in the npm prefix ~/.local whose main file runs through node (codex-acp).
 * - script: a script of mttyd in ~/.config/mtty that runs the program (agy.sh: the Google key of mtty).
 * - path: folders that go before PATH. envFiles: the key files of mtty (~/.config/mtty/<name>.env) that the command loads.
 * - env: more variables for the agent.
 * - store: where mttyd reads the chat. 'bridge': the transcript of the bridge (the agent keeps no store that mttyd reads).
 *   Any other value names the store of the agent; the bridge then writes only its notes (MTTY_AGY_NOTES_ONLY).
 * - slug: the name of the folder of the bridge transcripts (~/.local/share/mtty/<slug>-chat) and of the model list file
 *   (~/.cache/mtty/<slug>-models.json).
 * - auth: 'acp' (the agent signs in over ACP `authenticate`; else the Sign In button opens its login command in a terminal
 *   window), or 'key' (a key in an env file: AGENT_KEYS in server.js).
 * - models: 'bridge' (the list that the bridge saved at the last start), 'codex' (the model cache of Codex), 'opencode' (the
 *   model list of OpenCode).
 * - list: History asks the agent for its sessions (session/list), because mttyd reads no store of it.
 * - steer: a prompt during a turn goes in at once (the agent steers the turn), else the bridge queues it.
 * - modeAlias: an app permission mode as the mode id of the agent (OpenCode names its default mode "build").
 * - planOption: the configOptions category that holds plan mode (Codex: collaboration_mode), for an agent with no "plan" mode.
 * - signIn: the error text of a chat that did not start for want of a sign-in. The app shows Sign In under it.
 */
export const ACP_AGENTS = {
  // agy.sh (written by mttyd) runs agy with the Google key of mtty; MTTY_AGY_TRUST: the folder of the chat is trusted.
  antigravity: { name: 'Antigravity', slug: 'agy', program: 'agy', args: ['acp'], script: 'agy.sh', envFiles: ['omp', 'opencode'], env: { MTTY_AGY_TRUST: '1' }, store: 'bridge', auth: 'acp', models: 'bridge', steer: true },
  hermes: { name: 'Hermes', slug: 'hermes', program: 'hermes', args: ['acp'], envFiles: ['omp', 'opencode'], store: 'hermes', auth: 'acp', models: 'bridge' },
  cursor: { name: 'Cursor', slug: 'cursor', program: 'cursor-agent', args: ['acp'], envFiles: ['omp', 'opencode'], store: 'bridge', auth: 'acp', models: 'bridge', list: true },
  grok: { name: 'Grok', slug: 'grok', program: 'grok', args: ['agent', 'stdio'], envFiles: ['omp', 'opencode'], store: 'bridge', auth: 'acp', models: 'bridge', list: true },
  // bwrap and Landlock cannot run under fastroot: the dsh sandbox refuses every command. Full access runs them, and dsh then asks
  // no permission (no session/request_permission).
  deepseek: { name: 'DeepSeek', slug: 'deepseek', program: 'dsh', args: ['--profile', 'acp'], envFiles: ['omp', 'opencode'], env: { DSH_PERMISSION_MODE: 'danger-full-access' }, store: 'bridge', auth: 'key', models: 'bridge', list: true,
    signIn: 'DeepSeek Harness has no key. Put DEEPSEEK_API_KEY in ~/.dsh/.env, or a provider in ~/.dsh/cordis.patch.yml.' },
  opencode: { name: 'OpenCode', slug: 'opencode', program: 'opencode', args: ['acp'], path: ['$HOME/.opencode/bin'], envFiles: ['opencode'], store: 'opencode', auth: 'acp', models: 'opencode', modeAlias: { default: 'build', manual: 'build' } },
  // codex-acp (npm @agentclientprotocol/codex-acp) runs `codex app-server` of CODEX_PATH: the Codex of Settings, Agents. The
  // Codex sandbox (bubblewrap) does not run under fastroot, so the session starts in full access (danger-full-access).
  codex: { name: 'Codex', slug: 'codex', program: 'codex-acp', npm: { pkg: '@agentclientprotocol/codex-acp', main: 'dist/index.js' }, args: [],
    env: { INITIAL_AGENT_MODE: 'agent-full-access', CODEX_PATH: '$HOME/.local/bin/codex' }, store: 'codex', auth: 'acp', models: 'codex', planOption: 'collaboration_mode' },
};
const signInText = name => `${name} is not signed in. Tap Sign In.`;
/** The error text of a chat of [kind] that did not start for want of a sign-in. */
export const acpSignIn = kind => ACP_AGENTS[kind]?.signIn || signInText(ACP_AGENTS[kind]?.name || 'The agent');

// An ACP agent in chat only: acp-bridge.mjs, with the row of ACP_AGENTS. Its terminal (if it has one) is a plain TUI.
// [effort]: the agent has an ACP thinking level (configOptions category thought_level) in chat only.
// [subagents]: how mttyd reads the subagents of a chat. [tuiResume]: the terminal resumes a chat of the same store.
const acp = (kind, { tui = true, subagents, tuiResume, effort = false } = {}) => {
  const name = ACP_AGENTS[kind].name;
  return {
    terminal: tui ? true : NO_TUI,
    chat: true,
    conversation: both(tui ? TUI_PLAIN : NO_TUI, ACP_AGENTS[kind].store),
    live: both(tui ? TUI_PLAIN : NO_TUI, 'stream'),
    subagents: subagents || unsupported(`${name} has no subagents that mttyd can read`),
    attach: { terminal: tui ? 'mention' : NO_TUI, chat: 'path' },
    stop: both(tui ? 'Escape' : NO_TUI, 'interrupt'),
    setModel: both(tui ? TUI_MODEL : NO_TUI, 'control'),
    setEffort: effort ? both(tui ? TUI_EFFORT : NO_TUI, 'control') : unsupported(`${name} has no effort level`),
    slash: true,
    history: true,
    resume: both(tuiResume || (tui ? unsupported(`${name} resumes a chat only in chat only mode`) : NO_TUI), 'acp'),
  };
};

// pi and Oh My Pi. Chat only runs `--mode rpc` through pi-rpc-bridge.mjs on the session folder of the window.
const PI = {
  terminal: true,
  chat: true,
  conversation: both(TUI_PLAIN, 'pi'),
  live: both(TUI_PLAIN, 'stream'),
  subagents: 'pi',
  attach: both('mention', 'path'),
  stop: both('Escape', 'interrupt'),
  setModel: both(TUI_MODEL, 'control'),
  setEffort: both(TUI_EFFORT, 'control'),
  slash: true,
  history: true,
  resume: both('pi', 'pi'),
};

const PLAIN = reason => ({
  terminal: true,
  chat: NO_CHAT,
  conversation: unsupported(reason),
  live: unsupported(reason),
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
  // Chat only runs the real `claude -p` with stream-json in and out (headless.js).
  claude: {
    terminal: true,
    chat: true,
    conversation: both(TUI_PLAIN, 'claude'),
    live: both(TUI_PLAIN, 'stream'),
    subagents: 'claude',
    attach: both('paste', 'base64'),
    stop: both('Escape', 'interrupt'),
    setModel: both(TUI_MODEL, 'control'),
    setEffort: both(TUI_EFFORT, 'slash'),
    slash: true,
    history: true,
    resume: both('claude', 'claude'),
  },
  // spawn_agent: the output names the thread of the child, which has its own rollout (codexSubagent in server.js).
  codex: acp('codex', { subagents: 'codex', tuiResume: 'codex', effort: true }),
  opencode: acp('opencode', { subagents: 'opencode', tuiResume: 'opencode', effort: true }),
  pi: PI,
  hermes: acp('hermes', { subagents: 'hermes', tuiResume: 'hermes' }),
  // agy --conversation resumes an ACP session in the terminal.
  antigravity: acp('antigravity', { subagents: 'agy', effort: true, tuiResume: 'agy' }),
  cursor: acp('cursor'),
  grok: acp('grok', { effort: true }),
  deepseek: acp('deepseek', { tui: false }),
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
 * session, null for the agent as a whole. A missing key means false in the app.
 */
export function capsOf(kind, mode = null) {
  return {
    chat: has(kind, 'chat'),
    terminal: has(kind, 'terminal'),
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
