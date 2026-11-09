# Antigravity CLI (agy): notes for the chat view

Source: the official docs at antigravity.google/docs/cli (headless, ACP), read on 2026-11-09. `agy` 1.5.3 runs on fastroot since 2026-11-09 (it crashed before: `tools/fastroot/docs/GAPS.md`). Sign-in: Google account (`oauth-personal`).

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
(Google account), `oauth-business` and `gemini-api-key`. Key route (official docs, read 2026-11-09): set `modelProvider` to `gemini` in `~/.gemini/antigravity-cli/settings.json`
and export `GEMINI_API_KEY`. `agy` skips the sign-in screen. It does not read `.env` files or `GOOGLE_API_KEY`. If the key is unset while `modelProvider` is `gemini`, `agy` does not start.
The UI has no field for it yet: the Antigravity card only says "sign in in the terminal" (`agentd/server.js`, `HARNESSES_INFO.antigravity`).

## Free tier

Third-party sources describe a free plan with weekly limits. Google gives no exact numbers. Gemini CLI ended for free accounts on 2026-06-18; `agy` replaced it. Not checked on Google's pricing page.

## Terms (forum reports, not the official text)

- Section 6 of the Antigravity Additional Terms bars third-party clients that use Antigravity OAuth. Suspensions (403) are reported.
- Replies that look like Google staff say: running the official `agy` binary locally under your own account, also headless from a script, is allowed.
  An MCP bridge for third-party agents is not. Third-party ACP clients get Gemini models only.
- Safe route for MeowTTY: the user signs in to the official binary, or uses a Google AI Studio key. MeowTTY never touches the OAuth token. Ask Google before a public release.

## Plan

One `agent/acp-bridge.mjs`, as `codex-bridge.mjs` is for Codex: it speaks ACP to `agy acp` (or `hermes acp`) and the Claude stream to agentd. Test it with a fake ACP agent first.
Hermes gets no chat view for now (the user, 2026-11-09). The bridge keeps the agent name in a setting, so Hermes can join later.
