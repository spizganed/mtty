# Harness features

What each agent (harness) can do in mtty. `apCapsFor` (`mttyd-go/agents_providers_extra.go`) is the source of truth for the `caps` that the app receives (`docs/PROTOCOL.md`). `acpPresets` (`mttyd-go/bridges.go`) holds what differs between the ACP agents.

## The agents

- **Claude Code** (`claude`, accounts `claude_<id>`, and `openrouter`): chat only runs `claude -p` with `stream-json` (`stream.go` reads it). Login: Claude account or API key.
- **Codex** (`codex`): chat only runs the Codex ACP adapter (`@agentclientprotocol/codex-acp`) through `mttyd acp-bridge` (`acpPresets`). Chat only and the chat list read its rollout JSONL (`history.go`).
- **OpenCode** (`opencode`): chat only runs `opencode acp` through `mttyd acp-bridge` (`acpPresets`). Chat only and the chat list read its database (`history.go`).
- **Oh My Pi** (`pi`, kind `pi`) and **pi** (`pimono`): chat only runs `--mode rpc` through `mttyd pi-bridge` (`docs/PI-RPC.md`). pi uses `~/.config/mtty/pi-agent`, and Oh My Pi uses `~/.config/mtty/omp-agent`. mttyd writes `models.json` and `auth.json` into both, and its notes into AGENTS.md as a marked block (text of the user outside the block stays) (`setupPiFolders` in `notes.go`). It also puts the server `mtty` into the `mcp.json` of both (`writePiMCP` in `mcptools.go`, mode 600: it holds the token); the other entries stay, and a file that does not parse stays as it is.
- **Antigravity, Hermes, Cursor, Grok, DeepSeek**: chat only runs through the ACP bridge (`mttyd acp-bridge`) using one preset table (`acpPresets`).
- **Terminal mode**: plain terminal for every harness except DeepSeek (no terminal). mttyd reads no screen of it. Busy state comes from OSC 7501.
- **Shell** and `harness.json` commands: plain terminal only, no chat mode.

## What each agent can do

The `caps` behind the cells are in `apCapsFor`.

| Feature | Claude Code | Codex | OpenCode | pi, Oh My Pi | Hermes | Antigravity | Cursor, Grok | DeepSeek |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Chat route | `claude -p` `stream-json` | Codex ACP adapter (`mttyd acp-bridge`) | `opencode acp` (`mttyd acp-bridge`) | `mttyd pi-bridge` (`--mode rpc`) | `mttyd acp-bridge` (`acpPresets`) | `mttyd acp-bridge` (`acpPresets`) | `mttyd acp-bridge` (`acpPresets`) | `mttyd acp-bridge` (`acpPresets`) |
| Terminal mode | Plain terminal | Plain terminal | Plain terminal | Plain terminal | Plain terminal | Plain terminal | Plain terminal | No terminal |
| Chat only | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes |
| Skills page (Settings) | Yes, with "only by /name" | List (`~/.codex/skills`, `~/.agents/skills`), Claude skills by `/name` | List (`~/.config/opencode/skills`), Claude skills by `/name` | List (`~/.config/mtty/omp-agent/skills`, `~/.config/mtty/pi-agent/skills`) | List (`~/.hermes/skills`, in categories) | List (`~/.gemini/config/skills`, `~/.agents/skills`) | No | No |
| A new chat starts with the last model and effort of the agent | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes |
| Remove a skill (`skill-remove`) | Yes | Yes | Yes | Yes | Yes | Yes | No | No |
| Several accounts, "Switch to ..." (chat only) | Yes, one for each chat | Yes | Yes (its own, for each service) | Yes | Yes | Yes | Grok yes, Cursor no | No |
| MCP & Skills, one page for all (`mcphub.go`) | Yes | Yes | Yes | Yes | Yes | Yes (programs only) | Yes | Yes (names up to 32 characters) |
| Sign-in state (`signedIn` of `agents`, `ssToolSignedIn`) | Yes | Yes | Yes | Yes | Unknown | Yes | Yes | Yes |
| Effort levels for each model | Yes (its catalog) | Yes (`models_cache.json`) | Yes (`opencode api`; before version 2 models.dev) | Yes (Oh My Pi: `omp models`; pi: rpc `get_available_models`) | If its ACP session reports them | Yes (its ACP session) | If its ACP session reports them | If its ACP session reports them |
| Agent MCP and Settings | Yes (`.claude.json` of each account, `~/.claude/settings.json`) | No | No | No | No | Yes (`agy-mcp.json`, programs only, `~/.gemini`) | No | No |
| Tools of mtty (MCP `mtty`, `mcptools.go`) | Yes (`POST /mcp`) | Chat only (ACP MCP) | Chat only (ACP MCP) | Yes (`mcp.json`, `POST /mcp`; pi loads them on demand through `codemode`) | Chat only (ACP MCP) | Chat only (ACP MCP) | Chat only (ACP MCP) | Chat only (ACP MCP) |
| Keys: tools `key` and `ask_secret`, `mtty-key run`, git and SSH (`keys.go`) | Yes | Yes (terminal: `mtty-key`) | Yes (terminal: `mtty-key`) | Yes | Yes (terminal: `mtty-key`) | Yes (terminal: `mtty-key`) | Yes (terminal: `mtty-key`) | Yes |
| Image attach | Terminal paste, chat base64 | Terminal mention, chat path | Terminal mention, chat path | Terminal mention, chat path | Terminal mention, chat path | Terminal mention, chat path | Terminal mention, chat path | Chat path |
| Stop | Chat interrupt, terminal Escape | Chat interrupt, terminal Escape | Chat interrupt, terminal Escape | Chat interrupt, terminal Escape | Chat interrupt, terminal Escape | Chat interrupt, terminal Escape | Chat interrupt, terminal Escape | Chat interrupt |
| Background self-update off | Yes (`DISABLE_AUTOUPDATER`) | Not needed | Not needed | Not needed | Not needed | Not needed | Not needed | Not needed |
| Read picture shows thumbnail | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes |
| Background tasks chip | Chat only (`task_started`, `CronCreate`) | No | No | No | No | Chat only (`schedule`, `invoke_subagent`) | No | No |
| Jobs of a subagent in the running tasks, "Waiting for a job" (`shells.go`) | Chat only (`owned_by_subagent`, `waiting_task_ids`) | No | No | No | No | No | No | No |
| Model and effort | Chat only: model and effort | Chat only: model and effort | Chat only: model and effort | Chat only: model and effort | Chat only: model only | Chat only: model and effort | Chat only: Grok model + effort; Cursor model | Chat only: model only |
| Permission modes (each agent has its own, `modes.go`) | Manual, Accept edits, Plan, Auto, Don't ask, Bypass permissions | Full access (the start: its sandbox does not run in mtty), Auto review, Workspace access, Read-only, Plan | Build, Plan. What Build asks is in `opencode.json` | Oh My Pi: YOLO, Write, Always ask, cached, Always ask (`--approval-mode`, at the start). pi: none | Hermes: Default, Accept Edits, Don't Ask; YOLO (`--yolo`, at the start) | Default, Accept edits, Auto, Plan; Skip permissions (`--dangerously-skip-permissions`, at the start) | Cursor: Agent, Plan, Ask; Run Everything (`--force`, at the start). Grok: Ask, Auto, Always approve (all at the start) | None |
| Checklist card | Tool `plan` of mtty | Own | Own | Tool `plan` of mtty | Own, when it sends an ACP plan | Own | No | No |
| Plan approval card | Chat only | Chat only | No | No | No | Chat only | No | No |
| Question form | Chat only | Chat only | Chat only | Chat only (extension dialogs) | No | Chat only | No | No |
| Live chat title | Own (transcript) | Made (Haiku) | Own (database) | Made (Haiku) | Own (database) | Own (`session_info_update`) | Own (`session_info_update`) or made | Made (Haiku) |
| Retry beside working spinner | Chat only | No | No | Chat only | No | No | No | No |
| Done alert and unread mark | `Stop` hook (chat only and terminal) | Chat only, terminal OSC notify | Chat only, terminal OSC notify | Chat only, terminal OSC notify | Chat only, terminal OSC notify | Chat only, terminal OSC notify | Chat only, terminal OSC notify | Chat only |
| Preview and Continue with another agent | Yes | Yes | Yes (database) | Yes | Yes (database) | Yes (transcript) | Yes (ACP list / transcript) | Yes (ACP list / transcript) |
| Show Steps (subagents) | Yes (`subagents/`) | Yes (`spawn_agent` rollout) | Yes (chat only: `subagents/` of the bridge; terminal: child chat) | Yes (`<chat>/<agent>.jsonl`) | Yes (`state.db`) | Yes (`brain/`) | No | No |
| Helper card shows the agent mark; an end card for delegates | Yes | Yes | Yes | Yes | Yes | Yes | No | No |
| Real model and effort on a native subagent | Yes (`helperfacts.go`) | No | Chat only (`helperfacts.go`) | No | No | No | No | No |
| End card for a native subagent | Yes (its task notice) | No | Chat only (`acp_opencode.go`) | No | No | No | No | No |
| Cross-harness delegates | Yes (`cli_extra.go`) | Yes (`cli_extra.go`) | Yes (`cli_extra.go`) | Yes (`cli_extra.go`) | Yes (`cli_extra.go`) | Yes (`cli_extra.go`) | No | No |
| Subagents of a delegate, off by default (`dlgCommand`) | `--disallowedTools` | `agents.enabled=false` | `permission` in `OPENCODE_CONFIG_CONTENT` | pi: `--exclude-tools`; Oh My Pi: `--config` (`task.maxRecursionDepth: 0`) and an extension that blocks `task` and `*delegate*` (`ompNoSubExtension`) | `toolsets` in the `session.create` of `hermes acp` (`hermesNoSubPatch`): the tools of the user without `delegate_task`. A Hermes without `--print-runtime-command` gives an error | `PreToolUse` hook in `~/.gemini/config/hooks.json` | No delegates | No delegates |
| `@Agent` in a message hands work over | Yes (notes) | Yes (notes) | Yes (notes) | Yes (notes) | Yes (notes) | Yes (notes) | Chat only (`delegate` tool) | Chat only (`delegate` tool) |
| Open a closed chat again | Both modes | Both modes (`codex resume`, ACP) | Both modes (`opencode --session`, ACP) | Both modes (`-c`) | Both modes (`hermes chat -r`, ACP) | Both modes (`agy --conversation`, ACP) | Chat only (ACP) | Chat only (ACP) |
| Delete a closed chat (`history-delete`) | Yes, its files | Yes, its files | Yes (`opencode session delete`) | Yes, its files | Out of mtty; its own store stays | Out of mtty; its own store stays | Out of mtty; its own store stays | Out of mtty; its own store stays |
| Slash hints | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only |
| Working mark and Thinking | Chat only (terminal: OSC 7501) | Chat only (terminal: OSC 7501) | Chat only (terminal: OSC 7501) | Chat only (terminal: OSC 7501) | Chat only (terminal: OSC 7501) | Chat only (terminal: OSC 7501) | Chat only (terminal: OSC 7501) | Chat only |
| Hide thinking (Settings, Look; `UiThinkingStep`) | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only |
| Context and token usage | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Grok yes; Cursor no | Yes (`usage_update`) |
| Usage limit card and auto-wait | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only |
| New Chat from Here (`handoffPrompt`) | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only |
| Rewind Files (`checkpoints.go`) | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only |
| Rewind Chat (`resume.go`), without a git project too | Chat only, the real chat | Chat only, by words (`handoffPrompt`) | Chat only, the real chat (OpenCode 2) | Chat only, the real chat; with branches by words | Chat only, by words | Chat only, by words | Chat only, by words | Chat only, by words |
| Review Changes: keep or undo each change (`turnchanges.go`; in the app off by default; in mtty Remote a page from the changed files of a turn, `web/src/review.tsx`) | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only |
| The files that a command changed, with their diff (`stepchanges.go`; not for subagents) | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only |
| Files with `@` in the message box (`project-files`) | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes |
| Open and share the files of a turn (`UiTurnChanges`) | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only |
| Run Again on a command step (a message to the agent) | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only |
| Skip a command that runs 10 s or more (`skipstep.go`: ends its process when it is certain which one) | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only (Grok: its terminal in the bridge) | Chat only |
| Step limit (own calls; helpers do not count) | Chat only (`tool_use`) | Chat only (`tool_started`) | Chat only (`tool_started`) | Chat only (`tool_started`) | Chat only (`tool_started`) | Chat only (`tool_started`) | Chat only (`tool_started`) | Chat only (`tool_started`) |
| Usage history (Usage Stats) | Yes | Yes | Yes | Yes | Yes | Yes | No | No |

Images: see Attachments in `docs/PROTOCOL-CHAT.md`. A done alert comes from the `Stop` hook (Claude Code), the turn end of the chat-only stream (`chat.go`, `stream.go`), or an OSC notification in a terminal.

## Notes per agent

- **MCP & Skills**: the files of the agents hold the truth. SSE only in Claude Code, Oh My Pi, Hermes and Cursor. `${NAME}` not in Antigravity; in Codex only as a whole value or a Bearer token. Skills are links for Claude Code, Codex, OpenCode, Hermes and DeepSeek, copies for the others: a later edit does not reach a copy. A skill that an agent reads from the folder of another agent ("Shared folder") cannot be off for it alone. Grok also loads the servers of Claude Code and Cursor by itself.
- **Accounts** (`accounts.go`): Claude Code has one for each chat. Every other agent has one in use, for all programs that start from then on. OpenCode keeps them itself. The others get a folder for each account, with the chats and settings linked to the main folder and never a login file. Cursor: its sign-in moves only with `XDG_CONFIG_HOME`, which each command would inherit. DeepSeek: a key file, no sign-in. Usage for each account: Claude Code, Codex, Antigravity.
- **Own providers** (OpenAI or Anthropic format): OpenCode, pi, Oh My Pi. Their keys come from the keyring of the app, in chats, terminals, delegates and schedules; the other agents do not get them.
**Hermes** (`hermes`): runs as a plain terminal (`hermes` / `hermes chat -r`) or chat only over ACP (`acpPresets`). Installer: `hermes-agent.nousresearch.com/install.sh` with `--skip-computer-use`. Both modes share `~/.hermes/state.db`. A new chat with no picked model takes the model of the last Hermes chat, unless `~/.hermes/config.yaml` changed after it (`hermesModel` in `resume.go`). A failed turn answers only `admitted_turn_failed`: the bridge shows the text that Hermes streamed last (`failedTurnText`).

**Antigravity** (`agy`): runs as a plain terminal (`agy.sh` / `agy --conversation`) or chat only through the ACP bridge (`mttyd acp-bridge`). Details: `docs/ANTIGRAVITY.md`.

**Codex** (`codex`): runs as a plain terminal (`codex`) or chat only through `@agentclientprotocol/codex-acp` in the ACP bridge (`acpPresets`). Sets `INITIAL_AGENT_MODE=agent-full-access` because bubblewrap cannot run under sidepod, and `CODEX_PATH` to the Codex of Settings, Agents (`codex-acp` runs `codex app-server`). mttyd installs `codex-acp` when it is missing.

**OpenCode** (`opencode`): runs as a plain terminal (`opencode`) or chat only through `opencode acp` in the ACP bridge (`acpPresets`).
- Subagents (`acp_opencode.go`): the updates of a subagent come in the session of the parent with `_meta["opencode/child-session"]`. The bridge writes them to `<chat>/subagents/agent-<id>.jsonl`, as Claude Code does, and keeps them out of the parent. ACP sends no end of a background subagent, and none of its steps after the turn of the parent. The bridge reads those in `opencode.db` every 3 s while one works. With no answer there, a turn that the parent starts by itself ends the subagent. A Stop, `/new` and the end of the bridge end it as stopped.

**pi, Oh My Pi** (`pimono`, `pi`): Sign In opens the agent in a terminal and types `/login` when its input box stands still (`typeLogin` in `agents_providers_extra.go`). With a question on the screen, or not ready in 60 s, it types nothing.

**Grok** (`grok`, `@xai-official/grok`): runs as a plain terminal (`grok`) or chat only via `grok agent stdio` in the ACP bridge. Runs shell commands through bridge `terminal/create` calls.

**DeepSeek Harness** (`deepseek`, `dsh`, `@deepseek-ai/dsh`): chat only (`dsh --profile acp`), no terminal mode. Loads `omp.env` and `opencode.env` and sets `DSH_PERMISSION_MODE=danger-full-access` for sidepod compatibility.

## How to keep the agents level

1. To fix a harness feature, change `apCapsFor`, `acpPresets` or the store parser of the harness. Check the other harnesses in the same row of the table.
2. Verify changes with `CGO_ENABLED=0 go test -C mttyd-go ./...`. The bridge tests (`mttyd-go/chat_bridges_test.go`) run the fake ACP agent `mttyd/fixtures/fake-acp.mjs`; recorded agent output is in `mttyd/fixtures/<harness>/`.
3. Reference code: T3 Code (`github.com/pingdotgg/t3code`, MIT). Take facts only, or credit copied MIT notices in `NOTICE`.
4. Smoke test: run the protocol tests and the Claude canary in `packages/agentADB/mtty/tests/` (`packages/agentADB/mtty/README.md`).
