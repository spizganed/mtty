# pi and Oh My Pi: chat only

How mtty runs pi (`pimono`) and Oh My Pi (`omp`) with no terminal screen. Source: the docs of pi 1.6.0 (rpc, rpc-commands, json and rpc-extension-ui in the docs folder of the npm package `@earendil-works/pi-coding-agent`). Checked against pi 1.6.0 and Oh My Pi 19.0.1 on this phone.

## The parts

- `mttyd pi-bridge` (`mttyd-rs/src/pi_bridge/`) runs `<omp.sh|pimono.sh> --mode rpc --session-dir "$MTTY_STATUS.pi"` (plus `--model`, `--thinking`, `-c`). It emits the Claude `stream-json` shape to mttyd (`pi_headless_command` in `agents/commands.rs`).
- The chat is the session file that pi writes to the session folder of the window. The chat list and chat only read the same store (`pi_items` in `history/items.rs`).
- Live text and usage come from the bridge stdout stream (`StreamState` in `chat/headless.rs`). Terminal mode runs as a plain terminal with no extension.

## The stream

pi writes JSON records, one for each line. Only LF ends a record: JSON allows U+2028 and U+2029 in a string, so the bridge splits on LF bytes only (`LfRecords`).

| pi event | Claude stream |
| --- | --- |
| `agent_start` (the first of a run) | `stream_event` `message_start` (busy) |
| `message_update` `text_delta`, `thinking_delta` | `content_block_delta` (the live text) |
| `message_update` `text_start`, `thinking_start`, `toolcall_start` | `content_block_start` (a new block) |
| `message_end` of an assistant message | `assistant` with no content and the usage (the live block ends; the file has the message) |
| each `toolCall` of that message | `system` `tool_started` (the step count, and no silence line while a tool runs) |
| `message_end` of a `toolResult` | `system` `tool_ended` |
| `thinking_level_changed` | `system` `status` with `effort` |
| `agent_settled` | `result`: the cost of the run, `stop_reason: cancelled` after an abort, the error of a failed message |

An `agent_start` while busy (a retry) starts no new turn. `agent_end` is not the end: retries, compaction and queued messages can follow; `agent_settled` is.

Oh My Pi (19.8.11) has no `agent_settled`. `prompt_result` ends the turn of a message (`status`: completed, aborted or error, with `error.message`). `session_settled` ends a run that a background job started. A `prompt_result` with `agentInvoked` false (the message failed before the agent, or was a command) ends a turn only when no run is live.

## Commands

- A message: `prompt` with the text and the images (base64 of the file that mttyd kept). During a turn it goes with `streamingBehavior: steer`.
- Stop: `abort`. Model: `set_model` with `provider` and `modelId` from "provider/model". Effort: `set_thinking_level` (off, minimal, low, medium, high, xhigh, max).
- The TUI commands of pi do not run in RPC mode. The bridge answers `/model`, `/new` (`new_session`), `/compact`, `/status` and `/help`. It writes the reply to its notes (`~/.local/share/mtty/pi-chat/<session file name>.jsonl`); mttyd merges them into the chat by time.
- The slash hints: the commands of the bridge, then `get_commands` (skills, prompt templates, extension commands).
- A dialog of an extension (`extension_ui_request` `select`, `confirm`, `input`, `editor`) becomes the question form of the app. The answer goes back as `extension_ui_response`. `notify`, `setStatus`, `setWidget` and `setTitle` need no answer and show nothing.

## The conversation id

The id is the name of the session file (`get_state` `sessionFile`). The chat list shows pi chats by the same name. A resume copies that file into the new session folder and starts with `-c`.

## Start and failures

- The bridge waits 30 s for `get_state`. Oh My Pi 19 with a model it cannot find prints "Did you mean" and waits: the bridge then ends the turn with the last lines of stderr. A pi that stops before it is ready ends the same way. The bridge sends one error result, then ends.
- pi has no permission requests: it runs every tool. The mode pill has no mode for it.
- The free OpenCode models answer pi with 429 ("Free models work in OpenCode"). They work in OpenCode only.
