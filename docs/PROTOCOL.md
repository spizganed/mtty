# meowttyd protocol

This is the reference for the WebSocket messages between the app (or the `pt` test client) and meowttyd. Settings, storage and Local AI messages are in `docs/PROTOCOL-SETTINGS.md`. Chat items, attachments and image rules are in `docs/PROTOCOL-CHAT.md`.
`meowttyd/protocol.test.js` fails when the code and these files drift apart.

## Connection

The app connects to `ws://127.0.0.1:8765/?token=<token>` (the release app; the Dev app uses port 18766). The token is in `~/.config/meowtty/token`. A wrong token closes the socket with code 4001.

- Binary frames carry terminal bytes: the output of the attached session to the app, and keys from the app.
- Text frames carry JSON. Each message has a type in `t`. A message can have an `id`; an error echoes it.

## App to meowttyd

| `t` | Fields | Does |
| --- | --- | --- |
| `list` | | Replies `sessions` |
| `new` | `cwd`, `harness`, `name`, `mode`, `bypass`, `shell` (`fish` or `bash`), `model`, `effort`, `headless` (all optional) | Starts a session (a PTY host session; tmux when the file `ptyhost-off` exists). Replies `created`. `mode` is the Claude Code permission mode; `bypass` adds `--allow-dangerously-skip-permissions`; `shell` picks the program of the shell harness; `model` and `effort` go to Claude Code as flags |
| `follow` | `session` | Like `attach`, with no terminal stream. Glass bubbles use it |
| `attach` | `session`, `cols`, `rows` | Starts the byte stream for the session |
| `resize` | `cols`, `rows` | Resizes the attached terminal |
| `window` | `harness`, `session`, `mode`, `bypass` (optional) | Opens or selects the harness window |
| `answer` | `index`, `answers` (object, question to text), `text` | Answers the choice of the session. A request that meowttyd holds (hook or `can_use_tool`): `index` picks; a question form takes `answers` (labels joined by a comma, or typed text), none cancels. A choice on the screen: arrow keys, then Enter; `text` goes into a "Type something" row |
| `interface` | `session`, `to` (`chat` or `terminal`) | Switches a Claude Code window between chat only (headless) and the terminal. Codex and OpenCode refuse it: they start chat only from the New chat screen. The chat stays (same session id). A turn that runs must end first. Replies `interface` |
| `account` | `session`, `to` (a Claude Code harness) | Restarts the window on another Claude Code account with `--resume` of the same chat. Copies the transcript when the folders are not linked. An account with no login gets the terminal. Replies `interface` |
| `report` | `session` | Saves the screen, the hook log and the Claude Code version to `~/.local/share/meowtty/reports`. Replies `reported` with `path` |
| `mode` | `mode` | Presses Shift+Tab until the screen shows the permission mode: `manual`, `acceptEdits`, `plan`, `auto` or `bypassPermissions` |
| `send` | `text`, `files` (optional: paths from `uploaded`) | Pastes the text (bracketed paste), then Enter. `files`: see Attachments in `PROTOCOL-CHAT.md`. Claude Code queues a busy message itself; other harnesses use the meowttyd queue (see `queue`) |
| `unqueue` | `id` | Takes a message out of the queue of the session. Replies `queue`. For a Claude Code message: Up moves the queued messages into its input box, Ctrl+U clears it, and the others go in again |
| `stop` | | Sends Esc. The queue goes in when the turn ends. A prompt that comes back to the Claude Code input box replies `taken-back` |
| `capture` | `lines` (optional, 2000) | Replies `capture` with clean text |
| `screen` | `session`, `history` (optional, rows of history, 10000 max) | Replies `screen`: the active pane as data |
| `shell-commands` | `session`, `count` (20), `outputs` (1) | Replies `shell-commands`: the commands that the shell hooks logged, with the output of the last `outputs` ones |
| `upload` | `name`, `data` (base64, 20 MB max) | Writes `<temp>/meowtty-attach/<id>-<name>`, outside every project; a sweep removes it after 10 min. Replies `uploaded` with the absolute path |
| `kill` | `session` | Ends the session. Replies `killed` |
| `models` | `harness` | Replies `models` |
| `scrollbar` | `session` (optional) | Replies `scrollbar`: `mode` (pane is in tmux copy mode), `pos` (lines up from the bottom), `hist` (lines of history), `rows` |
| `scroll-end` | `session` (optional) | Leaves tmux copy mode, then replies `scrollbar` |
| `scroll-to` | `pos`, `session` (optional) | Shows the pane `pos` lines up from the bottom (tmux copy mode), then replies `scrollbar` |
| `shells` | | Replies `shells`: `list` of the installed shells (`fish` default, `bash`) |
| `commands` | | Replies `commands`: the slash commands for the chat box hints |
| `image` | `src` | Replies `image`. `src` is a transcript image (`tx:<id>`) or an image file, relative to the session folder |
| `model` | `model` | Sends `/model <model>`. Claude Code also saves it as the default for new sessions |
| `effort` | `level` | Sends `/effort <level>` |
| `local-status` | | Replies one `local` for each model |
| `local-install` | `model` | Starts the install of one Local AI model. Sends `local` on each output line |
| `claude-accounts` | | Lists the Claude Code accounts: `main` and the extra ones, each with `harness` (`claude`, `claude_<id>`), `name` and `signedIn`. Replies `claude-accounts` |
| `claude-account-add` | `name` | Makes an account: its folder `~/.claude-<id>`, shared rules and skills, the harness `claude_<id>`. Stored in `~/.config/meowtty/claude-accounts.json`. Every client gets `claude-accounts` |
| `claude-account-remove` | `id` | Deletes the account and its folder (login and chats). Refused while a session of it runs |
| `go-key` | `key` | Saves the OpenCode Go key in `~/.config/meowtty/opencode.env`. Replies `models` for `opencode` |
| `projects` | | Replies `projects`: the folders in `~/projects`, newest first |
| `project-new` | `name` | Makes `~/projects/<name>`. Replies `projects` |
| `repos` | | Replies `repos`: the user's GitHub repos (`gh repo list`) |
| `project-clone` | `repo` (`owner/name`) | Clones it into `~/projects/<name>` with `gh repo clone`. Replies `cloned` |
| `ls` | `path` (relative to the home folder, or absolute) | Replies `dir`: the folder listing for the Files screen |
| `open` | `path` (relative to `cwd`, `~/` or absolute; a `:line` suffix is ignored), `cwd` (the session folder) | Replies `opened`: `{ path, dir }`, or an error when the path does not exist. The app opens it in the Files screen |
| `history` | none | Replies `history`: `list` of `{ id, harness, cwd, title, modified }`, the earlier chats of Claude Code, pi, Codex and OpenCode, newest first |
| `subagent` | `tool`: the id of an Agent or Task tool call | Replies `subagent`: `tool`, `found`, `title`, `done`, `items`, and for Claude Code `stats` (`model`, `contextUsed`, `contextWindow`, `cacheTtl`, `cacheAt`, `turns`, `toolCalls`, `startedAt`, `endedAt`; times in epoch ms). Claude Code only (`<chat>/subagents/`) |
| `new` with `resume` | `resume`: a Claude Code session id, for pi the name of a kept session file, for Codex a chat UUID, for OpenCode a `ses_` id | Starts the window with that chat: `--resume` (Claude Code), `-c` (pi), `codex resume <id>` or `opencode mini --session <id>` |
| `cat` | `path` | Replies `file`: the text of a file, up to 256 KB |
| `project-trash` | `name` | Moves the folder to `~/.local/share/meowtty/trash`. Nothing is deleted. Replies `trashed`, then `projects` |
| `workspace-add`, `workspace-remove` | `path` | Saves or drops a folder in `~/.config/meowtty/workspaces.json`. Replies `projects` (an entry has `saved`) |
| `workspace-find` | none | Finds git repos in `$HOME`, 4 levels deep. Replies `workspace-found` with `list` |
| `branches` | `path` | Replies `branches`: `current`, `list`, `dirty` |
| `branch-use` | `path`, `branch`, `mode` | `checkout` switches the folder. `worktree` adds one under `~/.local/share/meowtty/worktrees` on a new branch. Replies `branch-ready` with the folder |

`session` is optional on `window`, `send`, `stop`, `capture` and `upload`. The default is the attached session.

## meowttyd to app

| `t` | Fields |
| --- | --- |
| `sessions` | `list`: sessions; `harness`: harness names. Each session and each entry of `agents` has `caps`: booleans `chat, terminal, switch, attach, model, effort, subagents, history, resume, slash, stop` from `meowttyd/agents.js`. A missing key is false |
| `created` | `session` |
| `interface` | `session`, `to` |
| `reported` | `path` |
| `status` | `session`: one session, sent when it changes (1 s check) |
| `capture` | `text` |
| `screen` | `cols`, `rows`, `history`, `cursor` {`x`, `y`, `visible`}, `alternate`, `copyMode`, `command`, `title`, `lines`: [{`text`, `runs`: [{`text`, style}]}]. A style has only the values that are not default: `bold`, `dim`, `italic`, `underline` (`single`, `double`, `curly`, `dotted`, `dashed`), `blink`, `inverse`, `hidden`, `strike`, `overline`, `fg`, `bg`, `underlineColor` (a palette index or `#rrggbb`), `link`; `error` if the session is not there |
| `shell-commands` | `list`: [{`cmd`, `exit`, `time`, `seconds`, `running`, `output`, `cut`}], newest last |
| `uploaded` | `path`, relative to the session folder |
| `detached` | `session` (the terminal of the shown session ended; the app drops the row) |
| `killed` | `session` (the app already hid the row when it sent `kill`; a row still listed after 5 s comes back with an error) |
| `projects` | `list`: `{ name, path, git, modified }` |
| `dir` | `path` (absolute), `parent` (null at `/`), `entries`: `{ name, dir, size }`, folders first |
| `file` | `path`, `size`, `binary`; `truncated` and `text` (empty for a binary file) |
| `trashed` | `name`, `to` |
| `repos` | `list`: `{ nameWithOwner, isPrivate, description, updatedAt }` |
| `cloned` | `name` |
| `chat` | `items`: chat items; `reset`: true when `items` replaces the list; `available`: false when the window has no transcript |
| `working` | `working`: `{ verb, elapsedMs, tokens }` or null. The spinner line of a working Claude Code window, read from the visible screen every 600 ms. `elapsedMs` is the time of the turn at the moment of the message; the app counts it on. Null when the window stops working |
| `queue` | `session`; `list`: `{ id, text, files, claude? }` (`text` holds the file names when the message has no words), the messages that wait for the turn to end (`claude`: they wait in Claude Code's own queue). Sent when it changes, and on `attach` |
| `taken-back` | `session`, `text`: the prompt that a Stop gave back to the input box of Claude Code. |
| `usage` | `usage`: `{ fiveHour, sevenDay, context, model, modelId, effort, cost, tokens, windows }` or null. Claude Code: from the status line JSON. Codex: limits from the rollout `rate_limits` (a window of 300 minutes or less is `fiveHour`, 10080 is `sevenDay`, any other is in `windows` as `{ label, used_percentage, resets_at }`). Claude Code also gets one model's weekly window ("Fable (7 days)") in `windows`. OpenCode: `cost` (dollars, 0 on a plan) and `tokens` from `opencode session export`. pi: the same two, summed from the chat file. A new connection gets it again |
| `commands` | `list`: `{ name, description }`: Claude Code built-ins, then the skills and command files of `~/.claude` and `<project>/.claude` |
| `image` | `src`; `mime` and `data` (base64), or `error` |
| `local` | `model`, `name`, `size`, `gpu`; `state`: `none`, `installing`, `ready` or `failed`; `line`: the last output line of the install |
| `models` | `harness`; `list`: `{ id, name, group, note, usable, efforts }` (`efforts` only for Codex: the levels of that model, read from `~/.codex/models_cache.json`); `efforts`; `ready`: false while the harness has no login; `info`: text for the top of the Settings list |
| `alert` | `session`, `kind` (`done` or `waiting`), `title`, `text`: to every app |
| `error` | `error`, `id` |

A session is `{ name, path, window, chat, limit, title, busy, mode, prompt, waiting, headless, attached }`. `chat` is the Claude Code chat id: a `new` with `resume` of a running chat replies with its session. `limit` is `{ resetsAt, accounts: [{ harness, name, signedIn, used, resetsAt }] }` while a plan limit stops the window. `headless` is true for a chat-only window (Claude Code, Codex or OpenCode). `waiting` is `{ type, message }` when Claude Code waits for something with no card (the app offers the terminal).
`mode` is the permission mode from the foot of the screen. `prompt` is `{ question, detail, options, selected, kind, form }` while Claude Code shows a choice (`kind` is `permission` or `form` when meowttyd holds the request: `form` is the list of questions with options) (a permission, the trust, a question), else null.
A `done` alert comes from the Claude Code `Stop` hook, which writes a line to `<status file>.events`. A `waiting` alert comes when a new `prompt` shows.
`busy` is true while the spinner line of the agent shows.

Chat items, attachments, the capabilities of an agent and subagents: `docs/PROTOCOL-CHAT.md`.

meowttyd reads the Claude Code transcript JSONL of the attached window every 200 ms and sends only the new items.
`fiveHour` and `sevenDay` are `{ used_percentage, resets_at }`. `context` is the status line `context_window` object.
The status line limits change only when a reply comes back: meowttyd reads no login file of an agent.

## Status line

meowttyd starts each Claude Code window with `--settings ~/.config/meowtty/claude-settings.json` and `MEOWTTY_STATUS` in its environment.
Claude Code also gets `--append-system-prompt-file`: the notes of `meowttyd/notes.js`.
That status line command saves the status JSON to `~/.cache/meowtty/status/<session>.<harness>.json`, then runs the user's own status line command.
The status JSON gives the transcript path. A window from before meowttyd set this uses the newest transcript of its folder.

## Models

`claude` lists the Claude Code models from its own catalog, with a built-in list as the fallback.

## Harnesses

`local` lists the Local AI models: the table `LOCAL_MODELS` in `server.js` (for example `lfm3` on port 8081). Each runs on the CPU in its own llama.cpp server. The first install builds llama.cpp and downloads the model.
The table `HARNESS` in `server.js` maps harness names to commands (Claude Code, OpenRouter, shell, Hermes, Cursor, DeepSeek, Antigravity and more). `~/.config/meowtty/harness.json` adds or overrides names.
A command with `CLAUDE_CONFIG_DIR=<dir> claude` is a Claude Code account of its own: it has its own login and chats, and shares `CLAUDE.md`, skills, commands, agents and project memory with `~/.claude`.
For sessions kept in tmux, meowttyd uses its own tmux server: `tmux -L meowtty attach` opens them in a shell.
A window starts clean: meowttyd removes `SSH_*`, `CLAUDE*` and `TMUX*` from the environment of the window.

## Shell hooks and the command log

meowttyd starts bash, zsh and fish with the hooks in `meowttyd/shell`, after the user's rc file. The hooks send OSC 133 marks and write one JSON line for each command start and end to `$MEOWTTY_STATUS.cmds`: `{"start": line, "cmd": text, "time": s}` and `{"end": line, "exit": code, "time": s}`. After `clear` the output can be wrong.

`meowtty-screen` uses `screen` and `shell-commands`: `list`, `[show] [session]`, `last [session]`, `commands [session]`, `--json`.

## meowtty-api (CLI to the app)

The CLI `meowtty-api <command>` (`meowttyd/meowtty-api.mjs`, in `/usr/local/bin`) sends `{t:'api', cmd, text}` to meowttyd.
meowttyd passes it to the app links with `req`. The main link answers `{t:'api', req, ok, text?, data?, error?}` (`ApiCommand.kt`) and meowttyd sends `api-res` to the CLI. A bubble link stays silent. After 18 s with no answer (5 min for `dialog`) the CLI gets an error.

| `cmd` | `text` | Answer |
| --- | --- | --- |
| `clipboard-get` | | `text`: the Android clipboard. Android lets an app read it only in front: else `ok:false` |
| `clipboard-set` | the text | `ok` |
| `toast` | the text | `ok` |
| `vibrate` | ms (200 default, 5000 max) | `ok` |
| `battery` | | `data`: `percentage`, `charging`, `temperature` |
| `notify` | title, line end, text | `ok`: a notification |
| `share` | full path of a file | `ok`: a copy in `cache/share`, then the share sheet |
| `share-text` | text | `ok`: the share sheet |
| `open` | an http or https URL | `ok` |
| `network` | | `data`: `connected`, `transport` (`wifi`, `cellular`, `ethernet`, `vpn`, `other` or null), `internet`, `metered`, `downKbps`, `upKbps` |
| `location` | | `data`: `latitude`, `longitude`, `accuracy`, `altitude`, `provider`, `time` (a fix waits 8 s, then the last one). `ok:false` without Location access |
| `dialog` | JSON `{kind, question, options}`; `kind` is `confirm` (default, Yes or No), `choice` (1 to 3 `options`) or `text` | `text`: the answer. A notification asks and waits up to 5 min. `ok:false`, `error: "No answer"` when dismissed or late |
