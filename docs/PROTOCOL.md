# mttyd protocol

WebSocket messages between the app (or the `pt` test client) and mttyd. Settings and storage messages: `docs/PROTOCOL-SETTINGS.md`. Chat items, attachments, agent capabilities and subagents: `docs/PROTOCOL-CHAT.md`. The protocol suite of agentADB (`mtty/tests/run.mjs`) runs against mttyd.

## Connection

The app connects over the socket `~/.config/mtty/mttyd.sock` with the path `/?token=<token>`. `pt` uses `ws://127.0.0.1:8767/?token=<token>` (the release app; the Dev app uses port 18767). The token is in `~/.config/mtty/token`. A wrong token gets HTTP 401 before the upgrade, a request with an `Origin` header 403.

- Binary frames carry terminal bytes: the output of the attached session to the app, and keys from the app.
- Text frames carry JSON with a type in `t`. A message can have an `id`; an error echoes it.

## App to mttyd

| `t` | Fields | Does |
| --- | --- | --- |
| `list` | | Replies `sessions` |
| `new` | `cwd`, `harness`, `name`, `mode`, `bypass`, `shell` (`fish` or `bash`), `model`, `effort`, `headless`, `guard`, `text`, `files` (all optional) | Starts a session. Replies `created`. `text` is a first message and `files` its attachments (paths from `uploaded`): they go in as one message when the window is ready (at most 90 s), as a `send` does (New Chat, a chat moved from another agent). `mode` is the Claude Code permission mode; `bypass` adds `--allow-dangerously-skip-permissions`; `shell` picks the shell harness program; `model` and `effort` go to Claude Code as flags; `guard: true` lets the agent change only its project (`ARCHITECTURE.md`, The guard) |
| `follow` | `session` | Like `attach`, with no terminal stream. Glass bubbles use it. The app also sends it at once on a switch, before the terminal view attaches, so the chat does not wait for the terminal |
| `attach` | `session`, `cols`, `rows` | Starts the byte stream for the session |
| `resize` | `cols`, `rows` | Resizes the attached terminal |
| `window` | `harness`, `session` (optional) | A session runs one program: nothing happens when `harness` is the program of the session, else an `error` |
| `answer` | `index`, `answers` (object, question to text) | Answers the active `can_use_tool` permission request (`index`) or `AskUserQuestion` form (`answers`) in a chat-only session; none denies |
| `account` | `session`, `to` (a Claude Code harness), `retry` | Restarts a chat-only window on another Claude Code account with `--resume`. Copies the transcript when the folders are not linked. An account with no login gets the terminal. Replies `interface`. With `retry` (the limit card), it then sends the last message of the session again |
| `limit-wait` | `session`, `resetsAt`, `on`, `mode` (`auto`, `same`, `new`), `dismiss`, `retryNow` (all but `session` optional) | The limit card. A limit that failed the last turn of the chat waits by itself; `on` false is Don't Continue (no wait until the next `send`), `on` true waits for `resetsAt` (s since 1970) again. mttyd sends the last message 60 s after the time. `mode` says where the message goes: the same chat, a new chat with a summary, or `auto` (a new chat when the old one has a large context and a cold cache). `dismiss` removes the card of this limit; `retryNow` sends the message now. A `send` to the session ends the wait. No reply: `limit.wait` of the session shows it |
| `report` | `session` | Saves a report (screen, hook log, version) to `~/.local/share/mtty/reports`. Replies `reported` with `path` |
| `mode` | `mode` | Sets the permission mode of a chat-only session (`manual`, `acceptEdits`, `plan`, `auto`, or `bypassPermissions`) via `set_permission_mode` |
| `visible` | `on` | The app left the screen (`false`) or came back (`true`). mttyd keeps the value and does not read it. No reply |
| `send` | `text`, `files` (optional: paths from `uploaded`), `cid` (optional: the id that the app gives the message) | Sends the message to the session. `files`: see `PROTOCOL-CHAT.md`. Claude Code (`claude -p`) and Antigravity steer or queue busy turns; other bridges use the mttyd queue. With a `cid`, the answer is `sent` or `send-failed`. A `cid` that mttyd has seen before is answered `sent` and not sent again, so a retry never sends a message twice |
| `unqueue` | `id` | Takes a message out of the queue (or sends `cancel_async_message` for `claude -p`). Replies `unqueued` (`id`, `ok`; false: the agent has it already), then `queue` |
| `stop` | | Interrupts a chat-only turn (`interrupt`), or sends Escape to a terminal session |
| `capture` | `session` (optional) | Replies `capture` with the clean text of the screen and its history (10000 lines at most) |
| `screen` | `session`, `history` (rows, 10000 max) | Replies `screen`: the active pane as data |
| `shell-commands` | `session`, `count` (20), `outputs` (1) | Replies `shell-commands`: the commands that the shell hooks logged, with the output of the last `outputs` ones |
| `upload` | `name`, `data` (base64, 20 MB max), `to` (optional) | Writes `<temp>/mtty-attach/<id>-<name>`; a sweep removes it after 24 h (a queued file stays), and a send with a file that is gone fails. Replies `uploaded` with the absolute path and the same `to`. The app sends `to: "new"` for a file of the New Chat first message, so the open chat does not take it. The app makes a picture smaller first (long edge 1568 px, JPEG; `AttachImage.kt`) |
| `kill` | `session` | Ends the session. Replies `killed` |
| `models` | `harness` | Replies `models` |
| `scrollbar` | `session` (optional) | Replies `scrollbar` with `mode` false, `pos`, `hist` and `rows` 0: the app scrolls its own history (the fields stay for older clients) |
| `scroll-end` | `session` (optional) | The view takes the session size again, then replies `scrollbar` (as above) |
| `scroll-to` | `pos`, `session` (optional) | Does nothing to the session, replies `scrollbar` (as above) |
| `shells` | | Replies `shells`: `list` of the installed shells (`fish` default, `bash`) |
| `commands` | | Replies `commands`: the slash commands for the chat box hints |
| `image` | `src`, `session` (the chat that shows it; else the followed one), `mtime` (of the copy the app has) | Replies `image`. `src`: `tx:<id>` or an image file relative to the folder of `session` |
| `model` | `model` | Sets the model of a chat-only session (`set_model`). Claude Code also saves it as default; terminal mode refuses |
| `effort` | `level` | Sets the effort of a chat-only session (`set_effort` control request, or `/effort <level>` for Claude Code). Only a level that the agent offers for the model in use; terminal mode refuses |
| `usage-refresh` | | Polls the plan usage of every signed-in Claude Code account now. The app sends it when the Usage screen opens. Replies `usage-all`. Polls also run every 30 s while a client is connected and right after the reset time of a limit (60 s after a 401; a 429 waits 60 s, doubling to 5 min, and then the interval stays 60 s) |
| `claude-accounts` | | Replies `claude-accounts`: `main` and the extra accounts, each with `harness` (`claude`, `claude_<id>`), `name`, `signedIn` |
| `claude-account-add` | `name` | Makes an account: folder `~/.claude-<id>`, harness `claude_<id>`, stored in `~/.config/mtty/claude-accounts.json`. Every client gets `claude-accounts` |
| `claude-account-remove` | `id` | Deletes the account and its folder (login and chats). Refused while a session of it runs |
| `agent-key` | `id`, `key` | Saves the API key of an agent with no sign-in (`apAgentKeyInfo` in `agents_providers_extra.go`: DeepSeek Harness, `DEEPSEEK_API_KEY` in `~/.dsh/.env`, mode 600). Replies `agent-key` (`ok`, `error`), then `agents` |
| `providers`, `provider-save`, `provider-remove` | `id`, `name`, `baseUrl`, `key`, `models` | The own providers (`agents_providers_extra.go`). An empty `key` keeps the saved one, but only for the same address. All three reply `providers` |
| `provider-models`, `provider-test` | `id`, `baseUrl`, `key`, `model` | Ask the server, beside the queue. Reply with the same name |
| `self-check` | | Starts "Check mtty" |
| `projects` | | Replies `projects`: the folders in `~/projects`, newest first, each `{ name, path, git, modified, saved, icon? }` (`icon`: the picture file of the project, `findProjectIcon` in `files_storage.go`). A folder with no git of its own that holds git repos is a group: `path` is its main repo (the repo with the name of the folder, else the folder), `dir` is the folder, `repos` lists the other repos `{ name, path, git }` |
| `project-new` | `name` | Makes `~/projects/<name>`. Replies `projects` |
| `repos` | | Replies `repos`: the user's GitHub repos (`gh repo list`) |
| `project-clone` | `repo` (`owner/name`) | Clones it into `~/projects/<name>` with `gh repo clone`. Replies `cloned` |
| `open` | `path` (relative to `cwd`, `~/` or absolute; an optional `:line` or `:line:column` suffix), `cwd` | Replies `opened`: `{ path, dir, line }` (`line`: the number of the suffix, or null; the viewer opens at it). A path that is not there also tries the phone storage (`Download/...` in `/sdcard`), and a bare file name the nearest match under `cwd`, up to 4 folders deep, never in `node_modules` or `.git` (`files_storage.go`). An error when nothing matches |
| `history` | none | Replies `history`: `list` of `{ id, harness, cwd, title, modified, external, failed, project }`, earlier chats of every agent whose store mttyd reads (Claude Code, Codex, OpenCode, pi, Oh My Pi, Hermes, Antigravity) and the chats that the ACP agents list (Cursor, Grok, DeepSeek), newest first. `harness` of a Claude Code chat is the account that ran it last (its process files). `external` is `{ pid, since }` (`since`: epoch ms) for a chat that runs outside mtty now; `pid` is null when only a Codex rollout written in the last 30 s shows it. `failed` (Claude Code chats) is the error text of a run that never ran a turn (only a synthetic error reply, as a `claude -p` that failed to sign in), else null. `project` is the folder after a `projects` folder in `cwd` (any case, any machine) when `~/projects` has a folder of that name (`project-aliases.json` in the config folder maps old names), else null. A Claude Code chat with the entrypoint `sdk-cli` (a `claude -p` of a script or another agent) is not listed |
| `chat-size` | `harness`, `id` | The size of a saved chat before a resume (`ceHandleChatSize` in `chat_extra.go`). Replies `chat-size`: `id`, `harness`, `tokens`, `exact`, `window`. Claude Code and Codex: `exact` true, the context of the last turn (Claude: input, cache read, cache write and output of the last usage; Codex: the last `token_count`, with `window`). Other file stores: an estimate, the file size / 6. A chat in a database (OpenCode, Hermes) or not found: `tokens` null. The app asks before a resume of 100,000 tokens or more (`BIG_CHAT_TOKENS`) |
| `history-peek` | `harness`, `id` | The messages of an earlier chat, for a chat that goes on with another agent. Replies `history-peek`: `harness`, `id`, `messages` of `{ role, text }` (`role` is `user` or `assistant`). Tools and thinking stay out. It sends the newest 300 messages, each cut to 6000 characters. File stores are read line by line (`searchHistory` in `history.go`); runs of scripts, delegates and hidden chats stay out; OpenCode and Hermes are read from their databases. A chat that is not found gives an empty list |
| `skills` | `harness` | The skills page of an agent. Replies `skills`: `harness`, `list` of `{ name, description, path, group, commandOnly, modified }` (the SKILL.md folders that the agent reads; `group` is the category folder of a Hermes skill), `commandOnly` (true: the agent reads the switch "only by /name", Claude Code only), `shared` (true for Codex and OpenCode: mtty's bridges also take the Claude Code skills by /name) |
| `mcp` | `action` (`list`, `save`, `remove`, `toggle`), `harness` (`claude`, `antigravity`), `name`, and for `save` the server fields | The MCP servers of a new chat of an agent (`mcpRequest` in `settings.go`). Claude Code: `~/.claude.json` and the `.claude.json` of each other account; the list is their union, and a write goes to all of them. Antigravity: `~/.config/mtty/agy-mcp.json`, programs only. A write changes only `mcpServers` and `mttyDisabledMcpServers`; a save keeps the keys of an entry that mtty does not know. Replies `mcp`: `harness`, `supported`, `servers` of `{ name, transport, command, args, url, env, headers, enabled, builtin, from }` (`from`: empty for a server of the user, which can change; else `mtty`, `claude.ai` (a connector: only its name is known) or the folder of a project; `env` and `headers` list keys only: no secret leaves mttyd), `error` |
| `agent_config` | `harness` (`claude`, `antigravity`), `set` (optional map key to value; null removes the key) | The safe CLI settings of an agent (`agentConfigRequest` in `settings.go`). Only the keys in `cfgFields` are read or written; other keys and login files stay untouched. A map value changes only the entries that it names. `options` are the known values of a `string`; `model` has the models as the file names them. Without `set` it lists. Replies `agent_config`: `harness`, `supported`, `fields` of `{ key, type, options?, value }`, `hooks` (Claude Code: a summary of its hooks), `error` |
| `skill-command-only` | `harness`, `path`, `on` | Sets or removes `disable-model-invocation: true` in the front matter of that SKILL.md. Only a SKILL.md in a skill folder of an agent. Replies `skills` for `harness`, with `error` when it failed |
| `skill-remove` | `harness`, `path` | Deletes the folder of that skill (`removeSkill` in `settings.go`). Only a skill of the list of `harness`: no category, no built-in or synced one, none in a linked category. A linked skill loses only its link. Replies `skills` for `harness`, with `error` when it failed |
| `skill-text` | `path` | Replies `skill-text`: `path`, `text` (the file, at most 256 KB), or null `text` when it is not a skill file |
| `history-search` | `q` (2 to 200 characters) | Searches the text of the messages of every chat, any case, newest first. Replies `history-search`: `q`, `more` (true: it stopped after 40 hits or 6 s, or read only the last 32 MB of a chat) and `list` of `{ id, harness, cwd, title, modified, snippet, count }`. `snippet` is about 90 characters around the first hit, `count` the messages with a hit. File stores are read line by line (`searchHistory` in `history.go`); runs of scripts, delegates and hidden chats stay out; Hermes and OpenCode (its `session_message` rows and titles) are searched in their databases |
| `usage-all` | | The plan limits of every account, for the Usage page of all agents. mttyd asks the usage API of each signed-in Claude Code account now (at most 8 s), then replies `usage-all`: `list` of `{ harness, agent (claude, codex, antigravity), name, signedIn, stale (older numbers: no live answer), fiveHour, sevenDay (each `{ used_percentage, resets_at }` or null), windows (`{ label, used_percentage, resets_at }`), at (ms of the numbers, 0: none) }`. An account with no answer keeps the numbers of `limits.json`. The Antigravity row comes from `agy-usage` (the agents module hands it over). Codex has no usage API: its row comes from the rate limits of its newest chat (rollout), and only when it has some; a window that ended is 0 percent with no reset time. A link that asked once gets a new `usage-all` when a limit of a signed-in account resets (`tellReset` in `planlimits.go`; with the old limit still there, again after 1 min, doubling to 16 min) |
| `usage-history` | `days` (1 to 60, default 14) | Replies `usage-history`: `days`, oldest first, each `{ day (YYYY-MM-DD), agents: { <agent>: { input, output, cacheRead, cacheWrite, cost, turns } } }`. Also `models`, `projects` (folders) and `hours` (0 to 23, local time): `{ <key>: totals }` over the same days. From the transcripts of Claude Code (each account, subagents too), Codex, pi and Antigravity (`brain/*/.system_generated/logs/transcript.jsonl`), and the databases of OpenCode and Hermes (one record for each session and model, at its last use). Each total also has `api` (dollars at the public API prices), `saved` (what the cache saved at those) and `unpriced` (new tokens of models with no public price). `cost` only where the agent records it (pi, OpenCode, Hermes: its estimate). Grok, Cursor, Gemini CLI and DeepSeek Harness: none (no local record of tokens, or no format seen yet). `days` is 14 by default and 60 at most. The first scan after mttyd starts reads the files of those days; later scans read only what the files added (`buildUsageHistory` in `history.go`, kept in memory) |
| `screen-view` | `session`, `provider`, `token`, `was` | The hidden screen of the agent draws into the surface that the content provider gives for `token`, one for each link, until the next one. No `token`: the view with the token `was` is gone |
| `subagent` | `tool`: the id of a tool call that starts a subagent; `session` (default: the followed one) | Reads the native store (Claude Code, Codex, OpenCode, pi, Oh My Pi, Hermes, Antigravity). Replies `subagent`: `tool`, `session`, `found`, `title`, `done`, `items`, and `harness` when found (Antigravity also `model`, `effort`) |
| `web`, `web-code`, `web-remove` | `on` (boolean, optional), `id` | mtty Remote, the page in the browser of a PC (`web.go`): the switch, a new pairing code, remove a PC. All three reply `web`: `on`, `port`, `error`, `pcs`, `code`, `seconds`, and `tailUrl` (the address with no port through Tailscale, or null). A `web` also looks at Tailscale: another reply follows when `tailUrl` changed. A link of a PC cannot send them |
| `chat-prefs` | `checkpoints` (boolean), `stepLimit` (0: off), `guard` (boolean), all optional | Sets the chat settings that are named and replies `chat-prefs` with all. See `PROTOCOL-CHAT.md` |
| `rewind-look`, `rewind` | `session`, `id`, `now` | File checkpoints: see `PROTOCOL-CHAT.md` |
| `set-subagent-timeout` | `minutes` (0: never) | How long the permission request of a background helper waits before mttyd denies it. Kept in `~/.config/mtty/subagent-perm-timeout` |
| `delegate-notify` | `event` (`waiting`, `finished`), `id`, `session`, `waiting` (what it waits for) | From `mtty-delegate --bg`: the helper waits for an answer, or it ended. mttyd tells the chat that started it. The helper tries for 10 min to deliver `finished`, so a restart of mttyd does not lose it |
| `subagent-stop` | `id`: delegate id, or the tool call of a subagent of Claude Code; `session` (default: the followed one) | Stops a running cross-harness delegate (`SIGTERM` to its process group, then `SIGKILL` after 2 s) or the subagent (`stop_task`) and replies `delegates` |
| `subagent-say` | `id`: delegate id; `text`; `session` (default: the followed one) | Sends a message of the user to a running delegate. An error when it has ended |
| `delegate-send` | As `subagent-say` | From `mtty-delegate send <id> <message>`. The same, and mttyd answers `delegate-sent` (`session`, `id`) |
| `new` with `resume` | `resume`: a Claude Code session id, for pi the name of a kept session file, for Codex a chat UUID, for OpenCode a `ses_` id | Starts the window with that chat: `--resume` (Claude Code), `-c` (pi), `codex resume <id>` or `opencode --session <id>` (or chat-only ACP/RPC). With no `model` and no `effort`, the window gets the last model and effort of the chat from its store (`resume.go`). A chat that runs outside mtty gets a window that follows it read only |
| `cat` | `path` | Replies `file`: the text of a file, up to 1 MB (the file viewer) |
| `save` | `path` (a link: the file it names is written, the link stays), `text` (1 MB of UTF-8 or less), `mtime` (of the file as the editor loaded it) | Writes the text through a temp file and keeps the file mode. A file with another `mtime` is refused (an agent changed it): `save-error` with `conflict: true`. The same save with `force: true` overwrites it. Replies `saved` or `save-error` |
| `project-trash` | `name` | Moves the folder to `~/.local/share/mtty/trash`. Nothing is deleted. An `error` when a session runs in the folder or below it. Replies `trashed`, then `projects` |
| `workspace-add`, `workspace-remove` | `path` | Saves or drops a folder in `~/.config/mtty/workspaces.json`. Replies `projects` (an entry has `saved`) |
| `workspace-find` | none | Finds git repos in `$HOME`, 4 levels deep. Replies `workspace-found` with `list` |
| `branches` | `path` | Replies `branches`: `current`, `list`, `dirty` |
| `branch-use` | `path`, `branch`, `mode` | `checkout` switches the folder. `worktree` adds one under `~/.local/share/mtty/worktrees` on a new branch. Replies `branch-ready` with the folder |
| `sound-enable` | `on` | The sound of Linux programs (`SERVICES.md`, "Sound"). The app sends it on each connect and when its switch changes. On: mttyd installs PulseAudio when it is missing and runs it. Replies `sound` |
| `sound-set` | `id`, `on` | Unmutes (`true`) or mutes the stream `id`, and every stream of the same program in the same chat, until mttyd ends |

`session` is optional on `window`, `send`, `stop` and `capture`. The default is the attached session.

## mttyd to app

| `t` | Fields |
| --- | --- |
| `agent-key` | `id`, `ok`, `error` | The answer to `agent-key` |
| `providers` | `list` (`id`, `name`, `baseUrl`, `models`, `agents`, `keySet`, `last4`), `op`, `saved`, `error` | The own providers of the user. Never a key |
| `provider-models` | `models` or `error` | The model ids that the server lists |
| `provider-test` | `ok`, `text` | One tiny chat request: what is wrong, in plain words |
| `web` | `on`, `port`, `error`, `code`, `seconds`, `tailUrl`, `pcs` (`id`, `name`, `added`, `seen`, `open`) | The state of the page for PCs. Also sent when a PC pairs, connects or leaves |
| `self-check` | `part` (`engine`, `host`, `network`, `agent`, `done`), `ok`, `version`, `old`, `id`, `signedIn` | One answer for each part of "Check mtty", as soon as it is known |
| `sessions` | Sent on `list`, and to every link when a session starts, ends or changes its state (busy, prompt, title, limit, helpers, failed). `list`: sessions; `harness`: harness names. Each session and each entry of `agents` has `caps` (booleans from `apCapsFor` (`mttyd-go/agents_providers_extra.go`); a missing key is false). Each session has `project`, the same as in `history` |
| `created` | `session` |
| `interface` | `session`, `to` |
| `reported` | `path` |
| `status` | `session`: the session that the link shows, sent when it changes |
| `app-screen` | `session`, `on`, `app`, `w`, `h`, `id`: the agent of a chat that this link follows tests an app on a hidden screen (agentADB). `id` names this screen |
| `delegates` | `session`, `list`: cross-harness delegates `{ id, session, harness, role, model, effort, waiting, done, error, startedAt, endedAt }` |
| `capture` | `text` |
| `screen` | `cols`, `rows`, `history`, `cursor` {`x`, `y`, `visible`}, `alternate`, `copyMode`, `command`, `title`, `lines`: [{`text`, `runs`: [{`text`, style}]}]. A style lists only non-default values (`bold`, `dim`, `italic`, `underline`, `blink`, `inverse`, `hidden`, `strike`, `overline`, `fg`, `bg`, `underlineColor`, `link`; colors are a palette index or `#rrggbb`). `error` if the session is missing |
| `shell-commands` | `list`: [{`cmd`, `exit`, `time`, `seconds`, `running`, `output`, `cut`}], newest last. `output` is null when its rows left the history or lie on the screen that does not show (a full-screen program runs). A bash command that is not in the history has the `cmd` `(hidden)` or `(repeated or hidden)` |
| `uploaded` | `path` (absolute), `to` (the `to` of the `upload`, or null) |
| `detached` | `session` (its terminal ended) |
| `killed` | `session` (the app hides the row at `kill`; a row still listed after 5 s comes back with an error) |
| `projects` | `list`: `{ name, path, git, modified, icon? }` |
| `file` | `path`, `size`, `mtime`, `binary`; `truncated`, `utf8` (false: the bytes are not valid UTF-8; the editor stays read only) and `text` (empty for a binary file) |
| `saved` | `path`, `mtime`: the answer to `save` |
| `save-error` | `path`, `error`, `conflict` (true: the file changed after the load; `save` with `force: true` overwrites it) |
| `trashed` | `name`, `to` |
| `repos` | `list`: `{ nameWithOwner, isPrivate, description, updatedAt }` |
| `cloned` | `name` |
| `chat` | `session`: the session of the items; `items`: chat items (a `user` item has `cid` when it came from an app message with that `cid`); `reset`: true when `items` replaces the list; `available`: false when the window has no transcript. The app drops a `chat`, `usage` or `working` message whose `session` is not the session that it shows: after a tab switch, a message of the tab before can still be on the way. It replaces the bubble of the `cid` of a `user` item, and matches by text only when the item has no `cid` |
| `working` | `session`; `working`: `{ detail }` or null: the agent works, from the state of a chat-only window. The app shows a spinner only. `detail` is null, or why the agent waits: a failed request retry ("Retry 2/10: No connection to the service · next try in 4 s" from an `api_retry` event), or, for an agent other than Claude Code, pi and Oh My Pi, "Thinking for N s" ("N min") for a silent turn (20 s, no running tool, no open request). `working` is null when work stops |
| `queue` | `session`; `list`: `{ id, text, files, claude?, cid?, failed? }` (`text` holds the file names when the message has no words), messages that wait for the turn to end (`claude`: in Claude Code's own queue; `failed`: the cause why it could not go in, it stays until the same `cid` goes again or `unqueue`). Sent on change and on `attach` |
| `usage` | `session`; `usage`: `{ fiveHour, sevenDay, context, model, modelId, effort, efforts, cost, tokens, windows }` or null. `efforts`: the levels of the model in use as the session itself reports them (the bridges); no key: the row of `models` counts, `[]`: none. Claude Code: from the status line JSON, plus the weekly windows of single models (such as Opus, Sonnet, Fable) in `windows`. Codex: rollout `rate_limits` (300 minutes or less is `fiveHour`, 10080 is `sevenDay`, any other goes in `windows` as `{ label, used_percentage, resets_at }`). OpenCode: `cost` (dollars, 0 on a plan) and `tokens` from `opencode session export`. pi: the same two, summed from the chat file. A new connection gets it again. `fiveHour` and `sevenDay` are `{ used_percentage, resets_at }`; `context` is the status line `context_window` object. Claude Code plan limits are live: mttyd polls the usage API (`usage-refresh`) and the newest sample wins by its own time (a status line: the time of its last request). The usage message is sent again when a poll changes the limits. On a 401 the poll data is stale and the status line numbers show |
| `commands` | `list`: `{ name, description }`: built-ins, then skills and command files of `~/.claude` and `<project>/.claude` |
| `image` | `src`, `session` as asked; `mime`, `data` (base64) and `mtime`, or `unchanged`, or `error` |
| `models` | `harness`; `list`: `{ id, name, group, note, usable, efforts, defaultEffort }` (a field is there when mttyd knows it). `efforts` of one model: the levels that its agent offers, in its order: the catalog of Claude Code (each account), `models_cache.json` of Codex, `opencode api get /api/model` (with `default` first: back to no variant; an OpenCode with no `api`: models.dev), `get_available_models` of pi over rpc, `omp models --json` of Oh My Pi (it does not name `off`), and for the other ACP agents what a session reported for that model. `[]`: the model has no levels. No key: the agent told none, and the app shows no effort control. `efforts` of the message: the levels of the model that the settings of the agent name, for a chat with no model of its own; else `[]`. The lists of OpenCode, pi, Oh My Pi and OpenRouter are kept in `~/.cache/mtty/list-<harness>.json`: the kept one comes at once, one older than 10 minutes loads again behind it, and `models` goes to every link when it changed. A new key, a sign-in or a changed config of the agent drops it. `defaultEffort`: the level in the settings of the agent, which wins over that of the row (Claude Code, Codex, pi; OpenCode only on the row of a `model#variant` in its config); `ready`: false while the harness has no login; `info`: text for the Settings list |
| `alert` | `session`, `kind` (`done`, `failed` or `waiting`), `title`; `text` (not on a `done` alert of a Claude Code `Stop` hook); `helpers` (a `done` or `failed` alert: the helpers that work on, so the app waits for the last one); `reply` (a `done` or `failed` alert of a chat-only session of another agent: the last reply, at most 400 characters); a `waiting` alert of a request also `id`, `tool`, `reason`, `detail`, `options`. To the links of the phone; with no link, mttyd keeps it for 10 min |
| `error` | `error`, `id` |
| `wake` | `busy`: true while an agent of some session works. Sent on change and to each new client. The app holds its wake lock only while there is work |
| `sound` | `state` (`off`, `installing`, `on`, `failed`), `error` (text or null), `list`: the sound streams `{ id, name, session (or null), agent, on }` (`on`: it plays on the phone). To every link of the phone on each change, and as the answer to `sound-enable` |
| `sent` | `session`, `cid`, `queued`: the message with that `cid` is in the window (`queued` false) or in a queue (`queued` true). The app shows "Sent" until the transcript line replaces the bubble |
| `send-failed` | `session`, `cid`, `error`: the message did not reach the agent (the chat is closed, the paste failed, or a queued message could not go in when the turn ended). The app marks the bubble red; a tap sends the same `cid` again |

A session is `{ name, path, project, window, caps, guard, chat, limit, external, update, title, busy, mode, prompt, shells, shellTools, cronTools, helpers?, failed?, paused?, ready, login, headless, attached, reply?, replyAt?, hosted? }`. `chat` is the conversation id: a `new` with `resume` of a running chat replies with its session. `limit` is `{ resetsAt, wait, at, retry, mode, willHandOff, coldTokens, accounts: [{ harness, name, signedIn, used, resetsAt }] }` while a usage limit stops the window: Claude Code from its plan limits or limit line, others from the error of the last turn (`limitInfo` in `limits.go`). `wait` is true while mttyd waits to send the last message again at `at`: a limit that failed the last turn of this chat waits by itself, until the reset, or every 15 minutes, 3 times at most, when the agent named no reset (`retry`). `mode` is the `mode` of `limit-wait`, `willHandOff` is true when the message goes to a new chat, `coldTokens` is the context that the old chat would read again (null: its cache is warm). `accounts` lists the other Claude Code accounts, and is empty for other agents. `headless` is true for a chat-only window or an external chat follower. `helpers` counts the subagents that work on after the turn; `failed` is true when the last turn ended with an error that is no limit; `paused` is the number of steps after which the step limit stopped the last turn, else null (all three: chat only). `login` of a chat-only window is the sign-in of its agent over ACP: `{ url, code: false, title, shown? }` (`shown`: the device code of the link). `external` is `{ pid, since }` while the window follows a chat that another process runs, else null. mttyd refuses `send` and `account` on it while that process lives. After the process ends, the first `send` takes the chat over: mttyd starts the agent on it with the options of the `new`, then sends the text.
`mode` is the permission mode (`manual`, `acceptEdits`, `plan`, `auto`, `bypassPermissions`). `prompt` is `{ question, detail, options, selected, kind, form }` while a chat-only session holds a permission or question request, else null. `detail` is the whole command or plan; over 20,000 characters it keeps the start and the end, and its first line says how many characters are hidden.
A `done` alert comes from the Claude Code `Stop` hook (`.events`), a bridge turn end (`result`), or an OSC notification of another agent in a terminal (`hostNotify`). A `waiting` alert comes when a new `prompt` shows, and when the step limit paused a turn.
mttyd sends `sessions` when it changes a session: it asks the PTY host each second which programs still run. It reads the events file of a window each 100 ms.
`busy` is true while the stream reports busy (chat only) or OSC 7501 reports `working` (PTY host terminal).


## Status line

mttyd starts each Claude Code window with `--settings` (`~/.config/mtty/claude-settings.json`; chat only: `claude-settings-headless.json`), `MTTY_STATUS` in the environment, `--append-system-prompt-file` (the notes of `notes.go`) and `--mcp-config`.
The status line command of a terminal window saves the status JSON to `~/.cache/mtty/status/<session>.<harness>.json`, then runs the user's own status line command. It gives the model and the plan limits. `claude` models come from its own catalog, with a built-in fallback list.

## Harnesses

`harnessCommand` in `mttyd-go/sessions.go` maps harness names to commands. `~/.config/mtty/harness.json` adds or overrides names.
A command with `CLAUDE_CONFIG_DIR=<dir> claude` is a Claude Code account of its own: own login and chats, shared `CLAUDE.md`, skills, commands, agents and project memory with `~/.claude`.
mttyd removes `SSH_*`, `CLAUDE*`, `TMUX*`, its own `MTTY_*` variables and `FR_GUARD` from the window environment (`stripEnv`).

## Shell hooks and the command log

mttyd starts bash and fish with the hooks in `mttyd/shell`, after the user's rc file. The hooks send OSC 133 marks and write one JSON line per command start and end to `$MTTY_STATUS.cmds` (`start`, `cmd`, `time`; `end`, `exit`, `time`). In fish, a command that starts with a space is logged as `(hidden)`. After `clear` the output can be wrong.

`mtty-screen` uses `screen` and `shell-commands`: `list`, `[show] [session]`, `last [session]`, `commands [session]`, `--json`.

## mtty-api (CLI to the app)

`mtty-api <command>` (`mttyd-go/cli.go`) sends `{t:'api', cmd, text}`. The main app link answers `{t:'api', req, ok, text?, data?, error?}` (`ApiCommand.kt`). Flow and time-outs: `docs/ARCHITECTURE.md`.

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

## Frozen WebSocket protocol

The WebSocket protocol on `ws://127.0.0.1:<port>/?token=<token>` is frozen across these areas so the Kotlin app and `mttyd` remain wire-compatible:

1. **Sessions**: `list`, `new`, `follow`, `attach`, `resize`, `kill`, `window`, `visible`, `account`, `limit-wait`, `report` -> `sessions`, `created`, `status`, `detached`, `killed`, `interface`, `reported`, `wake`. Each session includes `caps` (`apCapsFor`).
2. **Chat and ACP stream**: `send`, `unqueue`, `stop`, `answer`, `mode`, `model`, `effort`, `commands`, `upload`, `image`, `subagent`, `subagent-stop` -> `chat`, `working`, `queue`, `usage`, `sent`, `send-failed`, `commands`, `uploaded`, `unqueued`, `image`, `subagent`, `delegates`, `alert`. Item shapes and attachments follow `docs/PROTOCOL-CHAT.md`. `subagent-stop` kills the delegate's process group (`SIGTERM`, then `SIGKILL` after 2 s).
3. **PTY host**: `attach`, `resize`, `scroll-end`, `scrollbar`, `scroll-to`, `screen`, `capture`, `shell-commands`, and binary terminal frames -> `detached`, `scrollbar`, `screen`, `capture`, `shell-commands`. Backed by `mtty-ptyhost` Unix socket `J`/`D` frames (`docs/PTYHOST.md`).
4. **Git branch and repo info**: `projects`, `project-new`, `project-clone`, `project-trash`, `repos`, `workspace-add`, `workspace-remove`, `workspace-find`, `branches`, `branch-use` -> `projects`, `repos`, `cloned`, `trashed`, `workspace-found`, `branches`, `branch-ready`.
5. **Single-file read and write**: `open`, `cat`, `save` (1 MB UTF-8 max, `mtime` conflict check) -> `opened`, `file`, `saved`, `save-error`.
6. **Storage clean up**: `storage-caches`, `storage-safe`, `storage-clean`, `storage-delete`, `tmp-clean-state`, `tmp-clean` -> `storage-caches`, `storage-safe`, `storage-cleaned`, `storage-deleted`, `tmp-clean` (`docs/PROTOCOL-SETTINGS.md`). The groups `empty` (empty folders and files of 0 bytes, 7 days old) and `temp` (temp files, 3 days old, 30 in `/var/tmp`) of `storage-safe` also have `paths`, at most 1000. `storage-clean` with such an `id` deletes only the paths that this link got last and that still qualify; with no list it gives an error. The rules are in `mttyd-go/leftovers.go`.
7. **mtty-api**: the CLI sends `{ t: 'api', cmd, text, from?, session? }`. `mttyd` relays it to app clients (`api`) and returns `api-res` (18 s timeout, 310 s for `dialog`; at once with an error when no other link is there, as for `svc` and `run`), except `delegate` which runs inside `mttyd`.
8. **MCP server `mtty`** (`mcptools.go`): `POST /mcp` with `X-Mtty-Token` and `X-Mtty-Session`, on the port and on the socket. Tools: `help`, `notify`, `ask_user`, `clipboard`, `device`, `open`, `speak`, `delegate`, `app`, `key`, `ask_secret`, `service`. tools/call also takes the names of the older server `phone` (`clipboard_get`, `battery`, `delegate_status` and so on), which are not in the list. `GET /mcp` is an event stream: it sends `notifications/tools/list_changed` when the user changes a switch (`agent-tools-set`). `mtty-api mcp` is the same server on stdio: it passes each call to the socket. A group that is off is not in tools/list; its tools and its commands (`mtty-api`, `mtty-delegate`, `mtty-key`, `pp`, `mtty-svc`, `mtty-browser text|shot|mcp`, when `MTTY_AGENT` is set: an agent has it, a shell of the user has not) answer "The user turned this off in Settings, Agent tools." (exit 13).
9. **mtty-svc (and mtty-run)**: `mtty-svc` (`runSvcApp` in `cli_extra.go`) sends `{ t: 'svc', cmd, id?, lines? }`; `mttyd` relays `svc` to app clients and returns `svc-res` (20 s timeout). `mtty-run` (`runRun` in `cli_extra.go`) uses `run` -> `run-res` (15 min idle timeout).
10. **Schedules**: `schedules`, `schedule-save`, `schedule-remove`, `schedule-wake`, `schedule-run` -> `schedules` (`docs/PROTOCOL-SETTINGS.md`). A schedule has optional `model`, `effort` and `source` (the agent whose list has the model: `openrouter` runs in place of `harness`, `claude` keeps the account in `harness`). A bad one is refused. When the agent no longer lists the model, the run takes the default of the agent and the phone gets a notification.
11. **Keys** (`keys.go`): the app holds them, and mttyd passes on questions. It logs no name, path or answer.
    - mttyd to app: `key-ask` (`req`, `what`: `list`, `use`, `ask`, `ssh-list`, `ssh-sign`; `name`, `why`, `blob` and `data` in base64, `flags`, `from`, `session`). It goes only to links with the user agent of OkHttp (`Client.isApp`), so not to commands, `pt` or a PC. `from`, `why` and `session` are claims of the program; for SSH, `why` is its command line.
    - App to mttyd: `key-answer` (`req`, `ok`, `error`, `keys` of `{ name, kind, fingerprint, ask }`, `path`, `blobs` of `{ blob, comment }`, `signature`: the signature blob in base64). Only a link that got the question may answer. A list waits 5 s, all else 310 s. At most 16 questions wait. With no app the answer is an error at once.
    - `mtty-key` to mttyd: `key` (`what`: `list`, `use`, `ask`; `name`, `why`, `from`, `session`), answered by `key-res` (`ok`, `text`, `path`, `error`).
    - SSH agent: `~/.config/mtty/ssh-agent.sock` (600) answers only list (11) and sign (13), up to 256 KB each; all else is `SSH_AGENT_FAILURE`. Sessions, helpers and scheduled chats get it as `SSH_AUTH_SOCK`; the git that mttyd runs itself does not.

## The link of a PC

`web.go` listens on port 7777 (the Dev app 17777; any other mttyd: its own port + 1) on every network, only while the switch of mtty Remote is on. When that port is taken it uses its own port + 1 (8768, 18768); `port` of `web` is the real one. It answers only peers of a private network or of the tailnet. Behind a proxy on the phone each address in `X-Forwarded-For` counts too, and a request with `Tailscale-Funnel-Request` gets 403.

While the switch is on and Tailscale runs, mttyd gives the page an address with no port: `tailscale serve --bg --http=80 http://127.0.0.1:<port>`, `tailUrl` is `http://<name>`. It does so only when there is no serve config at all, and keeps its port as `tail` in `web.json`. Off removes only that port 80, and only while it is as mttyd made it; when Tailscale is down then, as soon as it is back. With another config `tailUrl` is null. A PC pairs again there: a cookie belongs to one host name.

| Request | Answer |
| --- | --- |
| `GET /`, `GET /assets/<name>` | The page (`web/`, in the mttyd folder as `web`) |
| `GET /me` | 204 for a paired PC, else 401 |
| `POST /pair` | `code`, `name`. 204 with the cookie of the PC, or 403 with the text for the page |
| `GET /ws` | The WebSocket link: the same messages and terminal bytes as the app, but only the messages in `pcMay` (`mttyd-go/web.go`). They include `usage-all`, `usage-history` and `svc` (a PC has the terminal, where `mtty-svc` runs). The rest gets the error "That works only on the phone." |
| `POST /upload?name=` | As on the loopback port |

- The cookie `mtty_pc_<port of mttyd + 1>` (whatever port the page has) holds `<id>.<key>` (HttpOnly, SameSite=Strict). `~/.config/mtty/web.json` keeps the switch, and for each PC the name and the SHA-256 of the key.
- A code has 6 digits, lives 3 minutes, works once and dies after 5 wrong tries.
- `/ws`, `/pair` and `/upload` need an `Origin` that is the `Host`.
- A PC gets no alerts and no requests for the phone: its link is in `Hub.web.clients`, not in `Hub.clients`.
- Remove and the switch end the open links at once.
