# Claude Code features in mtty

What mtty does for each Claude Code feature. Chat only runs the real `claude -p` (stream-json in and out). Terminal mode runs `claude` as a plain terminal: mttyd reads no screen of it and drives none. A window shows one or the other. `packages/agentADB/mtty/tests/claude-canary.mjs` runs a real Claude Code through mttyd after each update.

## Chat only

Command: `claude -p --input-format stream-json --output-format stream-json --include-partial-messages --permission-prompt-tool stdio` (`mttyd-go/sessions.go`, `stream.go`, flow in `docs/ARCHITECTURE.md`).

| Feature | Source of the data | Notes |
|---|---|---|
| Chat, tool cards, thinking, images | transcript file, stream for the live text | The stream shows the reply until the transcript has it |
| Permission requests (Bash, Edit, Write, MCP tools) | `can_use_tool` over the protocol | Yes, No, and the "always allow" choices |
| Questions (`AskUserQuestion`) | `can_use_tool` | A form: one choice, many choices, typed answer |
| Plan (`ExitPlanMode`) | `can_use_tool` | "Start with this plan?" card with the start of the plan (`permissionPrompt` in `chat_extra.go`) |
| Slash command hints | init message of `claude -p`, cached 12 h | Names come from skill files and command files |
| Model, effort, permission mode | control requests (`set_model`, `set_permission_mode`) and `/effort` | |
| Usage screen and cache bar | rate limits, context and cache from the stream, and the OAuth usage poll (`planlimits.go`) | |
| Queue and stop | `queue`, `interrupt`, `cancel_async_message` | A message during a turn goes in at once |
| Done alert | `Stop` hook marker | |
| Sign-in | `/login` or Sign In opens `claude auth login` in a terminal window | `claude -p` has no sign-in |
| Chat list and wake | chat files, titles as in `/resume` | |

Slash commands: `claude -p` runs some itself (`/context`, `/cost`, `/usage`, `/model`, `/config`, `/mcp`, `/agents`, `/output-style`, `/effort`). `local_commands.go` answers the rest it can (for example `/status`, `/memory`, `/permissions`, `/hooks`, `/skills`, `/diff`, `/export`, `/doctor`) and names the terminal for the others (`/rewind`). A local answer is not in the transcript: a reload drops it.

## Terminal mode

A plain terminal in a PTY host session. Permissions, questions, the plan, MCP dialogs, `/config`, `/agents`, `/rewind`, Vim mode, `Ctrl+R`, voice input, `@` mentions and `!` shell mode all run in Claude Code itself. mtty adds the `SessionStart`, `PreToolUse` (Bash, `helper-guard`) and `Stop` hooks, the status line file (`$MTTY_STATUS`, which feeds usage), its notes and the MCP server `mtty` (and `browser` when it is installed). The busy state comes from OSC 7501 (`hostEvent`).

## Not supported

Remote Control, Channels, the IDE protocol, agent teams, the desktop and web sessions of Claude Code.
