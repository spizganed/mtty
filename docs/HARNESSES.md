# Harness chat features

One list of the chat features, and the state of each harness. Goal: Codex, OpenCode and Oh My Pi reach the level of Claude Code, and stay there.

Hermes (`hermes`, Nous Research) runs in the terminal, or in chat only over ACP (`hermes acp` through `acp-bridge.mjs`, 2026-11-12), with resume and a model list as for Antigravity. Installer: `hermes-agent.nousresearch.com/install.sh` (linux-arm64 is supported), run with `--skip-computer-use` (cua-driver needs X11). It passes under fastroot since 2026-11-11 (hard links in `/.l2s`, `dlopen` patching); pnpm copies files (`pnpm_config_package_import_method`). Hermes keeps its own provider (`hermes model`). The Dev app uses the plugin `claude-subscription-directsdk-experimental` with Haiku: it runs the real `claude` program. Antigravity (`agy`, Google) has a chat view since 2026-11-10 (`acp-bridge.mjs`); in chat only it resumes from History and has a model list (2026-11-11). Install and remove both in Settings, Agents.

DeepSeek Harness (`deepseek`, `dsh`, npm `@deepseek-ai/dsh`, MIT, preview) runs only in chat only, over ACP (`dsh --profile acp`, 2026-11-15). It has no terminal interface: a new session is always chat only. Its models come as ACP `configOptions` (`modelOption` in `acp-bridge.mjs`: id "provider/model"); resume uses `session/resume`, which does not replay the chat. Its sandbox needs bwrap or Landlock, which do not run under fastroot: meowttyd sets `DSH_PERMISSION_MODE=danger-full-access`, and dsh then runs commands with no permission request. Its approval policy `ask` asks only for a step out of the sandbox, so with no sandbox it asks nothing (tested 2026-11-15). The context ring comes from its `usage_update` (tokens used, window size). Providers and keys live in `~/.dsh` (`cordis.patch.yml`, `.env`): the user sets them, not the app. It asks Node 24.9 or newer but runs on the Node 22 of the npm agents.

Harnesses: Claude Code (`claude`; the OpenRouter and Go proxy variants are Claude Code too), Codex, OpenCode, Oh My Pi (`omp`, in the code `pi`), pi (`pi`, in the code `pimono`; it shares the bridge, the keys and the chat reader of Oh My Pi).
The shell and the local model have no chat view.

## States

- **works**: the code does it and a test or a phone run showed it.
- **code**: the code does it. No test, no phone run on record.
- **missing**: the code does not do it.
- **?**: not checked yet. The smoke run (step 3) or a code read must answer.

The source for each state is in the last column. Change a state only with a test or a run that shows it.

## Features

| Feature | Claude Code | Codex | OpenCode | Oh My Pi | Where |
|---|---|---|---|---|---|
| Send a text (paste, then Enter) | works | works | works | works | `send` in `server.js` |
| Image with text | works | code | code | missing (an `@path` mention) | `sendWithFiles`: `native` list |
| Image with no text | works | ? | ? | missing | `send`: empty text sends only Enter |
| Many files at once | works | ? | ? | code (mentions) | `sendWithFiles` |
| Queued message in a running turn | works | ? | ? | ? | Claude Code: its own queue, the queued message as its bubble, take-back with Up and Ctrl+U (`claudeUnqueue`, tested 2026-11-06). Others: `queues`, `drainQueue`, the busy test differs |
| Busy and idle | works (`steadyBusy`) | code (`CODEX_WORKING`) | code (spinner) | ? | `screenState`, `busyNow` |
| Stop | ? | ? | ? | ? | read `server.js` for the key |
| Live reply while a turn runs | chat only: the stream; terminal: none, the transcript only (2026-11-15) | ? | ? | ? | `readHeadless` in `server.js` |
| Chat items from the transcript | works | works (fixture `codex/rollout-hi-and-echo.jsonl`, Codex 0.166) | works (fixture `opencode/export-hi-and-echo.json`) | code (`piItems`, none) | `parsers.js`, `parsers.test.js` |
| Tool cards | works | works (fixture; the tool is `custom_tool_call` `exec`) | works (fixture; `shell` maps to `Bash` since 2026-11-05) | code | the `*Items` functions |
| Thinking cards | works | code (reasoning) | missing (the export has `reasoning`; `opencodeItems` drops it) | ? | the `*Items` functions |
| Approval card | works | parser only (`parsePrompt`) | ? | ? | `STATUS.md`: Codex runs with `-a on-request` |
| Model picker | works | code (`codexSwitch`) | code (`ocSwitchModel`) | code (`piModels`) | `modelList`, `switchModel` |
| Effort picker | works | code (`codexSwitch`) | code (`ocSwitchEffort`) | code | `effort` message in `server.js` |
| Usage | works | code (`codexUsage`) | code (`ocUsage`) | code (`piUsage`) | the reader in `server.js` |
| Resume from History | works | code (`cxResume`) | code (`ocResume`) | code (`piCommand` resume) | `harnessCommand`, `newSession` |
| Sign-in card | works | code (`codexLogin`) | code (`opencode auth`) | ? | `server.js` |
| Slash commands list | works | missing (empty list) | code (`OPENCODE_COMMANDS`) | code (`PI_COMMANDS`) | `commands()` in `server.js` |
| Known bug | none open | none seen since the PTY host | a new window can show an older chat; the chat read is slow after a fresh start | ? | `STATUS.md` |

## Rules

1. A chat fix for one harness adds or changes a row in this list.
2. Then check the same row for the other harnesses and write the result in the list.
3. A state `works` needs a fixture test in `meowttyd/*.test.js` or a smoke run. A state `code` does not.

## Next steps

1. Fill each `?` with a code read.
2. Fixtures: real transcripts and screen captures of each harness in `meowttyd/fixtures/<harness>/`, with tests in `meowttyd/fixtures.test.js`. Done (2026-11-05): OpenCode export and Codex rollout. Open: Oh My Pi (its chat data is the JSON lines of `pi-bridge.ts` on a socket, not a file: meowttyd needs a debug switch that writes them to a file; models: `opencode-zen/deepseek-v4.1-flash-free` needs no key), screen captures (busy, idle, approval) for all.
3. Smoke run: `node ~/projects/whiskerADB-meowtty/tests/run.mjs --harness codex|opencode|omp` sends the same steps with `pt` in the Dev app and checks the chat items. Use cheap models.
