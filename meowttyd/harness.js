// What each kind of agent (harness) can do. One place says it, so a new agent edits this file, not a dozen checks.
// A harness is a tmux window name and the command it runs. The kind comes from the name or the command:
// Claude Code runs "claude" (also for accounts and OpenRouter), Oh My Pi runs omp.sh, pi runs pimono.sh, the rest are known by name.

/** The chat-only mode (no terminal) exists for Claude Code, Codex, OpenCode, Antigravity, Hermes, Cursor and DeepSeek. Used in error texts. */
export const HEADLESS_NOTE = 'Only Claude Code, Codex, OpenCode, Antigravity, Hermes, Cursor and DeepSeek have a chat-only mode';

/** The agents that chat only over ACP (acp-bridge.mjs). */
const ACP = new Set(['antigravity', 'hermes', 'cursor', 'deepseek']);

/** [commands] is a function that returns the table of harness name to command. It can change at run time. */
export function createHarnesses(commands) {
  const command = name => commands()[name] || '';
  // pi and Oh My Pi (a fork of pi) share the bridge extension, the session files and the chat reader.
  const isPi = name => /\b(omp|pimono)\.sh\b/.test(command(name));
  const isClaude = name => /\bclaude\b/.test(command(name));
  return {
    isPi,
    isClaude,
    /** Chat only (headless): Claude Code runs `claude -p`, Codex and OpenCode run through their bridges. */
    headlessCapable: name => isClaude(name) || name === 'codex' || name === 'opencode' || ACP.has(name),
    /** The app can show the chat of the window: the agent writes a transcript or a stream that meowttyd reads. */
    hasChat: name => isPi(name) || isClaude(name) || name === 'codex' || name === 'opencode' || ACP.has(name),
  };
}
