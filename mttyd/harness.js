// What each kind of agent (harness) can do. A harness is a tmux window name and the command it runs. Its kind comes from the
// name or the command: Claude Code runs "claude" (also for accounts and OpenRouter), Oh My Pi runs omp.sh, pi runs pimono.sh,
// the rest are known by name (agents.js, NAMED_KINDS). agents.js holds the feature table of each kind.
import { AGENT_PARTS, NAMED_KINDS, isUnsupported } from './agents.js';

/** The agents that have a chat-only mode, from the feature table. Used in error texts. */
const CHAT_NAMES = { claude: 'Claude Code', codex: 'Codex', opencode: 'OpenCode', pi: 'pi, Oh My Pi', antigravity: 'Antigravity', hermes: 'Hermes', cursor: 'Cursor', grok: 'Grok', deepseek: 'DeepSeek' };
export const HEADLESS_NOTE = `Only ${Object.entries(CHAT_NAMES).filter(([k]) => !isUnsupported(AGENT_PARTS[k].chat)).map(([, n]) => n).join(', ')} have a chat-only mode`;

/** [commands] is a function that returns the table of harness name to command. It can change at run time. */
export function createHarnesses(commands) {
  const command = name => commands()[name] || '';
  // pi and Oh My Pi (a fork of pi) share the bridge extension, the session files and the chat reader.
  const isPi = name => /\b(omp|pimono)\.sh\b/.test(command(name));
  const isClaude = name => /\bclaude\b/.test(command(name));
  /** The kind of a harness: a key of AGENT_PARTS. A name that mttyd does not know is "custom", never Claude Code. */
  const kindOf = name => (NAMED_KINDS.includes(name) ? name : isClaude(name) ? 'claude' : isPi(name) ? 'pi' : 'custom');
  const can = (name, part) => !isUnsupported(AGENT_PARTS[kindOf(name)][part]);
  return {
    isPi,
    isClaude,
    kindOf,
    /** Chat only (headless): Claude Code runs `claude -p`, the others run through their bridges. */
    headlessCapable: name => can(name, 'chat'),
    /** The app can show the chat of the window: the agent has a store or a stream that mttyd reads. */
    hasChat: name => !!name && can(name, 'conversation'),
  };
}

/**
 * The command of a terminal Antigravity window: [base] (agy.sh) with `--conversation <id>` (a conversation of the terminal or an
 * ACP session id: the same store) and the mode and the thinking level of the app. Throws on a bad id.
 */
export function agyTerminalCommand(base, { resume, model, mode, effort } = {}) {
  if (resume && !/^[\w-]{1,80}$/.test(resume)) throw new Error('bad session id');
  if (model && !/^[\w./:-]{1,80}$/.test(model)) throw new Error('bad model');
  const flags = [
    resume && `--conversation ${resume}`,
    model && `--model ${model}`,
    mode === 'bypassPermissions' ? '--dangerously-skip-permissions' : { acceptEdits: '--mode accept-edits', plan: '--mode plan', auto: '--mode auto' }[mode],
    ['low', 'medium', 'high', 'xhigh', 'max'].includes(effort) && `--effort ${effort}`,
  ].filter(Boolean);
  // A resumed conversation ran in this folder before (chat only trusts the folder at its start): agy.sh trusts it, so the
  // terminal does not stop at the trust question of agy.
  const cmd = resume ? `MTTY_AGY_TRUST=1 ${base}` : base;
  return flags.length ? `${cmd} ${flags.join(' ')}` : cmd;
}
