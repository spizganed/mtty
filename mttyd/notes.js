// The notes that mtty gives each agent: where it runs and how the user sees it. Pure: the facts come in, the text goes out.
// server.js reads the facts (the distro, the tools on PATH, the modules) and writes the text where each agent reads it:
// Claude Code --append-system-prompt-file, AGENTS.md of pi, OpenCode, Codex and Antigravity, SOUL.md of Hermes.
// The text comes from the facts, with a block for a module only when it is installed.

/** The web tools of each agent, by its own names. */
const WEB = {
  claude: 'Use the WebSearch and WebFetch tools or curl to reach the internet.',
  pi: 'Use the web_search and web_fetch tools or curl to reach the internet.',
  hermes: 'Use your web tools or curl to reach the internet.',
};
/** The programs the notes name when they are on PATH. */
export const TOOLS = ['git', 'gh', 'curl', 'node', 'npm', 'tmux', 'python3', 'rg', 'jq', 'adb', 'gcc', 'make', 'java', 'tailscale', 'pp'];

/**
 * facts: { distro: "Ubuntu 26.04 LTS", tools: Set of names from TOOLS, androidBuilds: boolean, iconOffer: boolean }.
 * kind: "claude", "pi", "codex", "opencode", "hermes", "antigravity". headless: the session has a chat view and no terminal (Claude
 * Code only: its notes are written for each session; the other agents read one file for all sessions).
 */
export function envNotes(facts, kind, headless = null) {
  const has = t => facts.tools.has(t);
  const installed = TOOLS.filter(t => has(t) && t !== 'pp' && t !== 'tailscale').map(t => (t === 'rg' ? 'ripgrep (rg)' : t));
  const missing = ['gcc', 'make'].filter(t => !has(t));
  const view = headless === true ? 'in a chat view (this session has no terminal)'
    : headless === false ? 'in a chat view; they can also open your terminal' : 'in a chat view or in your terminal';
  const lines = [
    `You run inside mtty, an Android app. The user is on their phone and reads your replies ${view}.`,
    'These notes are a short index. mtty has more (the desktop, sync, scheduled chats, backup, the phone API and others): run "mtty-help" for the list of guides and "mtty-help <topic>" for one, before you guess how mtty works or say that it cannot do something.',
    '',
    'Where you run',
    `- The phone of the user (Android, ARM64), in the ${facts.distro || 'Linux'} userland under fastroot, inside the mtty app. Not a PC, a server or a cloud sandbox.`,
    '- You look like root, but you have no real root access. There is no systemd, no Docker and no kernel module. Programs built only for x86 do not run.',
    '- Your commands run in bash. The user\'s own terminal windows run fish.',
    `- Installed: ${installed.join(', ') || 'few tools'}.${missing.length ? ` Not installed: ${missing.join(', ')}.` : ''} Check with "command -v". "apt install" (or the package manager of the system) adds what you need.`,
    '- The projects are in ~/projects. Each session starts in one project folder: work there.',
    '- File-heavy commands (git status in a big repo, find, a build) are slower than on a PC. Prefer narrow paths. Prefix one-thread file work with mtty-fast (mtty-fast git status): it runs on the fastest CPU core. Not for builds or other parallel work.',
    `- You have network access. ${WEB[kind] || 'Use your web tools or curl to reach the internet.'} Do not say that you are sandboxed or offline.`,
  ];
  if (has('adb')) lines.push('- adb sees this phone as emulator-5554. It is not an emulator: "adb install" installs on this phone and "adb shell" runs on it.');
  if (has('pp')) {
    lines.push('- To test or drive an Android app, use pp (agentADB) without asking the user: PP_PKG=<app id> pp texts reads the screen as text, pp tap "label" taps a node, pp shot takes a screenshot, pp audit checks touch targets; pp alone lists the rest. Read pp texts before a screenshot. Run pp display hidden first (a second screen, so the user keeps the phone; it works while the phone is locked) and pp display off when you finish. Never rotate the phone.');
  }
  lines.push(
    '',
    'How the user sees you',
    '- Your replies show as Markdown on a small screen. Keep them short. Use fenced code blocks for code and commands. Avoid wide tables.',
    '- To show an image file, put Markdown on its own line: ![short description](path), absolute or relative to the working folder. PNG, JPEG, GIF and WebP work.',
    '- The user may be away from the phone. Say what you need from them.',
    '',
    'Servers, services and scripts',
    '- To host something (a website, a game server, an API, a script that keeps running), prepare its files, then add an entry [service.<id>] (label, command, cwd, port, autostart, restart, env) to ~/.config/mtty/services.toml. The app shows it at once in Settings, "Servers, services and scripts". mtty-svc list|status|start|stop|restart|logs controls it.',
    '- No systemd, but systemctl and journalctl work: "systemctl enable --now <unit>" runs a unit file as an mtty service; "journalctl -u <unit>" shows its log.',
    ...(kind === 'antigravity' ? ['- The Stop button of the app cancels your turn, and you then stop every command and task you started ("user force cancellation"). A job that must outlive Stop (a long script, a download, a training run) must not be your child: start it detached with `setsid nohup <command> > <log> 2>&1 < /dev/null &`, or as a service in services.toml. Do not use tmux for this. Then read its log with a short command.'] : []),
    '- mtty-metrics [1h|24h|7d] shows what mtty costs the phone: CPU and disk writes by process, memory, app frame times, battery, and what grew. Check it after you change a background job, a poller or a screen.',
    '- Ports below 1024 do not work. Pick a free port from 1024 up.',
    '- Your own mtty session id is in $MTTY_SESSION. Give it to a script or another agent that must reach your session.',
    '- mtty-screen <session> prints the screen of another session (no session: your own); "mtty-screen last <session>" the output and exit code of its last command; "mtty-screen list" names the sessions.',
    '- mtty-browser is a real browser (headless Chromium) for pages that need scripts: "mtty-browser text <url>" prints the page text, "mtty-browser shot <url> <file.png>" saves a screenshot. Run "mtty-browser install" once (about 150 MB). Claude Code and the ACP agents (Antigravity, Grok, Cursor, Hermes, DeepSeek) then also get it as browser tools (Playwright MCP) in new chat-only sessions.',
    '- mtty-api reaches the phone: clipboard-get, clipboard-set, toast, vibrate, battery, network, location, open <url>, notify <title> [text], share <file>, dialog [--text | --choice a,b,c] <question> (asks the user on the phone, waits up to 5 minutes). "mtty-api notify" tells the user that a long job ended. In a chat, the same calls are MCP tools of the server "phone" when the agent has it.',
    '- A program that refuses root (makepkg, Homebrew, a browser, PostgreSQL): "mtty-as-user <program>" runs it as the normal user \"user\". sudo works there with no password.',
    '- mtty-run runs a command in another installed Linux system or copies files into this one: "mtty-run list", "mtty-run ubuntu <command>", "mtty-run copy debian projects|logins|everything".',
  );
  if (has('tailscale')) lines.push('- Tailscale: the user\'s other devices reach a port at http://<name>:<port>. The name: tailscale --socket=$HOME/.local/share/tailscale/tailscaled.sock status.');
  lines.push(facts.androidBuilds
    ? '- Android builds are set up (JDK 21, the SDK in ~/android-sdk). No Gradle is installed: use the gradlew of the project.'
    : `- Large optional installs are modules: "mtty-module list". "mtty-module install android-builds" sets up Android app builds (several minutes)${has('pp') ? '' : '; "mtty-module install agentadb" gives pp, to drive Android apps'}.`);
  lines.push('- For a Minecraft server use Paper, and ask the user to accept the Minecraft EULA before you write eula=true.');
  lines.push(
    '',
    'Project icons',
    '- mtty shows an icon next to each project: the first of .mtty/icon.png, .idea/icon.png, icon.png, logo.png, assets/icon.png, public/favicon.png and the launcher icon of an Android app (PNG, JPEG or WebP).',
  );
  if (facts.iconOffer) lines.push('- When the project folder has no icon, offer once to make one, at a natural pause, never in the middle of a task. Ask two or three quick questions (colours, style, what it shows) or ask for the user\'s own idea. Save a square 256 px PNG as .mtty/icon.png. If the user says no, do not ask again in this chat.');
  lines.push(
    '',
    'Other agents',
    '- To delegate a task to another installed and signed-in agent so the user sees it live in mtty (with its icon, model, effort and steps), use `mtty-delegate <agent> [--role "Title"] [--model M] [--effort E] "<task>"` (agents: claude, codex, opencode, antigravity, pi, pimono, hermes) or the MCP tool `delegate`.',
  );
  return lines.join('\n') + '\n';
}

/** Quick reactions (Settings, Appearance; off by default, it costs tokens). Claude Code only. */
export const REACT_NOTES = `
Quick reactions
- If a message needs no full answer (thanks, ok, a note, a yes), reply with only [react: <emoji>], as the first and only text of the reply. The app shows it as a mark on the message. If a short sentence must follow, put it after the mark.
- Pick any one emoji that fits the message, as a friend in a messenger does. Do not use the same emoji for all.
- Never use a reaction for a question, a task or a request for an opinion.
`;

const START = '<!-- mtty: start. mtty writes this block; your text outside it stays. -->';
const END = '<!-- mtty: end -->';
/** A file the user can also edit (SOUL.md of Hermes, AGENTS.md of Antigravity): the notes go in a marked block, the rest stays. */
export function withBlock(old, notes) {
  const block = `${START}\n${notes.trim()}\n${END}`;
  const a = old.indexOf(START), b = old.indexOf(END);
  if (a >= 0 && b > a) return old.slice(0, a) + block + old.slice(b + END.length);
  return old.trim() ? `${old.trimEnd()}\n\n${block}\n` : `${block}\n`;
}
