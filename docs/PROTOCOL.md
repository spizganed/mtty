# mttyd protocol

WebSocket messages between the app (or the `pt` test client) and mttyd. Settings, storage and Local AI messages: `docs/PROTOCOL-SETTINGS.md`. Chat items, attachments, agent capabilities and subagents: `docs/PROTOCOL-CHAT.md`. `mttyd/protocol.test.js` fails when code and these files drift apart.

## Connection

The app connects to `ws://127.0.0.1:8767/?token=<token>` (the release app; the Dev app uses port 18767). The token is in `~/.config/mtty/token`. A wrong token closes the socket with code 4001.

- Binary frames carry terminal bytes: the output of the attached session to the app, and keys from the app.
- Text frames carry JSON with a type in `t`. A message can have an `id`; an error echoes it.

## App to mttyd

| `t` | Fields | Does |
| --- | --- | --- |
| `list` | | Replies `sessions` |
| `new` | `cwd`, `harness`, `name`, `mode`, `bypass`, `shell` (`fish` or `bash`), `model`, `effort`, `headless`, `text` (all optional) | Starts a session. Replies `created`. `text` is a first message: it goes in when the window is ready (at most 90 s), as a `send` does (a chat moved from another agent). `mode` is the Claude Code permission mode; `bypass` adds `--allow-dangerously-skip-permissions`; `shell` picks the shell harness program; `model` and `effort` go to Claude Code as flags |
| `follow` | `session` | Like `attach`, with no terminal stream. Glass bubbles use it. The app also sends it at once on a switch, before the terminal view attaches, so the chat does not wait for the terminal |
| `attach` | `session`, `cols`, `rows` | Starts the byte stream for the session |
| `resize` | `cols`, `rows` | Resizes the attached terminal |
| `window` | `harness`, `session`, `mode`, `bypass` (optional) | Opens or selects the harness window |
| `answer` | `index`, `answers` (object, question to text), `text` | Answers the choice of the session. A request that mttyd holds (hook or `can_use_tool`): `index` picks; a question form takes `answers` (labels joined by a comma, or typed text); none cancels. A choice on the screen: arrow keys, then Enter; `text` goes into a "Type something" row |
| `interface` | `session`, `to` (`chat` or `terminal`) | Switches a window between chat only and terminal on the same conversation (resume = its id). An agent with no `switch` cap refuses it with the reason. A running turn must end first. Replies `interface` |
| `account` | `session`, `to` (a Claude Code harness), `retry` | Restarts the window on another Claude Code account with `--resume`. Copies the transcript when the folders are not linked. An account with no login gets the terminal. Replies `interface`. With `retry` (the limit card), it then sends the last message of the session again |
| `limit-wait` | `session`, `resetsAt`, `on` | The limit card. Every limit waits by itself; `on` false is Don't Continue (no wait until the next `send`), `on` true waits for `resetsAt` (s since 1970) again. mttyd sends the last message 60 s after the time. A `send` to the session ends the wait. No reply: `limit.wait` of the session shows it |
| `report` | `session` | Saves a report (screen, hook log, version) to `~/.local/share/mtty/reports`. Replies `reported` with `path` |
| `mode` | `mode` | Presses Shift+Tab until the screen shows the permission mode: `manual`, `acceptEdits`, `plan`, `auto` or `bypassPermissions` |
| `visible` | `on` | The app left the screen (`false`) or came back (`true`). A client that is not visible gets its status every 5 s and its chat every 2 s, not every 1 s and 200 ms. Alerts do not depend on it. No reply |
| `send` | `text`, `files` (optional: paths from `uploaded`), `cid` (optional: the id that the app gives the message) | Pastes the text, then Enter. `files`: see `PROTOCOL-CHAT.md`. Claude Code queues a busy message itself; other harnesses use the mttyd queue. With a `cid`, the answer is `sent` or `send-failed`. A `cid` that mttyd has seen before is answered `sent` and not typed again, so a retry of the app never sends a message twice. A retry of a `cid` that is still on its way waits for it. The sends of one session go one after the other |
| `unqueue` | `id` | Takes a message out of the queue. Replies `queue` |
| `stop` | | Sends Esc. The queue goes in when the turn ends. A prompt that comes back to the Claude Code input box replies `taken-back` |
| `capture` | `lines` (2000) | Replies `capture` with clean text |
| `screen` | `session`, `history` (rows, 10000 max) | Replies `screen`: the active pane as data |
| `shell-commands` | `session`, `count` (20), `outputs` (1) | Replies `shell-commands`: the commands that the shell hooks logged, with the output of the last `outputs` ones |
| `upload` | `name`, `data` (base64, 20 MB max) | Writes `<temp>/mtty-attach/<id>-<name>`; a sweep removes it after 10 min. Replies `uploaded` with the absolute path. The app makes a picture smaller first (long edge 1568 px, JPEG; `AttachImage.kt`) |
| `kill` | `session` | Ends the session. Replies `killed` |
| `models` | `harness` | Replies `models` |
| `scrollbar` | `session` (optional) | Replies `scrollbar`: `mode` (tmux copy mode), `pos` (lines up from the bottom), `hist`, `rows` |
| `scroll-end` | `session` (optional) | Leaves tmux copy mode, then replies `scrollbar` |
| `scroll-to` | `pos`, `session` (optional) | Shows the pane `pos` lines up from the bottom (tmux copy mode), then replies `scrollbar` |
| `shells` | | Replies `shells`: `list` of the installed shells (`fish` default, `bash`) |
| `commands` | | Replies `commands`: the slash commands for the chat box hints |
| `image` | `src` | Replies `image`. `src`: `tx:<id>` or an image file relative to the session folder |
| `model` | `model` | Sends `/model <model>`. Claude Code also saves it as the default for new sessions |
| `effort` | `level` | Sends `/effort <level>` |
| `local-status` | | Replies one `local` for each model |
| `local-install` | `model` | Starts the install of one Local AI model. Sends `local` on each output line |
| `usage-refresh` | | Polls the plan usage of every signed-in Claude Code account now. The app sends it when the Usage screen opens. No reply: the `usage` message follows when the limits changed. Polls also run every 30 s while a client is connected (60 s after a 401; a 429 waits 60 s, doubling to 5 min, and then the interval stays 60 s) |
| `claude-accounts` | | Replies `claude-accounts`: `main` and the extra accounts, each with `harness` (`claude`, `claude_<id>`), `name`, `signedIn` |
| `claude-account-add` | `name` | Makes an account: folder `~/.claude-<id>`, harness `claude_<id>`, stored in `~/.config/mtty/claude-accounts.json`. Every client gets `claude-accounts` |
| `claude-account-remove` | `id` | Deletes the account and its folder (login and chats). Refused while a session of it runs |
| `agent-key` | `id`, `key` | Saves the API key of an agent with no sign-in (`AGENT_KEYS`: DeepSeek Harness, `DEEPSEEK_API_KEY` in `~/.dsh/.env`, mode 600). Replies `agent-key` (`ok`, `error`), then `agents` |
| `go-key` | `key` | Saves the OpenCode Go key in `~/.config/mtty/opencode.env`. Replies `models` for `opencode` |
| `projects` | | Replies `projects`: the folders in `~/projects`, newest first, each `{ name, path, git, modified, saved, icon? }` (`icon`: the picture file of the project, `projecticon.js`). A folder with no git of its own that holds git repos is a group: `path` is its main repo (the repo with the name of the folder, else the folder), `dir` is the folder, `repos` lists the other repos `{ name, path, git }` |
| `project-new` | `name` | Makes `~/projects/<name>`. Replies `projects` |
| `repos` | | Replies `repos`: the user's GitHub repos (`gh repo list`) |
| `project-clone` | `repo` (`owner/name`) | Clones it into `~/projects/<name>` with `gh repo clone`. Replies `cloned` |
| `ls` | `path` (relative to the home folder, or absolute) | Replies `dir`: the folder listing for the Files screen |
| `open` | `path` (relative to `cwd`, `~/` or absolute; an optional `:line` or `:line:column` suffix), `cwd` | Replies `opened`: `{ path, dir, line }` (`line`: the number of the suffix, or null; the viewer opens at it). A path that is not there also tries the phone storage (`Download/...` in `/sdcard`), and a bare file name the nearest match under `cwd`, up to 4 folders deep, never in `node_modules` or `.git` (`openpath.js`). An error when nothing matches |
| `history` | none | Replies `history`: `list` of `{ id, harness, cwd, title, modified, external, failed, project }`, earlier chats of every agent whose store mttyd reads (Claude Code, Codex, OpenCode, pi, Oh My Pi, Hermes, Antigravity) and the chats that the ACP agents list (Cursor, Grok, DeepSeek), newest first. `harness` of a Claude Code chat is the account that ran it last (its process files). `external` is `{ pid, since }` (`since`: epoch ms) for a chat that runs outside mtty now; `pid` is null when only a Codex rollout written in the last 30 s shows it. `failed` (Claude Code chats) is the error text of a run that never ran a turn (only a synthetic error reply, as a `claude -p` that failed to sign in), else null. `project` is the folder after a `projects` folder in `cwd` (any case, any machine) when `~/projects` has a folder of that name (`project-aliases.json` in the config folder maps old names), else null. A Claude Code chat with the entrypoint `sdk-cli` (a `claude -p` of a script or another agent) is not listed |
| `chat-size` | `harness`, `id` | The size of a saved chat before a resume (`chatsize.js`). Replies `chat-size`: `id`, `harness`, `tokens`, `exact`, `window`. Claude Code and Codex: `exact` true, the context of the last turn (Claude: input, cache read, cache write and output of the last usage; Codex: the last `token_count`, with `window`). Other file stores: an estimate, the file size / 6. A chat in a database (OpenCode, Hermes) or not found: `tokens` null. The app asks before a resume of 100,000 tokens or more (`BIG_CHAT_TOKENS`) |
| `history-peek` | `harness`, `id` | The messages of an earlier chat for its read-only preview. Replies `history-peek`: `harness`, `id`, `messages` of `{ role, text }` (`role` is `user` or `assistant`). Tools and thinking stay out. It sends the newest 300 messages, each cut to 6000 characters. File stores are read line by line (`search.js` `lineMessage`); OpenCode and Hermes are read from their databases. A chat that is not found gives an empty list |
| `skills` | `harness` | The skills page of an agent. Replies `skills`: `harness`, `list` of `{ name, description, path, group, commandOnly, modified }` (the SKILL.md folders that the agent reads; `group` is the category folder of a Hermes skill), `commandOnly` (true: the agent reads the switch "only by /name", Claude Code only), `shared` (true for Codex and OpenCode: mtty's bridges also take the Claude Code skills by /name) |
| `mcp` | `action` (`list`, `save`, `remove`, `toggle`), `harness` (`claude`, `antigravity`), `name`, and for `save` the server fields | The MCP servers of the user for an agent (`mttyd/mcp.mjs`). Claude Code: `~/.claude.json`. Antigravity: `~/.config/mtty/agy-mcp.json`. A write changes only `mcpServers` and `mttyDisabledMcpServers`. Replies `mcp`: `harness`, `supported`, `servers` of `{ name, transport, command, args, url, env, headers, enabled, builtin }` (`env` and `headers` list keys only: no secret leaves mttyd), `error` |
| `agent_config` | `harness` (`claude`, `antigravity`), `set` (optional map key to value; null removes the key) | The safe CLI settings of an agent (`mttyd/agent-config.mjs`). Only the keys in `FIELDS` are read or written; other keys and login files stay untouched. Without `set` it lists. Replies `agent_config`: `harness`, `supported`, `fields` of `{ key, type, options?, value }`, `hooks` (Claude Code: a summary of its hooks), `error` |
| `skill-command-only` | `harness`, `path`, `on` | Sets or removes `disable-model-invocation: true` in the front matter of that SKILL.md. Only a SKILL.md in a skill folder of an agent. Replies `skills` for `harness`, with `error` when it failed |
| `skill-text` | `path` | Replies `skill-text`: `path`, `text` (the file, at most 256 KB), or null `text` when it is not a skill file |
| `history-hide` | `id` | Removes an earlier chat from History. mttyd adds the id to `hidden-chats.json` in its config folder; `history` and `history-search` leave it out. The file of the agent stays. Replies `history` |
| `history-search` | `q` (2 to 200 characters) | Searches the text of the messages of every chat, any case, newest first. Replies `history-search`: `q`, `more` (true: it stopped after 40 hits or 6 s) and `list` of `{ id, harness, cwd, title, modified, snippet, count }`. `snippet` is about 90 characters around the first hit, `count` the messages with a hit. File stores are read line by line (`search.js`); Hermes and OpenCode (its `session_message` rows and titles) are searched in their databases |
| `usage-all` | | The plan limits of every account, for the Usage page of all agents. mttyd asks the usage API of each signed-in Claude Code account now (at most 8 s), then replies `usage-all`: `list` of `{ harness, agent (claude, codex), name, signedIn, stale (older numbers: no live answer), fiveHour, sevenDay (each `{ used_percentage, resets_at }` or null), windows (`{ label, used_percentage, resets_at }`), at (ms of the numbers, 0: none) }`. An account with no answer keeps the numbers of `limits.json`. Codex has no usage API: its row comes from the rate limits of its newest chat (rollout), and only when it has some |
| `usage-history` | `days` (1 to 60, default 14) | Replies `usage-history`: `days`, oldest first, each `{ day (YYYY-MM-DD), agents: { <agent>: { input, output, cacheRead, cacheWrite, cost, turns } } }`. Also `models`, `projects` (folders) and `hours` (0 to 23, local time): `{ <key>: totals }` over the same days. From the transcripts of Claude Code (each account, subagents too), Codex, pi and Antigravity (`brain/*/.system_generated/logs/transcript.jsonl`), and the databases of OpenCode and Hermes (one record for each session and model, at its last use). `cost` only where the agent records it (pi, OpenCode, Hermes: its estimate). Grok, Cursor, Gemini CLI and DeepSeek Harness: none (no local record of tokens, or no format seen yet). The first scan reads the last 60 days; later scans read only what the files added (`usagehistory.js`, cache in `~/.cache/mtty/usage-history.json`) |
| `voice-status` | | Replies `voice-status`. Offline speech (`voice.js`): sherpa-onnx in `~/.local/share/mtty/voice` |
| `voice-install` | `model` (optional, default `en-20M`) | Installs the sherpa-onnx Node package (1.13.8) and the speech model. Every client gets `voice-status` at each step, with `error` when it fails |
| `voice-remove` | | Deletes the engine and the models. Every client gets `voice-status` |
| `voice-start` | `model` (optional) | Starts a dictation of this link. Replies `voice-text` (empty) |
| `voice-audio` | `pcm` (base64 of 16 kHz 16-bit mono little-endian audio) | Replies `voice-text` with the words so far |
| `voice-stop` | | Ends the dictation (adds 0.5 s of silence). Replies `voice-text` with `final: true` |
| `voice-live-start` | | Starts voice mode on this link: from now `voice-audio` goes to it (Silero VAD and Moonshine, model `live`). Replies `voice-live` `ready`, or `error` |
| `voice-live-stop` | | Ends voice mode; the speech so far ends its turn |
| `voice-say` | `id`, `text`, `dir` (folder of a VITS or Piper voice: one `.onnx`, `tokens.txt`, `espeak-ng-data`; or a Doosha runtime folder), `speed` (0.5 to 2) | Replies `voice-speech` for each sentence, or for each chunk of a Doosha voice (24 kHz); Markdown and code blocks left out |
| `subagent` | `tool`: the id of a tool call or delegate that starts a subagent; `session` (default: the followed one) | Checks cross-harness delegates (`mtty-delegate` / MCP `delegate`) first, then the native store (Claude Code, Codex, OpenCode, pi, Oh My Pi, Hermes, Antigravity). Replies `subagent`: `tool`, `found`, `title`, `harness`, `model`, `effort`, `delegateId`, `done`, `items`, and `stats` (`model`, `contextUsed`, `contextWindow`, `cacheTtl`, `cacheAt`, `turns`, `toolCalls`, `startedAt`, `endedAt`; epoch ms) |
| `subagent-stop` | `id`: delegate id; `session` (default: the followed one) | Stops a running cross-harness delegate (`SIGTERM`) and replies `delegates` |
| `new` with `resume` | `resume`: a Claude Code session id, for pi the name of a kept session file, for Codex a chat UUID, for OpenCode a `ses_` id | Starts the window with that chat: `--resume` (Claude Code), `-c` (pi), `codex resume <id>` or `opencode mini --session <id>`. With no `model` and no `effort`, the window gets the last model and effort of the chat from the store of its agent (`mttyd/stores.js`; Hermes keeps its own). A chat that runs outside mtty gets a window that follows it read only (no agent process; see `external` below) |
| `cat` | `path` | Replies `file`: the text of a file, up to 1 MB |
| `save` | `path` (a link: the file it names is written, the link stays), `text` (1 MB of UTF-8 or less), `mtime` (of the file as the editor loaded it) | Writes the text through a temp file and keeps the file mode. A file with another `mtime` is refused (an agent changed it). Replies `saved` or `save-error` |
| `file-search` | `path` (a folder), `q` (plain text, 2 to 200 characters), `case` (true: the same case only) | Searches the text of the files under the folder with ripgrep (grep when rg is missing), hidden and git-ignored files too, never in `.git`, `node_modules`, `build`, `.gradle`, `dist`, `.venv`, `__pycache__`. At most 50 hits for each file and 300 in all, 15 s (`grepfiles.js`). A newer search of the connection drops the answer of an older one. Replies `file-search` |
| `git-status` | `path` (any folder in the repo) | Replies `git-status` (`git.js`), or `git-error` with `op: "status"` |
| `git-diff` | `path`, `file` (relative to the repo top), `staged` (the index against HEAD; default the work tree against the index), `full` (the whole file as context) | Replies `git-diff`, or `git-error` with `op: "diff"`. An untracked file diffs against `/dev/null` |
| `git-apply` | `path`, `file`, `action` (`stage`, `unstage`, `revert`), `hunk` (index; none: the whole file), `header` (the `@@` line of that hunk as the app saw it) | One hunk goes through `git apply` (`--cached` to stage, `--cached -R` to unstage, `-R` to revert). A hunk with another `header` is refused (the file changed). Revert of a whole file runs `git checkout --` (staged changes stay); an untracked file moves to `~/.local/share/mtty/trash` (a copy and a delete across file systems). Replies `git-applied` (`root`, `file`, `action`, `hunk`, `trashed`), or `git-error` with `op` set to the action |
| `project-trash` | `name` | Moves the folder to `~/.local/share/mtty/trash`. Nothing is deleted. Replies `trashed`, then `projects` |
| `workspace-add`, `workspace-remove` | `path` | Saves or drops a folder in `~/.config/mtty/workspaces.json`. Replies `projects` (an entry has `saved`) |
| `workspace-find` | none | Finds git repos in `$HOME`, 4 levels deep. Replies `workspace-found` with `list` |
| `branches` | `path` | Replies `branches`: `current`, `list`, `dirty` |
| `branch-use` | `path`, `branch`, `mode` | `checkout` switches the folder. `worktree` adds one under `~/.local/share/mtty/worktrees` on a new branch. Replies `branch-ready` with the folder |

`session` is optional on `window`, `send`, `stop`, `capture` and `upload`. The default is the attached session.

## mttyd to app

| `t` | Fields |
| --- | --- |
| `voice-status` | `ready`, `installing` (the step, or null), `models: [{ id, label, size, installed }]`, `bytes`, `error` (optional) |
| `voice-text` | `text` (lower case), `final`; `error` when the dictation cannot start (no model) |
| `voice-speech` | `id`, `pcm` (base64, 16-bit mono), `rate`, `last`; or `error` and `last` |
| `voice-live` | `ev`: `ready`, `speech` (speech starts: the app stops Read Aloud), `turn` with `text` (a finished turn: a sentence end, or 0.7 s more of silence), `error` with `error` |
| `agent-key` | `id`, `ok`, `error` | The answer to `agent-key` |
| `sessions` | `list`: sessions; `harness`: harness names. Each session and each entry of `agents` has `caps` (booleans from `mttyd/agents.js`; a missing key is false; `terminalChat`: mttyd reads the chat of a terminal window of the agent). Each session has `project`, the same as in `history` |
| `created` | `session` |
| `interface` | `session`, `to` |
| `reported` | `path` |
| `status` | `session`: one session, sent when it changes (1 s check) |
| `delegates` | `session`, `list`: cross-harness delegates `{ id, harness, role, model, effort, done, error, startedAt, endedAt }` |
| `capture` | `text` |
| `screen` | `cols`, `rows`, `history`, `cursor` {`x`, `y`, `visible`}, `alternate`, `copyMode`, `command`, `title`, `lines`: [{`text`, `runs`: [{`text`, style}]}]. A style lists only non-default values (`bold`, `dim`, `italic`, `underline`, `blink`, `inverse`, `hidden`, `strike`, `overline`, `fg`, `bg`, `underlineColor`, `link`; colors are a palette index or `#rrggbb`). `error` if the session is missing |
| `shell-commands` | `list`: [{`cmd`, `exit`, `time`, `seconds`, `running`, `output`, `cut`}], newest last |
| `uploaded` | `path`, relative to the session folder |
| `detached` | `session` (its terminal ended) |
| `killed` | `session` (the app hides the row at `kill`; a row still listed after 5 s comes back with an error) |
| `projects` | `list`: `{ name, path, git, modified, icon? }` |
| `dir` | `path` (absolute), `parent` (null at `/`), `entries`: `{ name, dir, size, mtime }` (`mtime`: epoch ms), folders first |
| `file` | `path`, `size`, `mtime`, `binary`; `truncated`, `utf8` (false: the bytes are not valid UTF-8; the editor stays read only) and `text` (empty for a binary file) |
| `file-search` | `path` (resolved), `q`, `case`, `hits`: `{ file (relative to path), line, text (300 characters at most) }`, `more` (true: cut at 300 hits or by the time limit), `error` (a bad query) |
| `saved` | `path`, `mtime`: the answer to `save` |
| `save-error` | `path`, `error` |
| `git-status` | `path`, `repo` (false outside a repo: no other field); `root`, `branch` (`HEAD` when detached), `ahead`, `behind`, `files`: `{ path, x, y, kind, staged, unstaged, old }`. `x` and `y` are the two letters of `git status --porcelain`; `kind` is `modified`, `added`, `deleted`, `renamed`, `untracked` or `conflict`; `old` is the earlier name of a rename. Untracked files are listed one by one |
| `git-diff` | `root`, `file`, `staged`, `full`, `truncated` (the diff text was cut at 1 MB), `binary`, `added`, `removed`, `head` (the header lines), `hunks`: `{ header, oldStart, oldLines, newStart, newLines, section, lines }`; a line is `{ k, t, o, n, noEol }`: `k` is `" "`, `"+"` or `"-"`, `o` and `n` the old and new line numbers (0 when the line has none) |
| `git-applied` | `root`, `file`, `action`, `hunk`, `trashed` (where a reverted new file went) |
| `git-error` | `op` (`status`, `diff`, or the action of `git-apply`), `path`, `file`, `error`: the last lines of the git error |
| `trashed` | `name`, `to` |
| `repos` | `list`: `{ nameWithOwner, isPrivate, description, updatedAt }` |
| `cloned` | `name` |
| `chat` | `session`: the session of the items; `items`: chat items (a `user` item has `cid` when it came from an app message with that `cid`); `reset`: true when `items` replaces the list; `available`: false when the window has no transcript. The app drops a `chat`, `usage` or `working` message whose `session` is not the session that it shows: after a tab switch, a message of the tab before can still be on the way. It replaces the bubble of the `cid` of a `user` item, and matches by text only when the item has no `cid` |
| `working` | `session`; `working`: `{ detail }` or null: the agent works, from the spinner of a Claude Code screen (read every 600 ms) or the state of a chat-only window. The app shows a spinner only. `detail` is null, or why the agent waits: a failed request that goes again, with its cause and the wait ("Retrying 2/10: Connection error · next try in 7 s" from the screen, "Retry 2/10: No connection to the service · next try in 4 s" from an `api_retry` event of Claude Code or a bridge), or "No answer from the service for N s" for a chat-only turn that is silent for 20 s with no tool that runs, or "No answer since your message for N s. If it stays, close the chat and resume it from History" when the agent sent no line since the message. The app shows it in red beside the spinner. mttyd sends the message again only when `detail` changes. Null when work stops |
| `queue` | `session`; `list`: `{ id, text, files, claude?, cid? }` (`text` holds the file names when the message has no words), messages that wait for the turn to end (`claude`: in Claude Code's own queue). Sent on change and on `attach` |
| `taken-back` | `session`, `text`: the prompt that a Stop gave back to the input box of Claude Code. |
| `usage` | `session`; `usage`: `{ fiveHour, sevenDay, context, model, modelId, effort, cost, tokens, windows }` or null. Claude Code: from the status line JSON, plus one model's weekly window ("Fable (7 days)") in `windows`. Codex: rollout `rate_limits` (300 minutes or less is `fiveHour`, 10080 is `sevenDay`, any other goes in `windows` as `{ label, used_percentage, resets_at }`). OpenCode: `cost` (dollars, 0 on a plan) and `tokens` from `opencode session export`. pi: the same two, summed from the chat file. A new connection gets it again. `fiveHour` and `sevenDay` are `{ used_percentage, resets_at }`; `context` is the status line `context_window` object. Claude Code plan limits are live: mttyd polls the usage API (`usage-refresh`) and the newest sample wins by its own time (a status line: the time of its last request). The usage message is sent again when a poll changes the limits. On a 401 the poll data is stale and the status line numbers show |
| `commands` | `list`: `{ name, description }`: built-ins, then skills and command files of `~/.claude` and `<project>/.claude` |
| `image` | `src`; `mime` and `data` (base64), or `error` |
| `local` | `model`, `name`, `size`, `gpu`; `state`: `none`, `installing`, `ready` or `failed`; `line`: the last output line of the install |
| `models` | `harness`; `list`: `{ id, name, group, note, usable, efforts }` (`efforts` only for Codex, from `~/.codex/models_cache.json`); `efforts`; `ready`: false while the harness has no login; `info`: text for the Settings list |
| `alert` | `session`, `kind` (`done` or `waiting`), `title`, `text`, `reply` (a done alert: the last reply, at most 300 characters; for Claude Code, and for chat only of every agent): to every app |
| `error` | `error`, `id` |
| `wake` | `busy`: true while an agent of some session works. Sent on change, once a minute, and to each new client. The app holds its wake lock only while there is work |
| `sent` | `session`, `cid`, `queued`: the message with that `cid` is in the window (`queued` false) or in a queue (`queued` true). The app shows "Sent" until the transcript line replaces the bubble |
| `send-failed` | `session`, `cid`, `error`: the message did not reach the agent (the chat is closed, the paste failed, or a queued message could not go in when the turn ended). The app marks the bubble red; a tap sends the same `cid` again |

A session is `{ name, path, window, chat, limit, title, busy, mode, prompt, waiting, headless, attached }`. `chat` is the Claude Code chat id: a `new` with `resume` of a running chat replies with its session. `limit` is `{ resetsAt, wait, at, retry, accounts: [{ harness, name, signedIn, used, resetsAt }] }` while a usage limit stops the window, for any agent: Claude Code from its plan limits or its limit line, the others from the error of the last turn (`limitInfo`) or an error line at the foot of a terminal screen. `wait` is true while mttyd waits to send the last message again at `at`: every limit waits by itself, at the reset, or every 15 minutes when the agent named no reset (`retry`). `accounts` lists the other Claude Code accounts, and is empty for other agents. `headless` is true for a chat-only window (any agent whose `caps.chat` is true). `login` of a chat-only window is the sign-in of its agent over ACP: `{ url, code: false, title, shown? }` (`shown`: the device code of the link). `waiting` is `{ type, message }` when Claude Code waits for something with no card (the app offers the terminal). `external` is `{ pid, since }` while the window follows a chat that another process runs (a `claude -p` job, a `claude` in another terminal), else null. mttyd refuses `send`, `interface` and `account` on it while that process lives. After the process ends, the first `send` takes the chat over: mttyd starts the agent on it with the options of the `new`, then sends the text.
`mode` is the permission mode from the foot of the screen. `prompt` is `{ question, detail, options, selected, kind, form }` while Claude Code shows a choice (a permission, the trust, a question), else null. `kind` is `permission` or `form` (a list of questions) when mttyd holds the request.
A `done` alert comes from the Claude Code `Stop` hook, which writes a line to `<status file>.events`. A `waiting` alert comes when a new `prompt` shows.
The session watcher (`watchSessions`) looks each 1.5 s while an agent works, and for 30 s after an action: a message, a key in a terminal, a session that starts or ends. Else it looks each 15 s. A write to a hook file (`.json`, `.events`, `.answer`, `.notify`) starts a look at once, so a done alert never waits for the slow look.
`busy` is true while the spinner line of the agent shows.


## Status line

mttyd starts each Claude Code window with `--settings ~/.config/mtty/claude-settings.json`, `MTTY_STATUS` in the environment and `--append-system-prompt-file` (the notes of `mttyd/notes.js`).
The status line command saves the status JSON to `~/.cache/mtty/status/<session>.<harness>.json`, then runs the user's own status line command. The JSON gives the transcript path. A window from before this uses the newest transcript of its folder. `claude` models come from its own catalog, with a built-in fallback list.

## Harnesses

`local` lists the Local AI models (table `LOCAL_MODELS` in `server.js`). Each runs on the CPU in its own llama.cpp server. The first install builds llama.cpp and downloads the model.
The table `HARNESS` in `server.js` maps harness names to commands. `~/.config/mtty/harness.json` adds or overrides names.
A command with `CLAUDE_CONFIG_DIR=<dir> claude` is a Claude Code account of its own: own login and chats, shared `CLAUDE.md`, skills, commands, agents and project memory with `~/.claude`.
Tmux sessions use their own server: `tmux -L mtty attach`. mttyd removes `SSH_*`, `CLAUDE*` and `TMUX*` from the window environment.

## Hook bridge

Claude Code runs the bridge for the `PermissionRequest` and `Notification` hook events and sends the event as JSON on stdin. The bridge is `mttyd/prebuilt/mtty-hook` (C, `tools/mtty-hook/mtty-hook.c`). When that file is missing, `node mttyd/hook.mjs` runs: it has the same files and the same output. All files sit next to `$MTTY_STATUS`:

- `.log`: one JSON line for each event: `at`, `event`, `tool`, and `type` or `note`.
- `.notify`: a `Notification` event as `{ at, type, message }` (`message` is 300 characters at most).
- `.perm.<id>.json`: a `PermissionRequest` as `{ at, pid, tool, input, suggestions, mode }`. The bridge writes it with a rename and waits for `.perm.<id>.answer`. `ExitPlanMode` is not held: the terminal screen shows the plan.
- The answer `{ behavior: allow|deny, updatedInput?, updatedPermissions?, message? }` becomes the `hookSpecificOutput` decision on stdout. An answer with no `behavior` gives no output: Claude Code asks in the terminal. The bridge removes both files on exit, also on SIGTERM and SIGINT.

## Shell hooks and the command log

mttyd starts bash, zsh and fish with the hooks in `mttyd/shell`, after the user's rc file. The hooks send OSC 133 marks and write one JSON line per command start and end to `$MTTY_STATUS.cmds` (`start`, `cmd`, `time`; `end`, `exit`, `time`). After `clear` the output can be wrong.

`mtty-screen` uses `screen` and `shell-commands`: `list`, `[show] [session]`, `last [session]`, `commands [session]`, `--json`.

## mtty-api (CLI to the app)

`mtty-api <command>` (`mttyd/mtty-api.mjs`) sends `{t:'api', cmd, text}`. The main app link answers `{t:'api', req, ok, text?, data?, error?}` (`ApiCommand.kt`). Flow and time-outs: `docs/ARCHITECTURE.md`.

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
