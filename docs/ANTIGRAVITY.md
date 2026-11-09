# Antigravity CLI (agy): notes for the chat view

Source: the official docs at antigravity.google/docs/cli (headless, ACP), read on 2026-11-09. Not run yet: `agy` crashes on fastroot (`tools/fastroot/docs/GAPS.md`).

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
(Google account), `oauth-business` and `gemini-api-key` (reads `GEMINI_API_KEY` from the environment). A key from Google AI Studio would be the free route without a browser sign-in.

## Free tier

Third-party sources describe a free plan with weekly limits. Google gives no exact numbers. Gemini CLI ended for free accounts on 2026-06-18; `agy` replaced it. Not checked on Google's pricing page.

## Open questions

- Does `agy` run on fastroot? It crashes at start. Fix fastroot first, or test the binary on the proot engine of the Dev app.
- Is it allowed to start `agy` from another app and use the user's sign-in? A forum thread asks this (discuss.ai.google.dev, 2026-09-15). No answer was read. The user signs in to the official binary, and MeowTTY never touches the token.

## Plan

One `agent/acp-bridge.mjs`, as `codex-bridge.mjs` is for Codex: it speaks ACP to `agy acp` (or `hermes acp`) and the Claude stream to agentd. Test it with a fake ACP agent first.
Hermes gets no chat view for now (the user, 2026-11-09). The bridge keeps the agent name in a setting, so Hermes can join later.
