# pi and Oh My Pi: chat only

How MeowTTY runs pi (`pimono`) and Oh My Pi (`omp`) with no terminal screen. Source: the docs of pi 1.6.0 (rpc, rpc-commands, json and rpc-extension-ui in the docs folder of the npm package `@earendil-works/pi-coding-agent`). Checked against pi 1.6.0 and Oh My Pi 19.0.1 on this phone.

## The parts

- `meowttyd/pi-rpc-bridge.mjs` runs `<omp.sh|pimono.sh> --mode rpc --session-dir "$MEOWTTY_STATUS.pi"` (plus `--model`, `--thinking`, `-c`). It speaks the Claude stream to meowttyd, as `codex-bridge.mjs` does (`piHeadlessCommand` in `server.js`).
- The chat is the session file that pi writes to the session folder of the window. The terminal mode writes the same folder, so `readPi` reads one store in both modes.
- The terminal gets the live text and the usage from the socket of the extension `pi-bridge.ts`. Chat only gets them from the stream of the bridge (`headlessState`); it loads no extension.
- The local models harness (`local`) runs Oh My Pi too: chat only starts the llama.cpp server with `local-lfm.sh`, then the same bridge on `local-<model>/<model>` with thinking off.

## The stream

pi writes JSON records, one for each line. Only LF ends a record: Node `readline` also ends a line at U+2028 and U+2029, which JSON allows in a string, so the bridge splits by hand (`lfRecords`).

| pi event | Claude stream |
| --- | --- |
| `agent_start` (the first of a run) | `stream_event` `message_start` (busy) |
| `message_update` `text_delta`, `thinking_delta` | `content_block_delta` (the live text) |
| `message_update` `text_start`, `thinking_start`, `toolcall_start` | `content_block_start` (a new block) |
| `message_end` of an assistant message | `assistant` with no content and the usage (the live block ends; the file has the message) |
| `thinking_level_changed` | `system` `status` with `effort` |
| `agent_settled` | `result`: the cost of the run, `stop_reason: cancelled` after an abort, the error of a failed message |

An `agent_start` while busy (a retry) starts no new turn. `agent_end` is not the end: retries, compaction and queued messages can follow; `agent_settled` is.

## Commands

- A message: `prompt` with the text and the images (base64 of the file that meowttyd kept). During a turn it goes with `streamingBehavior: steer`.
- Stop: `abort`. Model: `set_model` with `provider` and `modelId` from "provider/model". Effort: `set_thinking_level` (off, minimal, low, medium, high, xhigh, max).
- The TUI commands of pi do not run in RPC mode. The bridge answers `/model`, `/new` (`new_session`), `/compact`, `/status` and `/help`. It writes the reply to its notes (`~/.local/share/meowtty/pi-chat/<session file name>.jsonl`); meowttyd merges them into the chat by time.
- The slash hints: the commands of the bridge, then `get_commands` (skills, prompt templates, extension commands).
- A dialog of an extension (`extension_ui_request` `select`, `confirm`, `input`, `editor`) becomes the question form of the app. The answer goes back as `extension_ui_response`. `notify`, `setStatus`, `setWidget` and `setTitle` need no answer and show nothing.

## The conversation id

The id is the name of the session file (`get_state` `sessionFile`). History lists pi chats by the same name. A switch between the modes passes it as `restore`: `freshStatus` copies that file into the new session folder, and the other mode starts with `-c`.

## Start and failures

- The bridge waits 30 s for `get_state`. Oh My Pi 19 with a model it cannot find prints "Did you mean" and waits: the bridge then ends the turn with the last lines of stderr. A pi that stops before it is ready ends the same way.
- pi has no permission requests: it runs every tool. The mode pill has no mode for it.
- The free OpenCode models answer pi with 429 ("Free models work in OpenCode"). They work in OpenCode only.
