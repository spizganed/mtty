# mttyd protocol: chat

This file is the reference for the chat part of `PROTOCOL.md`: the items of a `chat` message and the rules for images that the user sends.
The `caps` of each agent are in `PROTOCOL.md` (`sessions`) and come from `apCapsFor` (`mttyd-go/agents_providers_extra.go`). The `subagent` request and its reply are in `PROTOCOL.md` too.

## Chat items

A `chat` message carries items. An item is one of:
- `{ id, kind: 'user', text }`: a message of the user (also one sent during a turn: a `queued_command` of the transcript)
- `{ id, kind: 'notice', text, task?, event?, status?, tool? }`: a system line: a scheduled prompt (one muted line), or with `task: true` a task notification (`<task-notification>` of Claude Code, or of the ACP bridge for a subagent that ended): a background task ended (`status`: completed, failed, killed or stopped) or a monitor saw `event` (no `status`). `tool` names the call that started the task. The app shows a task notification as its own row with an icon for the status
- `{ id, kind: 'text', text }`: a reply in Markdown
- `{ id, kind: 'thinking', text }`: the reasoning of the agent (the app shows a thinking card)
- `{ id, kind: 'error', text }`: an error that the agent reported
- `{ id, kind: 'tool', name, input, subagent?, model?, effort? }`: a tool call. A second item with the same id replaces the card (new input, a plan update). `TodoWrite` with `input.todos` ([{ content, status }]) is a checklist card: Claude Code and OpenCode write it, mttyd maps Codex `update_plan` and the ACP `plan` update to it. Long strings end after 4000 characters; a longer result keeps its first and last 2000, with a line `…` between them. `subagent: true`: the call starts a subagent of Claude Code (`Task`, `Agent`); `model` and `effort` come from its input.
- `{ id, kind: 'result', tool, error, text, images, running?, subagent? }`: the result of the tool call with the id `tool`. `images` holds image sources.
  `running: true` on a call that starts no subagent: the text is the live output of a command that runs now (an ACP client terminal, id `<tool>.live`); the real result replaces it.
  `running: true` on a subagent call: the subagent works on after this result (a background subagent of Claude Code), until a `notice` with `tool` names the call. `subagent: true`: the call starts a subagent (a Claude Code `SendMessage` that resumed one).
  Why on the result: the items come one by one, and the state changes with the result, not with the call.
- `{ id, kind: 'image', src }`: an image the user sent

## Attachments

An image is part of its message, for every agent. mttyd keeps a copy in `~/.local/share/mtty/sent/images` and records the message (`sent/sent.json`, the last 500, with at most 1 GB of pictures). The record gets the id of the chat at the end of the turn (`tieSentPics`), so a resume in another window finds it, and a rewind adds the id of the new chat (`shareSentPics`).
The chat then gets `image` items (`src`: the path of the copy) before the matching `user` item, when the agent's own store has no picture there. A message of only pictures has no `user` item: its `image` items come from the transcript.

A `text` item can have `pics` (`{ "shot.png": "<copy>" }`): the pictures that the reply names, as they were when it came (copies in `~/.local/share/mtty/pins`, the newest 300 replies). The app shows the copy, so an old message keeps its picture when the agent writes the same file again.
A `chat` message can have `sizes` (`{ "<src>": [width, height] }`): the size of each picture that its items name (read from the file header). The app draws the loading box in that shape.
A queued message keeps its files. The agent gets its own input (`agentInput` in `sessions.go`):
- Terminal: each file is an `@path` word.
- Chat only: `claude -p` gets an image block with the bytes, up to 2.5 MB of pictures in one message; a picture over that, and a BMP, is an `@path` word. The bridges get an image block with the path of the copy. An ACP agent (Codex and OpenCode too) gets an image block when its `promptCapabilities.image` is true, else a `resource_link`. pi and Oh My Pi get base64 images in the RPC `prompt`.
- Other files are `@path` words. An ACP agent with `promptCapabilities.embeddedContext` (Antigravity, Grok) also gets the text of each such file as a `resource` block (text files up to 256 KB); the other ACP agents get a `resource_link`.


## File checkpoints

Before a message of the user goes to an idle chat-only agent, mttyd keeps the files of the project (`checkpoints.go`). The project is a folder in a git repo of the user.

- mttyd sends `checkpoints` `{ session, items: { "<user item id>": "<checkpoint id>" } }`: the messages of the chat on screen that have one. It comes again on each change and replaces the one before. `changes` `{ "<user item id>": [{ path, added, removed, binary? }] }` has the files that the turn after that message changed (at most 200), once the turn ended. `steps` `{ "<tool call id>": [{ path, added, removed, binary?, deleted? }] }` has the files that each command of the chat changed (`stepchanges.go`), also with checkpoints off. `binary` there also stands for a file over 400 KB: no counts, no text.
- `turn-diff` `{ session, id, path }` replies `turn-diff` `{ session, id, path, before, after }`: the text of one of those files before and after the turn, up to 400 KB each, or `error`. With the id `step:<tool call id>` it is a file of `steps`. A paired PC may ask it too.
- `rewind-look` `{ session, id }` replies `rewind-look` `{ session, id, now, back, change, gone }`: what a rewind to that checkpoint does. Each of the three is `{ count, names }` with at most 200 names. `now` names the files as they are.
- `rewind` `{ session, id, now? }` sets the files back and replies `rewound` `{ session, undo, count }`. With `now` it refuses when the files changed after the look. `undo` is the checkpoint of the files before the rewind: `rewind` with that id is Undo.
- An error comes in the same message type as the request, with `error`: an agent works in the folder, the checkpoint is gone, or a file is in the way.

The next message to the agent carries a `<system-reminder>` that the files were set back. The chat items leave it out.

## Chat settings

`chat-prefs` `{ checkpoints?, stepLimit?, guard? }` sets what it names and replies `chat-prefs` `{ checkpoints, stepLimit, guard }`. `guard` (off when it was never set): new chats may change only their project; a `new` with its own `guard` wins. mttyd keeps them in `~/.config/mtty/chat-prefs.json`. `checkpoints` is on when it was never set. `checkpoints: true` after `false` also gives the projects where checkpoints were too slow a new try.
With `stepLimit` over 0, mttyd stops a turn at that many tool calls of the agent itself. The session then has `paused` (that number) until the next turn, and a `waiting` alert goes out.
