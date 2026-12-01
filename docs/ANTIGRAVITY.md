# Antigravity CLI (agy): notes for the chat view

How mtty drives `agy`: the two ways to talk to it, sign-in and the chat bridge. Source: the official docs at antigravity.google/docs/cli (headless, ACP). `agy` 1.5.13 runs on fastroot (`tools/fastroot/docs/GAPS.md`). Sign-in: Google account (`oauth-personal`).

## Two ways to drive it

**`agy acp`** (the plan). An ACP server (JSON-RPC over stdio, protocol version 1). It gives what a chat view needs: tool calls and diffs as they run, permission requests that pause the turn, slash commands, titles, images, questions, steering, cancel, sessions (load, resume, list, close), a model picker and a thinking level. Your permission rules still apply. `--dangerously-skip-permissions` in `args` skips all prompts.

**`agy -p`** (headless). One prompt for each process, or `--input-format stream-json --output-format stream-json` for one process with many turns.
Headless has no permission requests (an action that needs approval is soft-denied), and slash commands such as `/model` end the stream. This is the weaker fit.

## Sign-in

Cached credentials from one interactive `agy` run, or `agy acp --login`. Without them: error -32000 "Authentication required". Methods: `oauth-personal`, `oauth-business`, `gemini-api-key`. Key route: set `modelProvider` to `gemini` in `~/.gemini/antigravity-cli/settings.json` and export `GEMINI_API_KEY`. `agy` reads no `.env` file or `GOOGLE_API_KEY`, and does not start when the key is unset while `modelProvider` is `gemini`.
mttyd writes `agy.sh` (`mttyd/server.js`, `antigravity` in the harness list): it runs `agy` with the Google Gemini key of the Oh My Pi accounts, if any, else the Google sign-in.

## Chat only

`mttyd/acp-bridge.mjs` runs `agy acp` and speaks the Claude stream to mttyd, as `codex-bridge.mjs` does for Codex (`acpHeadlessCommand` in `server.js`, transcript in `~/.local/share/mtty/agy-chat`).
- `session/new` returns `models.availableModels`, `modes` and `configOptions` (`model`, `thought_level`, `mode`).
  The bridge prefers `configOptions` (`model`, `session/set_config_option`) for clean base models including `Orchestrator (Neon)`, `Orchestrator (Carbon)` and `Orchestrator (Argon)`, and derives exact per-model effort levels from `availableModels` (`low`, `medium`, `high`, `xhigh`; empty for Orchestrator).
  Changing the model updates `thought_level` and emits `system.status` with `model`, `effort` and `permissionMode`.
- Mid-turn steering: sending a message while an Antigravity turn runs dispatches `session/prompt` right away so `agy acp` injects it after the active step instead of holding until turn end.
- `session/request_permission` becomes a `can_use_tool` card. Tests: `mttyd/acp-bridge.test.js` with `fixtures/fake-acp.mjs`.
- Modes: default, accept-edits, plan and bypass (`bypassPermissions`). Bypass switches the underlying ACP mode to `default` (avoiding the Linux sandbox of `auto`, which does not run under fastroot) and auto-approves every permission request.
- Questions: agy sends `ask_question` as a tool call that stays pending, writes the question as text and ends the turn.
  The bridge makes it an `AskUserQuestion` card and, after the result, opens the question form of the app (`ask-<call id>`).
  An answer in the form ends the card and goes to agy as the next message. A typed message closes the open forms. agy marks the call done later; the bridge drops that update.
- Plans: in plan mode agy writes the file plan.md (`write_file` with `ArtifactMetadata.RequestFeedback`) and asks in text for an approval.
  After the result the bridge opens the plan card of the app (`ExitPlanMode`, as Claude Code). Yes sets the mode to default and sends "I approve the plan. Go ahead.". No sends nothing: the user writes the changes.
- Effort: the effort pill sets `thought_level` (`low`, `medium`, `high`, `xhigh` per model; hidden for Orchestrator).
- Orchestrator settings: Settings -> Agents -> Antigravity reads and writes `orchestrator.planner` and `orchestrator.executor` in `~/.gemini/antigravity-cli/settings.json` (`agy-orchestrator`, `agy-orchestrator-set`).
- After each change the bridge sends `{ type: 'system', subtype: 'status', permissionMode, model, effort }` and writes `mtty-meta` to the bridge transcript so `resumeSettings` restores model and effort.
- One store: an ACP session id is a conversation id of the terminal (`agy --conversation <id>`). agy indexes all conversations in `~/.gemini/antigravity-cli/conversation_summaries.db` (folders as `workspace_uris`, times, title).
- Resume: History lists the `agy-chat` transcripts and, from the index, the other conversations (`agyChats`; harness `antigravity`). In chat only a resume starts the bridge with `MTTY_AGY_RESUME`: `session/load`. A transcript that has the chat skips the replay of old messages; a missing or empty one gets it (`replayLines`). In the terminal a resume runs `agy --conversation <id>` with the mode (`--mode`, `--dangerously-skip-permissions`) and the effort (`agyTerminalCommand` in `harness.js`).
- The terminal chat view: agy writes each conversation to `brain/<id>/.system_generated/logs/transcript.jsonl`. `agyTranscript` (`parsers.js`) reads it: USER_INPUT (the text in `<USER_REQUEST>`), PLANNER_RESPONSE (thinking, text, tool calls with no ids, args as JSON text) and GENERIC (the results, in the order of the calls). The subagent tabs use the same reader. A terminal window follows the conversation it resumed, else `agyTerminalConversation`.
  A subagent in the terminal: the GENERIC result of an `invoke_subagent` call says "Created the following subagent:" with the child `conversationId`. The result item gets `running` and `child`. The first `[Message] sender=<child id>` SYSTEM_MESSAGE in the parent ends the tab (a `notice` with the call id). Show Steps finds the child of a terminal call (`agy<step>.<n>`) through that result (`terminalChild` in `agy-subagents.js`); the report of the child counts as its end, because a terminal writes no idle message. The `step_index` of the transcript is the `idx` of the `steps` table in `conversations/<id>.db`.
- Switch: both ways. Chat only to terminal resumes the session id. The terminal to chat only takes the conversation of the window: the resumed id, else the newest conversation of the folder with a user message after the window started (`agyTerminalConversation`). The bridge then gets `MTTY_AGY_REPLAY=1`: the replay replaces the transcript, so the turns of the terminal show.
- Model list: at each start the bridge writes `availableModels` to `~/.cache/mtty/agy-models.json`; the `models` adapter reads it (empty until the first chat-only start).
- The bridge writes your messages and the folder (`cwd`) into the transcript: the chat keeps them after a reload, and History takes the title from them.
- Images: the bridge sends them, not seen.
- Subagents (`agy-subagents.js`): `invoke_subagent` comes done at once and the turn ends; ACP says nothing at the end. agy writes `~/.gemini/antigravity-cli/brain/<chat>/.system_generated/`: `subagents/<id>.json` (role; state stays ALIVE), `messages/*.json` (the first names the ACP `toolCallId`; at the end the parent gets "Subagent <id> has gone idle..." with the last reply), `logs/transcript.jsonl` (steps).
- The bridge writes it as a running `Task` ("Async agent launched") and polls every 3 s. At the end it writes a task notification: the tab ends. No new turn.
- agy then answers on its own (text, `usage_update`, no turn end): the bridge writes it after 1.5 s. A subagent that needs a permission waits for the next turn.

## Usage

`agy -p "/usage" --output-format json` returns structured 5h and weekly remaining quotas for both `Gemini Models` and `Claude and GPT models` with 0 turns and 0 tokens. mttyd refreshes it event-driven (after each Antigravity turn finishes, every 60 s only while an Antigravity turn runs, and on demand in Usage, All Usage and Settings -> Agents -> Antigravity) with zero idle polling. Sign in opens a terminal chat.
