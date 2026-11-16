# Harness features

This is a reference for what each agent (harness) can do in MeowTTY, and a how-to for keeping the agents level. It is for developers who change a parser or a bridge.
The truth is the feature table in `meowttyd/agents.js` (`AGENT_PARTS`). `meowttyd/agents.test.js` checks that each kind names every part. The app gets the `caps` booleans from the same table (`docs/PROTOCOL.md`).
Goal: Codex, OpenCode and Oh My Pi reach the level of Claude Code and stay there.

## The agents

- **Claude Code** (`claude`): also the accounts and the OpenRouter and Go variants (any harness command with `claude` in it).
- **Codex**, **OpenCode**: terminal, or chat only through a bridge.
- **Oh My Pi** (`omp`) and **pi** (`pimono`): terminal only. They share the bridge extension `pi-bridge.ts`, the keys and the chat reader. In the code both are the kind `pi`.
- **ACP agents** (chat only over `acp-bridge.mjs`): Hermes (`hermes acp`), Antigravity (`agy acp`), Cursor (`cursor-agent acp`) and DeepSeek Harness (`dsh --profile acp`). Hermes, Antigravity and Cursor also run in a terminal.
- **Shell** and any harness from `harness.json`: terminal only, no chat view.

## What each agent can do

From `capsOf` in `agents.js` (a "yes" means that the code does it in at least one mode):

| Feature | Claude Code | Codex | OpenCode | pi, Oh My Pi | Hermes | Antigravity, Cursor | DeepSeek |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Terminal | yes | yes | yes | yes | yes | yes | no |
| Chat only | yes | yes | yes | no | yes | yes | yes |
| Switch terminal and chat only | both ways | chat to terminal only (`codex resume`) | no | no | both ways | no | no |
| Image attach | yes | yes | yes | yes (terminal, an `@path` mention) | yes | yes | yes (chat) |
| Stop | yes | yes | yes | yes (terminal) | yes | yes | yes (chat) |
| Model and effort | yes | yes | yes | yes | model only | model only | model only |
| Show Steps (subagents) | yes | no | yes | yes | yes | no | no |
| Resume from History | yes | yes | yes | yes (terminal) | yes | chat only | chat only |
| Slash hints | yes | yes | yes | yes | yes | yes | yes |

How an image goes in (`PROTOCOL-CHAT.md`, Attachments): Claude Code, Codex and OpenCode in the terminal get the pasted path. In chat only, Claude Code gets an image block, Codex `localImage`, OpenCode a file part and an ACP agent an image block or a `resource_link`.

## Notes per agent

**Hermes** (`hermes`, Nous Research) runs in the terminal, or chat only over ACP with resume and a model list.
- Installer: `hermes-agent.nousresearch.com/install.sh` (linux-arm64 works), run with `--skip-computer-use` (cua-driver needs X11). Install and remove both in Settings, Agents.
- It passes under fastroot (hard links in `/.l2s`, `dlopen` patching). pnpm copies files (`pnpm_config_package_import_method`).
- Hermes keeps its own provider (`hermes model`). The Dev app uses the plugin `claude-subscription-directsdk-experimental` with Haiku: it runs the real `claude` program.
- The terminal and the chat keep one conversation (`hermes chat -r`). The terminal chat is read from `~/.hermes/state.db`.

**Antigravity** (`agy`, Google): a chat view through `acp-bridge.mjs`. In chat only it resumes from History and has a model list.

**DeepSeek Harness** (`deepseek`, `dsh`, npm `@deepseek-ai/dsh`, MIT, preview) runs only in chat only, so a new session is always chat only.
- Models come as ACP `configOptions` (`modelOption` in `acp-bridge.mjs`: id "provider/model"). Resume uses `session/resume`, which does not replay the chat.
- Its sandbox needs bwrap or Landlock, which do not run under fastroot. meowttyd sets `DSH_PERMISSION_MODE=danger-full-access`, and `dsh` then runs commands with no permission request. Its approval policy `ask` asks only for a step out of the sandbox, so with no sandbox it asks nothing.
- The context ring comes from its `usage_update` (tokens used, window size).
- Providers and keys live in `~/.dsh` (`cordis.patch.yml`, `.env`): the user sets them, not the app. It asks for Node 24.9 or newer but runs on the Node 22 of the npm agents.

**Codex.** The approval card works in the parser only; Codex runs with `-s danger-full-access -a on-request`. Chat only has the question form and file-change approval mapped from the schema but never run live. It has no plan mode. Details: `docs/CLAUDE-FEATURES.md`.

**OpenCode.** A new window can show an older chat. The chat read comes from its 2.x database. In chat only there is no permission card, image or resume seen live.

## How to keep the agents level

1. A chat fix for one harness changes its row in `agents.js` or its parser. Then check the same row for the other harnesses.
2. A feature counts as done when a fixture test or a smoke run shows it. Fixtures are real transcripts and screens in `meowttyd/fixtures/<harness>/` with tests in `meowttyd/fixtures.test.js`. They exist for Claude Code (hook payloads and screens), Codex (`rollout-hi-and-echo.jsonl`) and OpenCode (`export-hi-and-echo.json`); `fake-acp.mjs` fakes an ACP agent.
3. Smoke run: `node ~/projects/whiskerADB-meowtty/tests/run.mjs` starts meowttyd and checks the protocol. `tests/claude-canary.mjs` there runs a real Claude Code. A per-harness smoke run for Codex, OpenCode and Oh My Pi does not exist yet; use `pt` in the Dev app with a cheap model.

Open: fixtures for Oh My Pi (its chat data is the JSON lines of `pi-bridge.ts` on a socket, not a file, so meowttyd needs a debug switch that writes them to a file; the model `opencode-zen/deepseek-v4.1-flash-free` needs no key) and screen captures (busy, idle, approval) for all agents.
