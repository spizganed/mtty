# Protocol: Settings and storage messages

This file adds to `PROTOCOL.md`. It lists the messages of the Settings screens. Facts come from the `handle...` functions in `mttyd-go` (`settings.go`, `agents_providers_extra.go`, `schedules_storage_extra.go`, `files_storage.go`) and the
decoders in `Mttyd.kt` and `StorageClient.kt`.

## App to mttyd

| Message | Fields | What mttyd does |
| --- | --- | --- |
| `system-check` | `refresh` | Which packages of Ubuntu have an update. `refresh` loads the package lists first. Answer: `system-packages` (`list`, `error`). |
| `system-update` | `what` | Runs the update of the packages of Ubuntu, then of each installed agent. `what`: `packages` or `agents` does only that half. Progress comes as `system` (running, line, step, steps, log). |
| `agent-install`, `agent-remove` | `id` | Installs or removes one agent. Progress comes as `agents`. |
| `agent-login-start` | `id`, `target`, `action` | Starts the sign-in of an agent (`apAgentLogin` in `agents_providers_extra.go`: Codex, Grok, Cursor, Antigravity, Hermes, Oh My Pi `pi`, pi `pimono`, OpenCode) or of a Claude Code account (`claude`, `claude_<id>`) in a terminal window, then sends `created` and `agent-login`. OpenCode takes the service as `target` and `login` or `logout` as `action`. |
| `agent-tools` | | Answers `agent-tools`. |
| `agent-tools-set` | `id`, `on` | Turns a group of agent tools on or off (`mcptools.go`, `~/.config/mtty/agent-tools.json`: `{"off":[...],"delegateSubagents":true}`). Writes the notes of the agents again and tells the running chats (`notifications/tools/list_changed`). Every client gets `agent-tools`. |
| `agent-accounts`, `agent-account-add`, `agent-account-rename`, `agent-account-remove`, `agent-account-use` | `agent`; `id`, `name`, `service` | The accounts of an agent beside Claude Code (`accounts.go`). Answers `agent-accounts`: `agent`, `list` of `{ id, name, signedIn, active, service, serviceName }`. `claude-account-rename` takes `id`, `name` |
| `keys-scan` | | Looks for keys in Linux (`scanKeys` in `keyscan.go`) and answers `keys-scan`: names only, never a value. It reads no file over 1 MB, follows no link out of the home folder, and skips the login places of the agents (`keySkip`). |
| `oc-auth-list` | | Lists the OpenCode accounts: `ocauth-list`. |
| `agy-usage` | | Runs `agy usage --json` and answers `agy-usage`. Also cached for `usage-all`. |
| `agy-orchestrator` | | Reads Antigravity Orchestrator `planner` and `executor` from `~/.gemini/antigravity-cli/settings.json` and answers `agy-orchestrator`. |
| `agy-orchestrator-set` | `planner`, `executor` (optional strings) | Saves Orchestrator `planner` and/or `executor` into `~/.gemini/antigravity-cli/settings.json` and answers `agy-orchestrator`. |
| `storage-caches` | `fresh` | Lists build caches: `storage-caches`, growing until `done`. |
| `storage-safe` | | Lists the safe cleans that have something to remove: `storage-safe`, growing until `done`. |
| `storage-clean` | `id` (`pip`, `gradle-logs`, `claude-versions`, `claude-cli-cache`, `npm`, `gradle-caches`, `status-streams`, `claude-tmp`, `empty`, `temp`) | Removes what that safe clean names now (mttyd finds the paths itself; the files of open chats stay) and answers `storage-cleaned`. |
| `tmp-clean-state` | | Answers `tmp-clean`. |
| `tmp-clean` | `off` (true: no auto clean; the default), `now` (true: clean now) | Changes the auto clean of `/tmp` and the other leftovers (`files_storage.go`, `~/.config/mtty/tmp-clean.json`). The auto clean runs a minute after mttyd starts and then every hour (entries that came or changed more than 6 h ago), and when the last session closes (1 h). It keeps what a process holds open, sockets, pipes, locks, the folders of tmux and X, `mtty-attach`, the bridge transcripts and the `claude-0` folders of the open chats. The same run removes the `session-env` folders of Claude Code older than a day (not of an open chat), the status files of sessions closed for 7 days, and the `.deb` files of `/var/cache/apt/archives` when no process holds a file in `/var/lib/dpkg`. Answers `tmp-clean`, and again when a clean that `now` started ends. |
| `tools-info` | `fresh` | Asks for the version, the newest version, the sign-in state and the size of each installed agent and module. mttyd sends one `tools-info` for each, as each is ready. It keeps an agent answer for 10 min; `fresh` asks again. |
| `schedules` | | Answers `schedules`. |
| `schedule-save` | `schedule`: `{ id, name, cwd, harness, model, effort, source, prompt, repeat (once, daily, weekdays, hours), at (HH:MM; once: YYYY-MM-DDTHH:MM), every (hours), on }` | Adds or replaces a scheduled chat (`schedules_storage_extra.go`, `~/.config/mtty/schedules.json`). A schedule that cannot run gives an error. A new schedule, a new time and a switch to on count from the save: a time that passed before it does not run. Every client gets `schedules`. |
| `schedule-remove` | `id` | Removes a scheduled chat. Every client gets `schedules`. |
| `schedule-wake` | `at` (ms, not read) | Sent by the app when its alarm (`ScheduleAlarm.kt`) started it at `at`. Runs each due schedule at once. No answer. |
| `schedule-run` | `id` | Runs a scheduled chat now: a new chat with its prompt (chat only when the agent can). Every client gets `schedules`. |
| `storage-delete` | `path` | Deletes a file or folder. Some folders never go: the home folder, `~/projects`, `~/.config`. Answers `storage-deleted`. |

## mttyd to the app

| Message | Fields |
| --- | --- |
| `system-packages` | `list` (names of the packages with an update), `error` (string or null) |
| `agent-tools` | `groups`: `{ id, on }` (`alerts`, `clipboard`, `device`, `location`, `share`, `agents`, `delegate-subagents` (off by default: a delegate starts no subagents), `apps`, `servers`, `browser`, `keys`), `prompt` (the text that a Claude Code chat gets now), `promptChars` |
| `keys-scan` | `found`: at most 100 of `{ path, service, what, names }`, sorted by service. `service`: `ssh`, `gpg`, `android`, `apple`, `google`, `github`, `gitlab`, `huggingface`, `npm`, `pypi`, `docker`, `aws`, `kubernetes`, `rclone`, `cloudflare`, for variables their first word in small letters (`openai`), or empty. `names`: hosts, profiles, variables; for SSH the comment, the type and the fingerprint |
| `agy-usage` | `ok`, `error`, `account`, `groups`: `{ name, limits: [{ label, pct, note }] }` for each model group |
| `agy-orchestrator` | `planner`, `executor`, `planners` (list of planner strings), `executors` (list of executor strings) |
| `agent-login` | `id`, `kind` (`terminal`), `session` | Opens the sign-in terminal session in the app |
| `ocauth-list` | `lines`: the text lines of the OpenCode accounts list |
| `storage-caches` | `items`: `{ path, label, project, bytes }`, `done`, `at` |
| `storage-safe` | `items`: `{ id, label, detail, count, bytes, paths? }` (`paths`: what `empty` and `temp` would delete, 1000 at most), `done` |
| `storage-cleaned` | `id`, `freed` (bytes) |
| `tools-info` | `kind` (`agent`, `module`), `id`, `version` (null: unknown), `latest` (the newest npm version, null: unknown), `update` (`latest` is higher), `signedIn` (true, false, or null when mttyd cannot tell: it only checks that a login file or key is there), `bytes` (size of the program on disk) |
| `storage-deleted` | `path`, `freed` (bytes) |
| `tmp-clean` | `off`, `running`, `last`: `{ count, bytes, at, why }` (`why`: `hourly`, `closed`, `manual`), or null before the first clean |
| `schedules` | `list`: the schedules of `schedule-save`, each with `last` (ms of the last run, 0: none), `since` (ms of the save that set its time or switched it on) and `next` (ms of the next run, null: none) |
