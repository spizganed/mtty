# oh-my-pi (omp) as the pi harness

Research of 2026-11-03 in the Dev Ubuntu. omp is `can1357/oh-my-pi` (MIT, TypeScript and Rust, about 37 600 stars), a fork of pi. Command: `omp`. Version tested: 18.16.0.

## What works

- Install: `curl -fsSL https://omp.sh/install | sh -s -- --binary`. The script fetches `omp-linux-arm64` from `build.stencil.so`, checks its SHA-256 and puts it in `~/.local/bin/omp`. One file of 237 MB. It runs under proot. Pin a version with `--ref v<version>`. Alpine needs `apk add libstdc++ libgcc`.
- Our bridge `agentd/pi-bridge.ts` loads with `omp -e`. The events have the same shape as in pi: `start`, `thinking`, `agent_start`, `delta` (text and thinking), `message_end`, `tool_execution_*`, `agent_end`, with `getContextUsage()`, the model and the thinking level.
- `--session-dir`, `--model provider/id`, `--thinking` and `-c` exist. `PI_CODING_AGENT_DIR` sets the agent folder.
- The session JSONL has the same `message` entries as pi (`user`, `assistant`, `toolResult`; `text`, `thinking`, `toolCall`). `piItems` in `server.js` reads it. A tool call has one more argument, `i` (the intent, for example "Running echo command").
- OpenCode Go: `OPENCODE_API_KEY` in the environment works (`opencode-go/glm-5.3` answered).

## Differences that need work

- Prompts from the app: omp queues `deliverAs: "followUp"` even when the agent is idle. The bridge now sends no `deliverAs` when idle (fixed; pi works the same way with it).
- First start: omp shows a setup wizard. `OMP_SKIP_SETUP=1` skips it.
- Logins: omp does not read `auth.json`. It keeps credentials in `agent.db` (SQLite). API keys work through environment variables. Subscription logins (Claude, ChatGPT) go through `/login` in the omp TUI.
- `--list-models` does not exist. Find the omp command for the model list (docs/models.md (in the oh-my-pi repo) of omp) for `piModels` in `server.js`.
- `pi update`: omp updates itself with its install script; check `omp update`.
- Local models (`local-lfm.sh`, `--provider local-<model>`): omp reads its providers from its own config (`models.yml`, docs/models.md (in the oh-my-pi repo)). Port the local provider entry.
- The pi web extension (`PI_WEB`): omp has web search built in. Drop it.
- Warning on each start: "SQLite lock protection is unavailable with this Bun build". omp warns that tools that read `~/.omp` databases can corrupt them.

## Swap (done 2026-11-03, the user decided)

1. agentd: install and remove omp (binary script); the run command `OMP_SKIP_SETUP=1 omp -e pi-bridge.ts ...` with the keys from `opencode.env` and the OpenRouter key in the environment; the model list; drop `PI_WEB`.
2. Logins: the Go and OpenRouter keys as environment variables. The Claude and ChatGPT sign-in through `/login` in the terminal tab.
3. The local provider in the omp config.
4. Settings, Agents and the first-run card: the name "Oh My Pi", the size (237 MB), the install command.
5. Tests: `node --test agentd/*.test.js`, the whiskerADB-meowtty tests, a chat in the Dev app.

Done in agentd:
- The harness id stays `pi` inside the code; the app shows "Oh My Pi".
- `~/.config/meowtty/omp.sh` starts omp: it loads `opencode.env` and `omp.env` (the keys of `pi-agent/auth.json`, written by agentd at start and at each key change), sets `OMP_SKIP_SETUP=1` and `PI_CODING_AGENT_DIR`. The run command adds `--allow-home` (else omp moves a session that starts in `~` to a temp folder).
- `local-lfm.sh pi install` installs omp and removes the pi npm packages. agentd runs it once on a system that still has pi.
- The model list comes from `omp models --json`. omp reads our `models.json`, so the local models work as before.
- `meowtty-web.ts` is gone (omp has web search). The system update runs the omp install script again.
- Tested in the Dev app: the move from pi, a chat on `opencode-go/glm-5.3` with a Bash tool call, the chat view (user, thinking, tool, result, text).
- Not tested: a Local AI model, resume of an older pi chat, `/login` for a Claude or ChatGPT plan.
