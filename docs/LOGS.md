# Logs

The app, mttyd and sidepod write their logs to one folder of the app: `files/logs` (`/data/data/<package>/files/logs`).
The folder is outside the Linux system, so the logs stay when the system is broken.

## Files

| File | Who writes it | What it holds |
|---|---|---|
| `app.log` | the app (`Logs.kt`: `Logs.e`, `Logs.w`, `Logs.i`) | errors of the app, uncaught exceptions (with `Crashes.kt`), mttyd start and end |
| `mttyd.log` | mttyd (its stdout and stderr; the app appends them, `DaemonProcess.startMttydOnce`) | everything mttyd prints: the start line and errors (also those of the faster node, `fast node: ...`), as plain lines with no level |
| `sidepod.log` | sidepod (`POD_LOG`, `pod_log` in `packages/sidepod/translate.c`) | each call that the app filter blocked (ENOSYS), each failed launch. Up to 3.9.0: `fastroot.log`; the app renames it (`Logs.init`) |

Settings, Check & logs, Logs also reads `~/.config/mtty/errors.log` of the Linux system when the file exists. mttyd writes to it what a user must be able to report: a panic, a settings file that does not parse, a failed start (`logError` in `mttyd-go/hub.go`).

## New errors at session start

`scripts/app-errors.sh` shows the errors and crashes of both apps since its last run. Run it from a SessionStart hook of your agent, so each agent session starts with them.
- mtty dev: the `E` lines of `app.log`, the crash reports in `files/crashes`, and `errors.log` of its Linux system (through `adb shell run-as`).
- mtty (release): its crashes in the crash buffer of logcat (a release build has no `run-as`), and `errors.log` when the shell runs in its Linux system.
- `--all` shows the last 24 hours.

## Errors in the code

- A step that can fail with no harm to the caller uses `Logs.tryLog(part, what) { ... }`. It gives the value, or null and a `W` line "<what> failed" with the stack.
- A step whose failure the user must know about shows a message (a toast, a line on its page, an error text) and writes an `E` line.
- A bare `runCatching` with no log line is only for a probe (a port check, a date parse with a fallback, an Android API that an old version lacks) and for `close()` or a kill during cleanup.
- A change of a config file reads it first and stops when the read fails (`Services.read`): a write over a file that was not read loses its other entries.

## Line format

```text
<UTC time, ISO 8601> <E|W|I> <part>: <text>
2026-11-23T10:15:02.114Z E Mttyd: mttyd did not start: java.io.IOException: ...
2026-11-23T10:15:04.020Z E sidepod: python3 4711 ENOSYS for syscall 104
```

- `E` is an error, `W` a warning, `I` a fact. A stack follows its line, each frame indented by 4 spaces.
- `mttyd.log` has no level. An error line starts with the date and time of the Go `log` package (for example `2026/12/01 10:15:02 npm move: ...`). Only `app.log` and `sidepod.log` have the line format above.
- sidepod adds the program name and the process id. It writes at most 20 lines for each process, so a program in a loop cannot fill the disk.

## Size

A file over 1 MB becomes `<name>.1` at the next line of `app.log` or at the next app start. One old copy stays. The app copies and empties `mttyd.log` and `sidepod.log` in place, because the running mttyd keeps its log open (`Logs.empty`).

## Share logs

Settings, Check & logs, Logs, **Share logs** writes one text file and opens the share sheet. The file holds:
- the app version, the Android version, the phone model and the Linux system;
- the last 200 KB of each log file, its `.1` copy, `errors.log` and the 3 newest crash reports.

`Logs.redact` removes API keys, GitHub, GitLab, Slack, Google and Tailscale tokens, bearer tokens, and the values of `token`, `password`, `secret` and `api_key` fields.
The rules are in `Logs.kt`; `LogsTest` checks them. Nothing leaves the phone unless the user shares the file.

## Rules for code

- An error that the user must know about shows a message and writes `Logs.e`. An error that the code handles writes `Logs.w`.
- Do not catch an exception and drop it without a log line, except where the code says why the case is normal.
- Never log a key, a token or the text of a chat.
