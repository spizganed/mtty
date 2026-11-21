# oh-my-pi (omp) as the pi harness

This is a reference for how MeowTTY runs Oh My Pi. It is for developers. Facts come from a test on the Dev Ubuntu (2026-11-03). omp is `can1357/oh-my-pi` (MIT, TypeScript and Rust), a fork of pi. Command: `omp`. Version tested: 18.16.0.
The harness id is `omp` (pi is `pimono`). In the code both are the kind `pi` (`docs/HARNESSES.md`).

## What works

- Install: `curl -fsSL https://omp.sh/install | sh -s -- --binary`. The script fetches `omp-linux-arm64`, checks its SHA-256 and puts it in `~/.local/bin/omp`. One file of 237 MB. Pin a version with `--ref v<version>`. It was tested under proot; fastroot is the default engine now.
- In a terminal window our extension `meowttyd/pi-bridge.ts` loads with `omp -e`. Chat only runs `omp --mode rpc` through `pi-rpc-bridge.mjs` (`docs/PI-RPC.md`). The events have the same shape as in pi: `start`, `thinking`, `agent_start`, `delta` (text and thinking), `message_end`, `tool_execution_*`, `agent_end`, with `getContextUsage()`, the model and the thinking level.
- `--session-dir`, `--model provider/id`, `--thinking` and `-c` exist. `PI_CODING_AGENT_DIR` sets the agent folder.
- The session JSONL has the same `message` entries as pi (`user`, `assistant`, `toolResult`; `text`, `thinking`, `toolCall`). `piItems` in `server.js` reads it. A tool call has one more argument, `i` (the intent).
- `~/.config/meowtty/omp.sh` starts omp. It loads `opencode.env` and `omp.env`, sets `OMP_SKIP_SETUP=1` and `PI_CODING_AGENT_DIR`, and adds `--allow-home` (else omp moves a session that starts in `~` to a temp folder).
- The model list comes from `omp models --json`. omp reads our `models.json`, so the local models work too.
- `local-lfm.sh pi install` installs omp and removes the pi npm packages. meowttyd runs it once on a system that still has pi.
- The system update runs the omp install script again.

## Open

- Logins: omp does not read `auth.json`. It keeps credentials in `agent.db` (SQLite). API keys work through environment variables. Subscription logins (Claude, ChatGPT) go through `/login` in the omp TUI.
- Warning on each start: "SQLite lock protection is unavailable with this Bun build". omp warns that tools that read `~/.omp` databases can corrupt them.
- Not tested: a Local AI model, resume of an older pi chat, `/login` for a Claude or ChatGPT plan.
