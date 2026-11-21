# Antigravity CLI (agy): notes for the chat view

How MeowTTY drives `agy`: the two ways to talk to it, sign-in, terms and the chat bridge. Source: the official docs at antigravity.google/docs/cli (headless, ACP). `agy` 1.5.13 runs on fastroot (`tools/fastroot/docs/GAPS.md`). Sign-in: Google account (`oauth-personal`).

## Two ways to drive it

**`agy acp`** (the plan). An ACP server (JSON-RPC over stdio, protocol version 1). It gives what a chat view needs: tool calls and diffs as they run, permission requests that pause the turn, slash commands, titles, images, questions, steering, cancel, sessions (load, resume, list, close), a model picker and a thinking level. Your permission rules still apply. `--dangerously-skip-permissions` in `args` skips all prompts.

**`agy -p`** (headless). One prompt for each process, or `--input-format stream-json --output-format stream-json` for one process with many turns.
Headless has no permission requests (an action that needs approval is soft-denied), and slash commands such as `/model` end the stream. This is the weaker fit.

## Sign-in

Cached credentials from one interactive `agy` run, or `agy acp --login`. Without them: error -32000 "Authentication required". Methods: `oauth-personal`, `oauth-business`, `gemini-api-key`. Key route: set `modelProvider` to `gemini` in `~/.gemini/antigravity-cli/settings.json` and export `GEMINI_API_KEY`. `agy` reads no `.env` file or `GOOGLE_API_KEY`, and does not start when the key is unset while `modelProvider` is `gemini`.
meowttyd writes `agy.sh` (`meowttyd/server.js`, `antigravity` in the harness list): it runs `agy` with the Google Gemini key of the Oh My Pi accounts, if any, else the Google sign-in.

## Terms (forum reports, not the official text)

- Section 6 of the Antigravity Additional Terms bars third-party clients that use Antigravity OAuth. Suspensions (403) are reported.
- Replies that look like Google staff say: running the official `agy` binary locally under your own account, also headless from a script, is allowed.
  An MCP bridge for third-party agents is not. Third-party ACP clients get Gemini models only.
- Safe route for MeowTTY: the user signs in to the official binary, or uses a Google AI Studio key. MeowTTY never touches the OAuth token. Ask Google before a public release.

## Chat only

`meowttyd/acp-bridge.mjs` runs `agy acp` and speaks the Claude stream to meowttyd, as `codex-bridge.mjs` does for Codex (`acpHeadlessCommand` in `server.js`, transcript in `~/.local/share/meowtty/agy-chat`).
- On `agy` 1.5.13 `session/new` returns `models.availableModels`, `modes` and `configOptions` (model, `thought_level`, mode).
  A model id of the list carries the thinking level (`gemini-3.8-flash-low`) and takes `session/set_model`; `session/set_config_option` ignores such an id.
  A `set_model` also changes `thought_level`: agy says so in `config_option_update`, and the bridge passes it on.
- `session/request_permission` becomes a `can_use_tool` card. Tests: `meowttyd/acp-bridge.test.js` with `fixtures/fake-acp.mjs`.
- Modes: default, accept-edits, auto, plan. The mode pill of the app maps to them (`acpMode`, `session/set_mode`); `current_mode_update` moves the pill back.
  Bypass is the bridge's own: it allows every request, and the agent mode stays. A mode that the agent has not changes nothing.
- Questions: agy 1.5.13 sends `ask_question` as a tool call that stays pending, writes the question as text and ends the turn.
  The bridge makes it an `AskUserQuestion` card and, after the result, opens the question form of the app (`ask-<call id>`).
  An answer in the form ends the card and goes to agy as the next message. A typed message closes the open forms. agy marks the call done later; the bridge drops that update.
- Plans: in plan mode agy writes the file plan.md (`write_file` with `ArtifactMetadata.RequestFeedback`) and asks in text for an approval.
  After the result the bridge opens the plan card of the app (`ExitPlanMode`, as Claude Code). Yes sets the mode to default and sends "I approve the plan. Go ahead.". No sends nothing: the user writes the changes.
- Effort: the effort pill sets `thought_level` (low, medium, high; xhigh and max take high). The bridge writes the levels with the model list.
- After each change the bridge sends `{ type: 'system', subtype: 'status', permissionMode, effort }` with the values that hold. The same code serves Hermes, Cursor and DeepSeek if they name modes or a `thought_level`; only Antigravity is checked live, so only it has the effort cap.
- One store: an ACP session id is a conversation id of the terminal (`agy --conversation <id>`). agy indexes all conversations in `~/.gemini/antigravity-cli/conversation_summaries.db` (folders as `workspace_uris`, times, title).
- Resume: History lists the `agy-chat` transcripts and, from the index, the other conversations (`agyChats`; harness `antigravity`). In chat only a resume starts the bridge with `MEOWTTY_AGY_RESUME`: `session/load`. A transcript that has the chat skips the replay of old messages; a missing or empty one gets it (`replayLines`). In the terminal a resume runs `agy --conversation <id>` with the mode (`--mode`, `--dangerously-skip-permissions`) and the effort (`agyTerminalCommand` in `harness.js`).
- The terminal chat view: agy writes each conversation to `brain/<id>/.system_generated/logs/transcript.jsonl`. `agyTranscript` (`parsers.js`) reads it: USER_INPUT (the text in `<USER_REQUEST>`), PLANNER_RESPONSE (thinking, text, tool calls with no ids, args as JSON text) and GENERIC (the results, in the order of the calls). The subagent tabs use the same reader. A terminal window follows the conversation it resumed, else `agyTerminalConversation`.
  A subagent in the terminal: the GENERIC result of an `invoke_subagent` call says "Created the following subagent:" with the child `conversationId`. The result item gets `running` and `child`. The first `[Message] sender=<child id>` SYSTEM_MESSAGE in the parent ends the tab (a `notice` with the call id). Show Steps finds the child of a terminal call (`agy<step>.<n>`) through that result (`terminalChild` in `agy-subagents.js`); the report of the child counts as its end, because a terminal writes no idle message. The `step_index` of the transcript is the `idx` of the `steps` table in `conversations/<id>.db`.
- Switch: both ways. Chat only to terminal resumes the session id. The terminal to chat only takes the conversation of the window: the resumed id, else the newest conversation of the folder with a user message after the window started (`agyTerminalConversation`). The bridge then gets `MEOWTTY_AGY_REPLAY=1`: the replay replaces the transcript, so the turns of the terminal show.
- Model list: at each start the bridge writes `availableModels` to `~/.cache/meowtty/agy-models.json`; the `models` adapter reads it (empty until the first chat-only start).
- The bridge writes your messages and the folder (`cwd`) into the transcript: the chat keeps them after a reload, and History takes the title from them.
- Images: the bridge sends them, not seen.
- Subagents (`agy-subagents.js`): `invoke_subagent` comes done at once and the turn ends; ACP says nothing at the end. agy writes `~/.gemini/antigravity-cli/brain/<chat>/.system_generated/`: `subagents/<id>.json` (role; state stays ALIVE), `messages/*.json` (the first names the ACP `toolCallId`; at the end the parent gets "Subagent <id> has gone idle..." with the last reply), `logs/transcript.jsonl` (steps).
- The bridge writes it as a running `Task` ("Async agent launched") and polls every 3 s. At the end it writes a task notification: the tab ends. No new turn.
- agy then answers on its own (text, `usage_update`, no turn end): the bridge writes it after 1.5 s. A subagent that needs a permission waits for the next turn.

## Usage

`agy` shows quotas only in its `/usage` panel (a weekly limit for each model group; Gemini and Claude/GPT). meowttyd runs it in a hidden window (`agyUsage`, message `agy-usage`) and the Antigravity page of Settings, Agents shows the result. Sign in there opens a terminal chat.
