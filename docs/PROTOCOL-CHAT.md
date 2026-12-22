# mttyd protocol: chat

This file is the reference for the chat part of `PROTOCOL.md`: the items of a `chat` message and the rules for images that the user sends.
The `caps` of each agent are in `PROTOCOL.md` (`sessions`) and come from `mttyd-rs/src/agents/table.rs`. The `subagent` request and its reply are in `PROTOCOL.md` too.

## Chat items

A `chat` message carries items. An item is one of:
- `{ id, kind: 'user', text }`: a message of the user (also one sent during a turn: a `queued_command` of the transcript)
- `{ id, kind: 'notice', text, task?, event?, status?, tool? }`: a system line: a scheduled prompt (one muted line), or with `task: true` a task notification (`<task-notification>` of Claude Code, or of the ACP bridge for a subagent that ended): a background task ended (`status`: completed, failed, killed or stopped) or a monitor saw `event` (no `status`). `tool` names the call that started the task. The app shows a task notification as its own row with an icon for the status
- `{ id, kind: 'text', text }`: a reply in Markdown
- `{ id, kind: 'thinking', text }`: the reasoning of the agent (the app shows a thinking card)
- `{ id, kind: 'error', text }`: an error that the agent reported
- `{ id, kind: 'tool', name, input, subagent?, harness?, model?, effort?, delegateId? }`: a tool call. A second item with the same id replaces the card (new input, a plan update). `TodoWrite` with `input.todos` ([{ content, status }]) is a checklist card: Claude Code and OpenCode write it, mttyd maps Codex `update_plan` and the ACP `plan` update to it. Long strings end after 4000 characters. `subagent: true`: the call starts a subagent (native or `mtty-delegate` / MCP `delegate`). `harness`, `model` and `effort` name the CLI, model and effort of the subagent.
- `{ id, kind: 'result', tool, error, text, images, running?, subagent?, harness?, delegateId? }`: the result of the tool call with the id `tool`. `images` holds image sources.
  `running: true` on a call that starts no subagent: the text is the live output of a command that runs now (an ACP client terminal, id `<tool>.live`); the real result replaces it.
  `running: true` on a subagent call: the subagent works on after this result (a background subagent of Claude Code), until a `notice` with `tool` names the call. `subagent: true`: the call starts a subagent (a Claude Code `SendMessage` that resumed one).
  Why on the result: the items come one by one, and the state changes with the result, not with the call.
- `{ id, kind: 'image', src }`: an image the user sent

## Attachments

An image is part of its message, for every agent. mttyd keeps a copy in `~/.local/share/mtty/sent/images` and records the message (`sent/sent.json`, the last 500).
The chat then gets `image` items (`src`: the path of the copy) before the matching `user` item, when the agent's own store has no picture there. A message with no words gets them before the first item after it.

A `text` item can have `pics` (`{ "shot.png": "<copy>" }`): the pictures that the reply names, as they were when it came (`chat/pins.rs`, copies in `~/.local/share/mtty/pins`, the newest 300 replies). The app shows the copy, so an old message keeps its picture when the agent writes the same file again.
A `chat` message can have `sizes` (`{ "<src>": [width, height] }`): the size of each picture that its items name (`chat/picsize.rs`, read from the file header). The app draws the loading box in that shape.
A queued message keeps its files. The agent gets its own input (the `attach` part of its adapter):
- Terminal: Claude Code gets the image path pasted alone (it shows `[Image #n]`). The other agents get an `@path` word.
- Chat only: `claude -p` gets an image block with the bytes. An ACP agent (Codex and OpenCode too) gets an image block when its `promptCapabilities.image` is true, else a `resource_link`. pi and Oh My Pi get base64 images in the RPC `prompt`.
- Other files are `@path` words. An ACP agent with `promptCapabilities.embeddedContext` (Antigravity, Grok) also gets the text of each such file as a `resource` block (text files up to 256 KB); the other ACP agents get a `resource_link`.

