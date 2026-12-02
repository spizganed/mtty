# Harness features

What each agent (harness) can do in mtty. The feature table in `mttyd/agents.js` (`AGENT_PARTS`) is the source of truth, checked by `mttyd/agents.test.js`. The app receives `caps` from `capsOf` (`docs/PROTOCOL.md`).

## The agents

- **Claude Code** (`claude`, accounts `claude_<id>`, and `openrouter`): chat only runs `claude -p` with `stream-json` (`headless.js`). Login: Claude account or API key.
- **Codex** (`codex`): chat only runs the Codex ACP adapter (`@agentclientprotocol/codex-acp`) through `acp-bridge.mjs` (`ACP_AGENTS.codex`). Chat only and History read its rollout JSONL (`codex-store.js`).
- **OpenCode** (`opencode`): chat only runs `opencode acp` through `acp-bridge.mjs` (`ACP_AGENTS.opencode`). Chat only and History read its database (`opencode-store.js`).
- **Oh My Pi** (`omp`, kind `pi`) and **pi** (`pimono`): chat only runs `--mode rpc` through `pi-rpc-bridge.mjs` (`docs/PI-RPC.md`). pi uses `~/.config/mtty/pi-agent`, and Oh My Pi uses `~/.config/mtty/omp-agent`. mttyd writes AGENTS.md, `models.json`, and `auth.json` into both (`toPiDirs`).
- **Antigravity, Hermes, Cursor, Grok, DeepSeek**: chat only runs through `acp-bridge.mjs` using one preset table (`ACP_AGENTS` in `mttyd/agents.js`).
- **Terminal mode**: plain terminal for every harness except DeepSeek (no terminal). mttyd does not scrape screens and has no `terminalChat`.
- **Shell** and `harness.json` commands: plain terminal only, no chat mode.

## What each agent can do

Each cell reflects `AGENT_PARTS` (`mttyd/agents.js`).

| Feature | Claude Code | Codex | OpenCode | pi, Oh My Pi | Hermes | Antigravity | Cursor, Grok | DeepSeek |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Chat route | `claude -p` `stream-json` | Codex ACP adapter (`acp-bridge.mjs`) | `opencode acp` (`acp-bridge.mjs`) | `pi-rpc-bridge.mjs` (`--mode rpc`) | `acp-bridge.mjs` (`ACP_AGENTS`) | `acp-bridge.mjs` (`ACP_AGENTS`) | `acp-bridge.mjs` (`ACP_AGENTS`) | `acp-bridge.mjs` (`ACP_AGENTS`) |
| Terminal mode | Plain terminal, no scraping, no `terminalChat` | Plain terminal, no scraping, no `terminalChat` | Plain terminal, no scraping, no `terminalChat` | Plain terminal, no scraping, no `terminalChat` | Plain terminal, no scraping, no `terminalChat` | Plain terminal, no scraping, no `terminalChat` | Plain terminal, no scraping, no `terminalChat` | No terminal |
| Chat only | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes |
| Skills page (Settings) | Yes, with "only by /name" | List (`~/.codex/skills`, `~/.agents/skills`), Claude skills by `/name` | List (`~/.config/opencode/skills`), Claude skills by `/name` | List (`~/.pi/agent/skills`, `~/.omp/agent/skills`) | List (`~/.hermes/skills`, in categories) | List (`~/.gemini/config/skills`, `~/.agents/skills`) | No | No |
| Agent MCP and Settings | Yes (`~/.claude.json`, `~/.claude/settings.json`) | No | No | No | No | Yes (`agy-mcp.json`, `~/.gemini`) | No | No |
| Phone tools (MCP `phone`) | Yes (`POST /mcp`) | Chat only (ACP MCP) | Chat only (ACP MCP) | No | Chat only (ACP MCP) | Chat only (ACP MCP) | Chat only (ACP MCP) | Chat only (ACP MCP) |
| Image attach | Terminal paste, chat base64 | Terminal mention, chat path | Terminal mention, chat path | Terminal mention, chat path | Terminal mention, chat path | Terminal mention, chat path | Terminal mention, chat path | Chat path |
| Stop | Chat interrupt, terminal Escape | Chat interrupt, terminal Escape | Chat interrupt, terminal Escape | Chat interrupt, terminal Escape | Chat interrupt, terminal Escape | Chat interrupt, terminal Escape | Chat interrupt, terminal Escape | Chat interrupt |
| Background self-update off | Yes (`DISABLE_AUTOUPDATER`) | Not needed | Not needed | Not needed | Not needed | Not needed | Not needed | Not needed |
| Read picture shows thumbnail | Yes | Yes | Yes | Yes | Yes | Yes | Yes | Yes |
| Background tasks chip | Chat only (`task_started`, `CronCreate`) | No | No | No | No | Chat only (`schedule`, `invoke_subagent`) | No | No |
| Model and effort | Chat only: model and effort | Chat only: model and effort | Chat only: model and effort | Chat only: model and effort | Chat only: model only | Chat only: model and effort | Chat only: Grok model + effort; Cursor model | Chat only: model only |
| Permission modes | Chat only: plan, accept edits, auto, bypass | Chat only: plan (`collaboration_mode`), bypass | Chat only: plan (`build` alias) | No | If ACP agent exposes modes | Chat only: default, accept edits, plan, bypass | If ACP agent exposes modes | No (`danger-full-access`) |
| Plan approval card | Chat only | Chat only | No | No | No | Chat only | No | No |
| Question form | Chat only | Chat only | Chat only | Chat only (extension dialogs) | No | Chat only | No | No |
| Live chat title | Own (transcript) | Made (Haiku) | Own (database) | Made (Haiku) | Own (database) | Own (`session_info_update`) | Own (`session_info_update`) or made | Made (Haiku) |
| Retry beside working spinner | Chat only | No | No | Chat only | No | No | No | No |
| Done alert and unread mark | Chat only (`Stop` hook), terminal OSC notify | Chat only, terminal OSC notify | Chat only, terminal OSC notify | Chat only, terminal OSC notify | Chat only, terminal OSC notify | Chat only, terminal OSC notify | Chat only, terminal OSC notify | Chat only |
| History preview and Continue In | Yes | Yes | Yes (database) | Yes | Yes (database) | Yes (transcript) | Yes (ACP list / transcript) | Yes (ACP list / transcript) |
| Show Steps (subagents) | Yes (`subagents/`) | Yes (`spawn_agent` rollout) | Yes (child chat) | Yes (`<chat>/<agent>.jsonl`) | Yes (`state.db`) | Yes (`brain/`) | No | No |
| Cross-harness delegates | Yes (`delegates.js`) | Yes (`delegates.js`) | Yes (`delegates.js`) | Yes (`delegates.js`) | Yes (`delegates.js`) | Yes (`delegates.js`) | Yes (`delegates.js`) | No |
| Resume from History | Both modes | Both modes (`codex resume`, ACP) | Both modes (`opencode --session`, ACP) | Both modes (`-c`) | Both modes (`hermes chat -r`, ACP) | Both modes (`agy --conversation`, ACP) | Chat only (ACP) | Chat only (ACP) |
| Slash hints | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only |
| Voice mode (`VoiceMode.kt`) | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only |
| Working mark and Thinking | Chat only (terminal: OSC 7501) | Chat only (terminal: OSC 7501) | Chat only (terminal: OSC 7501) | Chat only (terminal: OSC 7501) | Chat only (terminal: OSC 7501) | Chat only (terminal: OSC 7501) | Chat only (terminal: OSC 7501) | Chat only |
| Context and token usage | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Grok yes; Cursor no | Yes (`usage_update`) |
| Usage limit card and auto-wait | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only | Chat only |
| Usage history (60 days) | Yes | Yes | Yes | Yes | Yes | Yes | No | No |

Images: see Attachments in `docs/PROTOCOL-CHAT.md`. A terminal session gets a done alert from OSC 9, 99, or 777 notifications (`hostEvent` in `mttyd/server.js`).

## Notes per agent

**Hermes** (`hermes`): runs as a plain terminal (`hermes` / `hermes chat -r`) or chat only over ACP (`ACP_AGENTS.hermes`). Installer: `hermes-agent.nousresearch.com/install.sh` with `--skip-computer-use`. Both modes share `~/.hermes/state.db`.

**Antigravity** (`agy`): runs as a plain terminal (`agy.sh` / `agy --conversation`) or chat only through `acp-bridge.mjs`. Details: `docs/ANTIGRAVITY.md`.

**Codex** (`codex`): runs as a plain terminal (`codex`) or chat only through `@agentclientprotocol/codex-acp` in `acp-bridge.mjs` (`ACP_AGENTS.codex`). Sets `INITIAL_AGENT_MODE=agent-full-access` because bubblewrap cannot run under fastroot.

**OpenCode** (`opencode`): runs as a plain terminal (`opencode`) or chat only through `opencode acp` in `acp-bridge.mjs` (`ACP_AGENTS.opencode`).

**Grok** (`grok`, `@xai-official/grok`): runs as a plain terminal (`grok`) or chat only via `grok agent stdio` in `acp-bridge.mjs`. Runs shell commands through bridge `terminal/create` calls.

**DeepSeek Harness** (`deepseek`, `dsh`, `@deepseek-ai/dsh`): chat only (`dsh --profile acp`), no terminal mode. Loads `omp.env` and `opencode.env` and sets `DSH_PERMISSION_MODE=danger-full-access` for fastroot compatibility.

## How to keep the agents level

1. Change the row in `mttyd/agents.js` or its store parser when fixing a harness feature. Check the other harnesses in the same row.
2. Verify changes with fixture tests in `mttyd/fixtures.test.js` (`mttyd/fixtures/<harness>/`) and `mttyd/acp-bridge.test.js` (`mttyd/fixtures/fake-acp.mjs`).
3. Reference code: T3 Code (`github.com/pingdotgg/t3code`, MIT). Take facts only, or credit copied MIT notices in `NOTICE`.
4. Smoke test: run `node mtty/tests/run.mjs` and `mtty/tests/claude-canary.mjs` in [agentADB](https://github.com/spizganed/agentADB).
