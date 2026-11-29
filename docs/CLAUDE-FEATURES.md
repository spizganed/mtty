# Claude Code features in mtty

What the chat view does for each Claude Code feature, checked against Claude Code 2.1.319. The app is native for the daily loop and sends the rest to the terminal. A dialog the app cannot show sets `waiting` in mttyd, and the app shows "This Needs the Terminal" with "Switch to Terminal". `mtty/tests/claude-canary.mjs` in [agentADB](https://github.com/spizganed/agentADB) runs a real Claude Code through the first four rows after each update.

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
| First-run screens (theme, security notes, trust) | the screen | mttyd answers them |
| Alerts, queue, stop | Stop hook, the screen | |

## Chat only mode

The same cards, with no terminal screen (`claude -p`, stream-json; flow in `docs/ARCHITECTURE.md`). Approvals and questions come from its own protocol, not a hook. New chats start in this mode by default (Settings, Appearance, "Chat View of Terminals (Old Way)" off). Slash commands: `claude -p` runs some itself (`/context`, `/cost`, `/usage`, `/model`, `/compact`, `/clear` and others). For the rest it says "isn't available in this environment" (checked on 2.1.319), so `mttyd/local-commands.js` answers them from files and its own state, or with a one-line pointer to the terminal. A local answer is not in the transcript: a reload drops it.

## Terminal only

Open the terminal for these. The app does not copy them.

- `/config`, `/agents`, `/permissions`, `/hooks`, `/memory`, `/doctor`, `/context`, `/export`, `/rewind`, `/status` (chat only answers some locally)
- The plan card (`ExitPlanMode`) in the terminal mode: a generic card from the screen shows its options, the plan text is in the terminal. Chat only shows "Start with this plan?" with the start of the plan (`permissionCard`)
- MCP dialogs and the `/mcp` list (a generic card shows the list)
- Vim mode, `Ctrl+R` history search, voice input, the background task panel, the subagent view
- `@` file mentions and `!` shell mode: the text goes in as typed, there is no picker

## Not supported

Remote Control, Channels, the IDE protocol, agent teams, the desktop and web sessions of Claude Code.

## Open

- The `Notification` types are `permission_prompt`, `idle_prompt`, `auth_success` and `elicitation_dialog`. Only the first and the last set `waiting`.

## Chat only for Codex

`codex-bridge.mjs` (`docs/ARCHITECTURE.md`). Checked on Codex 0.166 in the Dev app, with the bridge alone and through mttyd (`pt`).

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
| History resume | starts chat only unless Settings, Appearance, "Chat View of Terminals (Old Way)" is on |
| Not signed in | the chat shows "Codex is not signed in. Tap Sign In." with a Sign In button, and the bridge ends |
| Question form, file-change approval, permissions request | mapped from the schema, never run live |
| MCP forms (elicitation) | declined |
| Plan mode | `turn/start` with the experimental `collaborationMode` (plan, Codex 0.171 schema); a plan item opens the plan card, Yes sends "Implement the plan." in default mode. Not run live (no Codex sign-in on the test phone) |
| Subagents | `spawn_agent` is a Task card; its output names the child thread, whose rollout gives the steps (`codexSubagent`). From the source of Codex, not run live |
| Retries | an `error` with `willRetry` shows "Retry n" beside the working spinner |
| 5 h and 7 d windows | mapped, not seen (the free plan has 30 days only) |
| Terminal and chat only | both ways ("Continue in chat only" in the session menu; `codex resume` to the terminal) |
| Custom Go-plan models | gone: Codex runs its own models only |
