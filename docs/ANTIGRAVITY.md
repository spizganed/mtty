# Antigravity CLI (agy): notes for the chat view

This is a reference for how MeowTTY drives `agy`: the two ways to talk to it, the sign-in, the terms and the chat bridge. It is for developers.
Source: the official docs at antigravity.google/docs/cli (headless, ACP). `agy` 1.5.3 runs on fastroot (`tools/fastroot/docs/GAPS.md`). Sign-in: Google account (`oauth-personal`).

## Two ways to drive it

**`agy acp`** (the plan). An ACP server: JSON-RPC over stdio, protocol version 1, named "Antigravity ACP Server". It gives what a chat view needs:
tool calls and diffs as they run, permission requests that pause the turn (Allow or Deny), slash commands, titles, images, questions,
steering (a prompt during a turn steers it), cancel, and sessions (load, resume, list, close). Options: a model picker and a thinking level (Low, Medium, High, Extra, Max).
Your permission rules still apply: an action that a rule allows or denies does not ask. `--dangerously-skip-permissions` in `args` skips all prompts.

**`agy -p`** (headless). One prompt for each process, or `--input-format stream-json --output-format stream-json` for one process with many turns.
Events: `init`, `step_update` (`step_type` user_input, agent_response with `text_delta`, tool with `tool_info`, checkpoint), `result` (status, usage).
Headless has no permission requests: an action that needs approval is soft-denied. Slash commands such as `/model` end the stream. This is the weaker fit.

## Sign-in

Cached credentials from one interactive `agy` run, or `agy acp --login`. Without them: error -32000 "Authentication required". The auth methods are `oauth-personal`
(Google account), `oauth-business` and `gemini-api-key`. Key route (official docs): set `modelProvider` to `gemini` in `~/.gemini/antigravity-cli/settings.json`
and export `GEMINI_API_KEY`. `agy` skips the sign-in screen. It does not read `.env` files or `GOOGLE_API_KEY`. If the key is unset while `modelProvider` is `gemini`, `agy` does not start.
meowttyd writes `agy.sh` (`meowttyd/server.js`, `antigravity` in the harness list): it runs `agy` with the Google Gemini key of the Oh My Pi accounts, if any, else the Google sign-in.

## Free tier

Third-party sources describe a free plan with weekly limits. Google gives no exact numbers. Gemini CLI ended for free accounts on 2026-06-18; `agy` replaced it. Not checked on the pricing page of Google.

## Terms (forum reports, not the official text)

- Section 6 of the Antigravity Additional Terms bars third-party clients that use Antigravity OAuth. Suspensions (403) are reported.
- Replies that look like Google staff say: running the official `agy` binary locally under your own account, also headless from a script, is allowed.
  An MCP bridge for third-party agents is not. Third-party ACP clients get Gemini models only.
- Safe route for MeowTTY: the user signs in to the official binary, or uses a Google AI Studio key. MeowTTY never touches the OAuth token. Ask Google before a public release.

## Chat only

`meowttyd/acp-bridge.mjs` runs `agy acp` and speaks the Claude stream to meowttyd, as `codex-bridge.mjs` does for Codex (`acpHeadlessCommand` in `server.js`, transcript in `~/.local/share/meowtty/agy-chat`).
- ACP facts seen on `agy` 1.5.3: `session/new` returns `models.availableModels`; the model id carries the thinking level (`gemini-3.8-flash-low`). A tool call is `tool_call`, then `tool_call_update`; `kind` is execute, edit or read.
- `session/request_permission` (options `allow` and `deny`) becomes a `can_use_tool` card. Bypass mode allows all. Tests: `meowttyd/acp-bridge.test.js` with `fixtures/fake-acp.mjs`. Live test in the Dev app: a command ran after the app allowed it.
- Resume: History lists `agy-chat` transcripts (harness `antigravity`). A resume starts the bridge with `MEOWTTY_AGY_RESUME`: `session/load`, and the replay of old messages is skipped (the transcript has them). Chat only; the terminal mode refuses a resume.
- Model list: at each start the bridge writes `availableModels` to `~/.cache/meowtty/agy-models.json`; the `models` adapter reads it. Empty until the first chat-only start. The id holds the thinking level.
- The bridge writes your messages and the folder (`cwd`) into the transcript: the chat keeps them after a reload, and History takes the title from them.
- Not built: images (the bridge sends them, not seen), Hermes (same bridge, another command).

## Usage

`agy` shows quotas only in its `/usage` panel (a weekly limit for each model group; Gemini and Claude/GPT). meowttyd runs it in a hidden window (`agyUsage`, message `agy-usage`) and the Antigravity page of Settings, Agents shows the result. Sign in there opens a terminal chat.
