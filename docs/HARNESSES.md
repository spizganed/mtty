# Harness features

What each agent (harness) can do in mtty, and how to keep them level. The truth is the feature table in `mttyd/agents.js` (`AGENT_PARTS`), checked by `agents.test.js`; the app gets `caps` from it (`docs/PROTOCOL.md`). Goal: Codex, OpenCode and Oh My Pi reach the level of Claude Code and stay there.

## The agents

- **Claude Code** (`claude`): also the accounts and the OpenRouter and Go variants (any harness command with `claude` in it). Login: Claude account or API key.
- **Codex** (ChatGPT login, free plan works; own models only), **OpenCode** (free models need no account, else a Go key): terminal, or chat only through a bridge.
- **Oh My Pi** (`omp`) and **pi** (`pimono`): terminal, or chat only through `pi-rpc-bridge.mjs` (`docs/PI-RPC.md`). They share the bridge extension `pi-bridge.ts`, the keys and the chat reader. In the code both are the kind `pi`. Both can be installed at the same time: pi keeps its settings in `~/.config/mtty/pi-agent`, Oh My Pi in `~/.config/mtty/omp-agent` (`PI_CODING_AGENT_DIR`). mttyd writes its files AGENTS.md, `models.json` and `auth.json` into both folders (`toPiDirs`). The local models harness runs Oh My Pi when it is installed, else pi.
- **ACP agents** (chat only over `acp-bridge.mjs`): Hermes (`hermes acp`), Antigravity (`agy acp`), Cursor (`cursor-agent acp`), Grok (`grok agent stdio`, npm `@xai-official/grok`) and DeepSeek Harness (`dsh --profile acp`). Hermes, Antigravity, Cursor and Grok also run in a terminal.
- **Shell** (the shell of Settings) and any harness from `harness.json`: terminal only, no chat view.

## What each agent can do

"Yes" means the code does it in at least one mode (`capsOf`):

| Feature | Claude Code | Codex | OpenCode | pi, Oh My Pi | Hermes | Antigravity, Cursor, Grok | DeepSeek |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Terminal | yes | yes | yes | yes | yes | yes | no |
| Chat only | yes | yes | yes | yes | yes | yes | yes |
| Skills page (Settings, the agent, Skills) | yes, with "only by /name" | list (`~/.codex/skills`, `~/.agents/skills`), Claude Code skills by /name | list (`~/.config/opencode/skills`), Claude Code skills by /name | list (`~/.pi/agent/skills`, `~/.omp/agent/skills`) | list (`~/.hermes/skills`, in categories) | list for Antigravity (`~/.gemini/config/skills`, `~/.agents/skills`), no for Cursor/Grok | no |
| MCP page and Settings page of the agent (Settings, the agent) | yes (`~/.claude.json`, `~/.claude/settings.json`) | no | no | no | no | Antigravity: yes (`agy-mcp.json`, `~/.gemini`); Cursor, Grok: no | no |
| Phone tools (MCP `phone`) | yes | chat only | chat only | no (no MCP) | chat only | chat only | yes |
| Chat view of a terminal window | yes | yes | yes | yes | yes | yes (Antigravity), no (Cursor) | no terminal |
| Switch terminal and chat only | both ways | both ways | both ways | both ways | both ways | both ways (Antigravity), no (Cursor) | no |
| Image attach | yes | yes | yes | yes (terminal: an `@path` mention; chat: base64) | yes | yes | yes (chat) |
| Stop | yes | yes | yes | yes | yes | yes | yes (chat) |
| Background self-update off | yes (`DISABLE_AUTOUPDATER`; it downloads and writes a 370 MB file during a chat; Tools updates it) | not needed (a version check only; mtty reads its notice) | not needed (it only tells of an update by default) | not needed (a version check only) | not needed | not needed | not needed |
| A Read of a picture shows the picture (open at the start, a thumbnail when closed) | yes | yes (view_image) | yes | yes | yes (read_file) | yes (read) | yes (ACP read) |
| Background tasks chip and sheet (shells, monitors, scheduled jobs) | yes (the terminal: the footer count and the CronCreate results; chat only: `task_started` events and the CronCreate results of the run) | no (no background shell event) | no (no background shell) | no | no | no (ACP client terminals end with their tool call) | no |
| Model and effort | yes | yes | yes | yes | model only | effort in chat only (Antigravity), model only (Cursor) | model only |
| Permission modes (plan, accept edits, auto) | yes | yes (plan: chat only, `collaborationMode`) | plan (chat only: the plan agent) | no | if the agent names them | yes (Antigravity, chat only) | no |
| Plan approval card | yes | chat only (not run live) | no (OpenCode 2 has no plan-exit event: the plan agent ends with text; the mode pill moves it to build) | no | no | yes (Antigravity, chat only) | no |
| Question form | yes | yes (chat only) | yes (chat only) | extension dialogs (chat only) | no | yes (Antigravity, chat only) | no |
| Live chat title | own (transcript; the terminal: window title) | made (Haiku, first message) | own (database) | made | own (database) | own when the agent sends `session_info_update`, else made (Cursor, Grok) | made |
| Retry shown beside the working spinner | chat only | chat only | chat only | chat only | no | no | no |
| Done alert with the reply | yes | yes (the terminal: `task_complete` of the rollout) | chat only | yes (the terminal: `agent_end` of the extension) | chat only | chat only | yes |
| New reply mark (menu count, drawer dot; `Unread.kt`, from the done alert) | yes | yes (the terminal: `task_complete` of the rollout) | chat only | yes (the terminal: `agent_end` of the extension) | chat only | chat only | yes |
| Last reply under the chat row (Chats page, from the done alert; `Session.reply`) | yes | yes (the terminal: `task_complete` of the rollout) | chat only (the streamed text) | yes (the terminal: `agent_end` of the extension) | chat only | chat only | yes |
| Preview of an earlier chat (`history-peek`) and Continue In another agent | yes | yes | yes (its database) | yes | yes (its database) | yes (Antigravity transcript, bridge transcripts) | yes (bridge transcript) |
| Show Steps (subagents) | yes | yes (`spawn_agent`, not run live) | yes | yes | yes | yes (Antigravity), no (Cursor) | no |
| Task notifications as their own row | yes | no (no task event) | no | no | no | Antigravity (a subagent that ended) | no |
| Resume from History | yes | yes | yes | yes | yes | both modes (Antigravity), chat only (Cursor) | chat only |
| Slash hints | yes | yes | yes | yes | yes | yes | yes |
| Voice mode (the wave button; dictation in, Read Aloud out; `VoiceMode.kt`) | yes | yes | yes | yes | yes | yes | yes |
| Working mark and the moving "Thinking" label | yes | yes | yes | yes | yes | yes | yes |
| Context and tokens in the usage | yes | yes | yes (the window from the models.dev catalog) | yes | yes | Antigravity yes (`usage_update`), Grok yes (`response_completed`), Cursor no (its ACP sends no usage) | yes (`usage_update`) |
| Usage limit card, continues by itself | yes (plan limits, limit line) | yes (error of the turn) | yes (error of the turn) | yes (error of the turn) | yes (error of the turn) | yes (error of the turn) | yes (error of the turn) |
| Usage history (all chats: days, weeks, hours, models, folders) | yes | yes | yes | yes | yes (its database, one record for each session and model) | Antigravity yes (its transcripts), Grok, Cursor no | no |

Images: see Attachments in `PROTOCOL-CHAT.md`. A terminal agent with no hook gets a done alert only when it sends a desktop notification (OSC 9, 99 or 777; `hostEvent` in `server.js`).

## Notes per agent

**Hermes** (`hermes`, Nous Research) runs in the terminal, or chat only over ACP with resume and a model list.
- Installer: `hermes-agent.nousresearch.com/install.sh` with `--skip-computer-use` (cua-driver needs X11). Install and remove: Settings, Agents. pnpm copies files (`pnpm_config_package_import_method`).
- Hermes keeps its own provider (`hermes model`).
- The terminal and the chat keep one conversation (`hermes chat -r`). Both modes read the chat from `~/.hermes/state.db`, and History lists its chats.

**Antigravity** (`agy`, Google): a chat view through `acp-bridge.mjs`, with modes, effort, the question form and the plan card. The terminal and chat only share one conversation store. Details: `docs/ANTIGRAVITY.md`.

**Grok** (`grok`, xAI Grok Build, npm `@xai-official/grok`): the arm64 binary runs under fastroot (1.0.92). Chat only runs `grok agent stdio` (ACP: `loadSession`, resume, images, models with effort levels); the terminal runs `grok`. It is like Cursor in the table: no shared chat between the modes yet. Seen live in the Dev app: reply, tool card, context, and client terminals (Grok runs each shell command through `terminal/create` of the bridge; the tool card shows the output live). Source: T3 Code `packages/provider-grok`.

**DeepSeek Harness** (`deepseek`, `dsh`, npm `@deepseek-ai/dsh`, MIT, preview) runs in chat only, so a new session is always chat only. Its start command loads `omp.env` and `opencode.env`. Another provider goes into `~/.dsh/cordis.patch.yml` (entry `llm-pi-ai`, `providers`). The free OpenCode models (Zen and Go) refuse dsh: Zen answers "Free models work in OpenCode" (429), Go needs a Go plan (403). Free OpenRouter models (`:free`) work with the OpenRouter key of the Oh My Pi accounts (`OPENROUTER_API_KEY`). The account plugin of dsh keeps `deepseek-official` as the default of a new chat: pick the model in New chat.
- Models are ACP `configOptions` (`modelOption` in `acp-bridge.mjs`). `session/resume` does not replay the chat.
- Its sandbox needs bwrap or Landlock, which do not run under fastroot. mttyd sets `DSH_PERMISSION_MODE=danger-full-access`, and `dsh` then runs commands with no permission request.
- Providers and keys live in `~/.dsh`: the user sets them. It asks for Node 24.9 but runs on Node 22.

**Codex and OpenCode.** Codex chat only: `docs/CLAUDE-FEATURES.md`.

## How to keep the agents level

1. A chat fix for one harness changes its row in `agents.js` or its parser. Then check the same row for the other harnesses.
2. A feature counts as done when a fixture test or a smoke run shows it. Fixtures are real transcripts and screens in `mttyd/fixtures/<harness>/` with tests in `mttyd/fixtures.test.js`. They exist for Claude Code, Codex and OpenCode; `fake-acp.mjs` fakes an ACP agent.
3. Reference code: T3 Code (`github.com/pingdotgg/t3code`, MIT) wraps Claude Code, Codex, OpenCode, Antigravity, pi and ACP agents. Read its module for an agent before a bridge change: `apps/server/src/provider`, `apps/server/src/orchestration-v2/Adapters`, `packages/provider-*`. Take facts, not files; a copied file keeps its MIT notice, credited in `NOTICE`. Write each fact into the docs with "source: t3code <commit>".
4. Smoke run: in [agentADB](https://github.com/spizganed/agentADB), `node mtty/tests/run.mjs` checks the protocol and `mtty/tests/claude-canary.mjs` runs a real Claude Code. For Codex, OpenCode and Oh My Pi use `pt` in the Dev app with a cheap model.

Open: fixtures for Oh My Pi (its chat data is JSON lines of `pi-bridge.ts` on a socket, so mttyd needs a debug switch that writes them to a file; model `opencode-zen/deepseek-v4.1-flash-free` needs no key) and screen captures (busy, idle, approval) for all agents.
