# Protocol: Settings, storage and Local AI messages

This file adds to `PROTOCOL.md`. It lists the messages of the Settings screens. Facts come from `mttyd/server.js` (`handlers`) and the
decoders in `Mttyd.kt`, `StorageClient.kt` and `HuggingFaceClient.kt`. `mttyd/protocol.test.js` fails when a message is missing here and in `PROTOCOL.md`.

## App to mttyd

| Message | Fields | What mttyd does |
| --- | --- | --- |
| `system-update` | | Runs the update of the Linux system, then of each installed agent. Progress comes as `system` (running, line, step, steps, log). |
| `agent-install`, `agent-remove` | `id` | Installs or removes one agent. Progress comes as `agents`. |
| `agent-login-start` | `id`, `target`, `action` | Starts the sign-in of an agent (`AGENT_LOGIN`: Codex, Grok, Cursor, Antigravity, Hermes, Oh My Pi `pi`, pi `pimono`, OpenCode) or of a Claude Code account (its harness: `claude`, `claude_<id>`) in a hidden window, then sends `agent-login`. OpenCode takes the service as `target` and `login` or `logout` as `action`. |
| `agent-login-choose` | `index` | Picks a row of the list on the screen: arrow keys, then Enter. A list with `keys` (a line prompt) types the key of the row, then Enter. |
| `agent-login-state` | `id` | Sends `agent-login`. |
| `agent-login-cancel` | | Ends the sign-in window. |
| `agent-login-text` | `text` | Types a text into the sign-in window and presses Enter: a key, an answer, or the code of a page. An empty text presses only Enter (it keeps the default of an `optional` prompt). |
| `account-login` | `id` | GitHub only: starts the browser code flow. Other ids give an error. |
| `account-token` | `id`, `token` | Signs in with a token for a host. |
| `account-logout` | `id` | Signs out of one host. |
| `account-cancel` | `id` | Stops a login in progress. |
| `account-install` | | Installs the git CLIs (`gh` and `glab`). |
| `pi-status` | | Answers `pi-providers`. |
| `pi-install` | | Installs Oh My Pi, then answers `pi-providers`. |
| `pi-key` | `provider`, `key` | Saves the key of a provider, then sends `pi-providers`. |
| `openrouter-key` | `key` | Saves the OpenRouter key and sends `models`. |
| `oc-auth-list` | | Lists the OpenCode accounts: `ocauth-list`. |
| `agy-usage` | | Runs `agy -p "/usage" --output-format json` and answers `agy-usage`. Also cached for `usage-all` and live chat usage. |
| `agy-orchestrator` | | Reads Antigravity Orchestrator `planner` and `executor` from `~/.gemini/antigravity-cli/settings.json` and answers `agy-orchestrator`. |
| `agy-orchestrator-set` | `planner`, `executor` (optional strings) | Saves Orchestrator `planner` and/or `executor` into `~/.gemini/antigravity-cli/settings.json` and answers `agy-orchestrator`. |
| `local-stats` | | Sends one `local-stats` for each ready model. |
| `local-remove` | `model` | Removes a model file. A model from Hugging Face also leaves the list: `local-gone`. Else `local`. |
| `hf-search` | `q` | A search text, or a link to a repo or a file. Answers `hf-results`, `hf-files` or `hf-error`. |
| `hf-files` | `repo` | Lists the GGUF files of a repo: `hf-files`, or `hf-error`. |
| `hf-add` | `repo`, `file`, `size` | Adds the file as a local model and starts the download: `local`, then `hf-added`. |
| `storage-scan` | `path` (empty: home), `fresh` | Scans a folder. A `storage` message grows until `done`. `fresh` measures again. |
| `storage-caches` | `fresh` | Lists build caches: `storage-caches`, growing until `done`. |
| `storage-projects` | `fresh` | Lists the folders of `~/projects`: `storage-projects` at once with `loading` rows, then one message each time a project has its branch, changed files and size, until `done`. |
| `storage-safe` | | Lists the safe cleans that have something to remove: `storage-safe`, growing until `done`. |
| `storage-clean` | `id` (`pip`, `gradle-logs`, `claude-tmp`) | Removes what that safe clean names now (mttyd finds the paths itself) and answers `storage-cleaned`. |
| `tmp-clean-state` | | Answers `tmp-clean`. |
| `tmp-clean` | `off` (true: no auto clean), `now` (true: clean now) | Changes the auto clean of `/tmp` and the other leftovers (`tmpclean.js`, `~/.config/mtty/tmp-clean.json`). The auto clean runs a minute after mttyd starts and then every hour (entries untouched for 6 h), and when the last session closes (1 h). It keeps what a process holds open, sockets, pipes, locks, the folders of tmux and X, `mtty-attach`, the bridge transcripts and the `claude-0` folders of the open chats. The same run removes the `session-env` folders of Claude Code older than a day (not of an open chat), the status files of sessions closed for 7 days, and the `.deb` files of `/var/cache/apt/archives` when no process holds a file in `/var/lib/dpkg`. Answers `tmp-clean`, and again when a clean that `now` started ends. |
| `procs` | | Answers `procs`: the process table (`procs.js`). |
| `proc-stop` | `pid`, `start` (the start time from `procs`) | Stops a process of the Linux system: SIGTERM, then SIGKILL after 5 s when it still runs with the same start time. Not mttyd itself. Answers `procs` 0.6 s later, or `error` when the process ended. |
| `metrics` | `range` (`1h`, `24h` or `7d`) | Answers `metrics`: the samples of the range in steps (`metrics.js`). |
| `metrics-app` | `data`: the numbers of the app for the last minute (`AppMetrics.kt`: `frames` `{ n, janky, p50, p95, p99, max, delayP95, inputP95, animP95, layoutP95, drawP95, syncP95, issueP95, swapP95, gpuP95, screens }`, `pssKb`, `javaHeapKb`, `gc`, `currentMa`, `level`, `tempC`, `charging`, `thermal`, `rxBytes`, `txBytes`) | The next sample of mttyd takes them. No answer. |
| `cpu-profile` | `secs` (1 to 120, 20 by default) | Profiles the CPU of mttyd for that long (`node:inspector`). Answers `cpu-profile` with `file`: a `.cpuprofile` in `~/.cache/mtty` (Chrome DevTools opens it; `node mttyd/profile-top.mjs <file>` lists the functions by own and total time), or `error`. |
| `tools-info` | `fresh` | Asks for the version, the newest version, the sign-in state and the size of each installed agent and module. mttyd sends one `tools-info` for each, as each is ready. It keeps an agent answer for 10 min; `fresh` asks again. |
| `schedules` | | Answers `schedules`. |
| `schedule-save` | `schedule`: `{ id, name, cwd, harness, model, prompt, repeat (once, daily, weekdays, hours), at (HH:MM; once: YYYY-MM-DDTHH:MM), every (hours), on }` | Adds or replaces a scheduled chat (`schedules.js`, `~/.config/mtty/schedules.json`). A schedule that cannot run gives an error. Every client gets `schedules`. |
| `schedule-remove` | `id` | Removes a scheduled chat. Every client gets `schedules`. |
| `schedule-wake` | `at` (ms) | Sent by the app when its alarm (`ScheduleAlarm.kt`) started it at `at`. Runs each due schedule; a schedule that never ran counts as due from `at` minus 60 s. No answer. |
| `schedule-run` | `id` | Runs a scheduled chat now: a new chat with its prompt (chat only when the agent can). Every client gets `schedules`. |
| `storage-delete` | `path` | Deletes a file or folder. Some folders never go: the home folder, `~/projects`, `~/.config`. Answers `storage-deleted`. |

## mttyd to the app

| Message | Fields |
| --- | --- |
| `pi-providers` | `installed`, `installing`, `line`, `list`: `{ id, name, hasKey }` for each provider |
| `agy-usage` | `ok`, `error`, `account`, `groups`: `{ name, limits: [{ label, pct, note }] }` for each model group |
| `agy-orchestrator` | `planner`, `executor`, `planners` (list of planner strings), `executors` (list of executor strings) |
| `agent-login` | `id`, `kind` (`wait`, `choice`, `text`, `link`, `done`, `error`, `none`), `title`, `options` and `selected` (a choice), `keys` (a choice that a typed key picks: the key of each row), `secret` (a text that is a key), `optional` (a text with a default: an empty answer keeps it), `url`, `code` (null when the agent shows only a link), `input` (`code`: the window waits for a code from the page), `text` (done or error; Hermes done: "Hermes uses <model> through <provider>") |
| `ocauth-list` | `lines`: the text lines of the OpenCode accounts list |
| `local-stats` | `model`, `running`, `promptTps`, `genTps`, `busy`, `rssMb` |
| `local-gone` | `model`: a custom model that was removed |
| `hf-results` | `models`: `{ repo, downloads, likes }` |
| `hf-files` | `repo`, `files`: `{ name, size }` smallest first, `ram` (bytes of the phone) |
| `hf-added` | The file was added: the app clears its search. |
| `hf-error` | `text` |
| `storage` | `path`, `parent`, `entries`: `{ name, path, bytes, dir }`, `done`, `total`, `free`, `error`, `at` (ms of the oldest size) |
| `storage-caches` | `items`: `{ path, label, project, bytes }`, `done`, `at` |
| `storage-projects` | `items`: `{ name, path, bytes, branch (null: no repo or a detached HEAD), changed (null: no repo), repos (a folder with no repo of its own: the number of repos in it, whose changes it sums), last (ms of the last commit, git change or folder change), loading }`, newest first, `done` |
| `storage-safe` | `items`: `{ id, label, detail, count, bytes }`, `done` |
| `storage-cleaned` | `id`, `freed` (bytes) |
| `tools-info` | `kind` (`agent`, `module`), `id`, `version` (null: unknown), `latest` (the newest npm version, null: unknown), `update` (`latest` is higher), `signedIn` (true, false, or null when mttyd cannot tell: it only checks that a login file or key is there), `bytes` (size of the program on disk) |
| `storage-deleted` | `path`, `freed` (bytes) |
| `tmp-clean` | `off`, `running`, `last`: `{ count, bytes, at, why }` (`why`: `hourly`, `closed`, `manual`), or null before the first clean |
| `procs` | `list` of `{ pid, ppid, name, args (300 chars at most), kind (chat, service, build, mtty, app, other), owner (`session:<name>`, `service:<id>` or null, from MTTY_SESSION and MTTY_SVC), orphan, cpu (share of one core since the last sample), rss, writes (bytes since start), writeRate (bytes a minute), idleMs, age, nice, state, start, self }`, `mem` `{ total, available, swapTotal, swapFree }`, `load` (3 numbers), `cores` (the small cores), `actions` (the last 20 `{ at, name, why }` that the rules did) |
| `metrics` | `range`, `since`, `until`, the steps (60 for 1h, 96 for 24h, 84 for 7d; each `{ t, ... }` with the mean of the samples in it): `cpu` and `writes` (by group: app, chat, service, build, mttyd, sync, other), `mem` (`available`, `swapUsed`), `loop` (`p50`, `p99`, `max` in ms), `frames` (`p50`, `p95`, `p99`, `janky` in %), `battery` (`currentMa`, `tempC`); and `summary` (`metrics.js` `summary`: mean, p95 and max of each number, `topCpu`, `topWrites`, `grew`) |
| `cpu-profile` | `file`: the path of the profile |
| `schedules` | `list`: the schedules of `schedule-save`, each with `last` (ms of the last run, 0: none) and `next` (ms of the next run, null: none) |

## Other

`thinking` is a request from mttyd to the pi extension of a window (`{ t: 'thinking', level }`), not a message to the app.
