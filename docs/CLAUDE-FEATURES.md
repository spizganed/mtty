# Claude Code features in MeowTTY

This is a reference for developers. It says what the chat view does for each Claude Code feature, checked against Claude Code 2.1.319. The rule: the app is native for the daily loop and
sends the rest to the terminal. A dialog the app cannot show sets `waiting` in meowttyd, and the app shows a card with "Open terminal".
`tests/claude-canary.mjs` in whiskerADB-meowtty runs a real Claude Code through the first four rows after each update.

## Native in the app

| Feature | Source of the data | Notes |
|---|---|---|
| Permission requests (Bash, Edit, Write, MCP tools) | `PermissionRequest` hook (`hook.mjs`) | Yes, No, and the "always allow" choices of Claude Code |
| Questions (`AskUserQuestion`) | same hook | A form: one choice, many choices, typed answer |
| A dialog with no card | `Notification` hook, dialog footer on the screen | The card says Claude Code waits and offers the terminal and a report |
| Slash command hints | `claude -p` init message, cached 12 h | Descriptions come from skill files and a short list |
| History and resume | chat files, titles as in `/resume` | |
| Chat, tool cards, thinking, images | transcript file | The reply streams from the screen until the transcript has it |
| Model, effort, permission mode | status line JSON, the screen (mode line) | Mode change sends Shift+Tab |
| Usage screen and cache bar | status line JSON (`rate_limits`, `context_window`, `prompt_cache`) | |
| Sign-in | the screen | Link, code field |
| First-run screens (theme, security notes, trust) | the screen | meowttyd answers them |
| Alerts, queue, stop | Stop hook, the screen | |

## Chat only mode

The same cards, with no terminal screen: Claude Code runs headless (`claude -p`, stream-json). Approvals and questions come from its own protocol, not from a hook. The reply streams token by token. Slash commands: `claude -p` runs `/context`, `/cost`, `/usage`, `/model`, `/effort`, `/config`, `/mcp`, `/agents`, `/output-style`, `/compact` and `/clear`, and its answer is a reply in the chat. For the rest it says "isn't available in this environment" (checked on 2.1.319), so meowttyd answers them in `meowttyd/local-commands.js`, from files and its own state: `/help`, `/status`, `/memory`, `/permissions`, `/hooks`, `/skills`, `/plugin`, `/diff`, `/export`, `/doctor`, `/plan` (sets plan mode). Others get a one-line pointer: `/rewind`, `/theme`, `/resume`, `/add-dir`, `/tasks`, `/login`, `/logout`, `/exit`, `/ide`, `/terminal-setup`, `/remote-control`. A local answer is not in the transcript: a reload of the chat drops it. `/rewind` of files needs the terminal button.

## Terminal only

Open the terminal for these. The app does not copy them.

- `/config`, `/agents`, `/permissions`, `/hooks`, `/memory`, `/doctor`, `/context`, `/export`, `/rewind`, `/status`
- The plan card (`ExitPlanMode`): a generic card from the screen shows its options, the plan text is in the terminal
- MCP dialogs and the `/mcp` list (a generic card shows the list)
- Vim mode, `Ctrl+R` history search, voice input, the background task panel, the subagent view
- `@` file mentions and `!` shell mode: the text goes in as typed, there is no picker

## Not supported

Remote Control, Channels, the IDE protocol, agent teams, the desktop and web sessions of Claude Code.

## Open

- Chat only is built (Settings, Appearance: "Chat only", on by default). The `interface` message switches one window to the terminal and back, with the same session id. Plan limits come from `rate_limit_event`.
- The `Notification` types are `permission_prompt`, `idle_prompt`, `auth_success` and `elicitation_dialog`. Only the first and the last set `waiting`.

## Chat only for Codex

`meowttyd/codex-bridge.mjs` runs `codex app-server` and speaks the Claude stream to meowttyd, so the headless code is shared. It writes a Claude-format transcript to `~/.local/share/meowtty/codex-chat/<thread id>.jsonl`. Checked on Codex 0.166 in the Dev app, with the bridge alone (a script as the client) and through meowttyd (`pt`).

| Feature | State |
|---|---|
| Reply, tool cards, thinking, context, 30-day limit | works |
| Command approval card | works (`untrusted` policy) |
| Stop (`turn/interrupt`) | ends the turn; a command that already runs (a `sleep`) keeps running |
| A message during a turn | steers the turn; during a compaction or review it waits and goes in after |
| Images | work (sent as `localImage`) |
| `/model`, `/effort`, `/status`, `/diff`, `/mcp`, `/help`, `/new`, `/resume` | answered by the bridge |
| `/compact`, `/review`, `/init` | run as Codex turns (review needs a git repo with commits) |
| Model and effort pills | take effect on the next message |
| History resume | starts chat only when Settings, Appearance, Chat only is on |
| Not signed in | the window shows "Codex is not signed in" and ends |
| Question form, file-change approval, permissions request | mapped from the schema, never run live |
| MCP forms (elicitation) | declined |
| Plan mode | not available: `turn/start` has no collaboration mode and a read-only sandbox policy did not stop a write |
| 5 h and 7 d windows | mapped, not seen (the free plan has 30 days only) |
| Terminal to chat only | no button; chat only to terminal works (`codex resume`) |
| Custom Go-plan models | gone: Codex runs its own models only |
