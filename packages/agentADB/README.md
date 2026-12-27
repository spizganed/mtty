# agentADB

Lives in [github.com/spizganed/mtty](https://github.com/spizganed/mtty) under `packages/agentADB/`. The standalone repo is a read-only mirror; open issues and PRs at spizganed/mtty.

**Drive an Android app from the command line, on a phone that a person also uses.**

`pp` is one program on top of `adb`. It taps, types, waits, reads the screen as text and takes screenshots.
It is made for AI coding agents (Claude Code, Codex, OpenCode and others) that test an app on a real phone. A person can use it as well.

## The safety rule

**`pp` acts only in the app under test, and only while that app is on top.** If the person opens another app, `pp` stops and does nothing. A script cannot tap your messages or your bank app by mistake.

- Before each input, the phone checks in the same request that the app is on top of that display, and that it owns the window at that point. A bubble, a dialog or the keyboard of another app over the point means no input.
- On Android 13 and newer the input also names the app that may get it. The system drops it when another app comes over it at that very moment.
- `pp` never answers a permission dialog. It names the app that shows the dialog, and the agent tells the person.
- When the second display of a session is gone, `pp` stops. It never goes on with the phone screen.
- `pp` never rotates the phone. Some phones turn auto-rotate on during a test: `pp` puts it back and writes that to `rotation.log`.
- `pp open --restart` refuses when the shell runs inside the app itself: it would end its own session.

When `pp` stops with exit code 10, do not work around it. The person uses the phone.

### Limits that the user sets

`~/.config/agentADB/limits.json`: `{"screen": "hidden", "apps": "project", "allow": ["com.example.other"], "adb": "guard"}`. In mtty, Settings, agentADB writes it.

- `screen`: `hidden` (only a display of its own) or `any` (the phone screen too).
- `apps`: `project` (only the app ids that the build files of the git project name, and their variants such as `.debug`) or `any`. `allow` adds single apps.
- With no file, mtty uses `hidden` and `project`. A standalone `pp` has no limits.
- Exit code 13: the user does not allow it. The agent asks them.

- `adb`: `guard` or `free`, in mtty only. There, the `adb` of an agent goes through `pp` first (`guard.go`). `install`, `logcat`, `push`, `pull` and reads go on. Taps, screen dumps, pictures and app starts are refused, and the message names the `pp` command. Changes to the phone, and to apps that are not of the project, are refused too, and the agent tells the user. A terminal of the user has the plain `adb`.

The limits guide an agent that means well. They are no wall: a program can still find the real `adb`.

## Install

- **In [mtty](https://github.com/spizganed/mtty):** nothing to do. `pp` is part of the app.
- **With Go 1.26 or newer:** `go install github.com/spizganed/agentADB/cmd/pp@latest`
- **From the source:** `CGO_ENABLED=0 go build -o dist/pp ./cmd/pp` in this folder. The result is one static file.

You also need the `adb` program, and an Android phone with USB debugging or Wireless debugging on (`adb devices` lists it).
There is nothing to install on the phone.

## A first session

```sh
pp use com.example.app          # the app under test; find the id with: adb shell pm list packages
pp display hidden --open        # the app opens on a display of its own, the person keeps the phone
pp texts                        # what the screen shows
pp tap "Sign in"                # prints what changed: ok tap "Sign in": + "Email", "Password" (-3)
```

Send the steps that you know in one call:

```sh
pp run <<'EOF'
tap "Email"
type 'me@example.com'
tap "Password"
type 'my secret & symbols'
try tap "Not now"        # a failure here does not stop the run
tap "Sign in"
wait "Welcome" 10
EOF
pp display off                  # at the end
```

`pp run` reads all lines first, so a typo stops it before the first step. It stops at the first step that fails, names the line and prints the screen.
`tap` waits for its label and `open` waits for the app: write no `sleep`.

`pp help` is one screen, and `pp help tap` says more about one command. `pp init` adds one line about `pp` to `AGENTS.md` and `CLAUDE.md` in the current folder. In mtty it writes nothing: mtty tells its agents by itself.

## Commands

| Command | What it does |
|---|---|
| `pp use <app id>` | Set the app under test for this session. `PP_PKG` wins over it. |
| `pp open [--restart] [args]` | Bring the app to the front and wait until it shows (20 s). `--restart` ends it first. The rest goes to `am start` (`--es key value`, `-d uri`, `-n` with an activity of the app). |
| `pp tap "label" [n]` | Wait for the label (5 s) until it stands still, then tap it: the first, or the n-th. |
| `pp tap @3` | Tap control 3 of the last `pp ui`. It must still be there with the same label, class and place, else exit 2. |
| `pp hold "label" [n]` | Long press (800 ms). Takes `@3` too. |
| `pp type "text"` | Put text into the field with the focus. |
| `pp key NAME` | `enter`, `back`, `del`, `paste`, or an Android key name or number. |
| `pp wait "text" [secs]` | Wait until a text that contains this one shows (20 s). `pp wait --gone "text"` waits until it is gone. |
| `pp go "label" "text" [secs]` | `tap`, then `wait`. |
| `pp find "label" [n]` | Scroll down until the label shows, at most n screens (8). |
| `pp scroll [down\|up]` | Scroll most of one screen. |
| `pp fling down\|up [n]` | n fast flings (3). `pp fling up` goes to the top of a list. |
| `pp swipe x1 y1 x2 y2 [ms]` | Swipe between two points (300 ms). |
| `pp tapxy X Y` | Tap a point, in real pixels. |
| `pp xy "label" [n]` | Print the centre of a label. |
| `pp texts [pattern]` | The texts of the app, 50 lines at most. `--all` adds the other apps on that display and has no limit. |
| `pp ui [pattern]` | The controls with numbers, also those with no label. |
| `pp shot [--full] [--crop X] [file]` | Screenshot, 720 px wide. `--crop` takes a label, `@3` or `x1,y1,x2,y2`. Prints the path, or `unchanged: <path>` for the same picture as the last one. |
| `pp run [file]` | Many steps, one for each line. Extra steps: `expect "text"` (fails at once), `sleep SECS`, `try <step>`. |
| `pp front` | Exit code 0 when the app is on top. |
| `pp locked` | Exit code 0 when the phone is locked. |
| `pp display [hidden\|locked\|off\|sleep\|wake]` | The second display, see below. With no word: which display is yours, and which belong to other agents. `hidden --open` also opens the app. |
| `pp audit` | Touch targets under 48 dp and controls with no label. |
| `pp compare a.png b.png` | The part of the screen that differs, on a 24 px grid. |
| `pp log start\|show [pattern]` | The log lines and crashes of the app since `start`, the last 60. |
| `pp perf start\|show` | Frame counts and frame times since `start`, and the log lines of the app with the tag `Perf`. |
| `pp init`, `pp version`, `pp help` | The block for agents, the version, a short help. |

Labels: a full match comes first, then the same text in any case, then the one label that has your text before a comma ("Search" is "Search, Tab 2 of 4"). After 2 s `pp` also takes the one label that contains your text, and says so. With two or more it taps none.

A step that changes the screen waits until the screen settles (about 1 s at most) and prints up to 12 new labels and the number of labels that went away. In a run only the last step prints this.

## Exit codes

| Code | Meaning |
|---|---|
| 0 | ok |
| 1 | a wrong call, or an error of adb or the phone (also `front` and `locked` for "no") |
| 2 | no such label or number |
| 3 | timeout |
| 4 | the second display did not start |
| 10 | the app is not in front, or another app lies over that point |
| 11 | the phone is locked and there is no second display |
| 12 | the second display is gone |
| 13 | the user does not allow this app or the phone screen (Limits) |

## Displays

With no display on, `pp` works on the phone screen. After `pp display hidden`, all commands work on a second display that no one sees. `pp display off` goes back.

- **Android 14 and newer:** the display of a virtual device. It works while the phone is locked. `locked` asks for this kind only. Why and how: `research/LOCKED-DISPLAY.md`.
- **Android 13 and older:** `pp` downloads scrcpy-server once (with `curl`, 0.7 MB) and checks its SHA-256. This display stops when the phone locks.
- The display sleeps after 60 s with no `pp` command, so the phone can doze. The next command wakes it.
- The size is `1080x2400/420`. Another one: `pp display hidden 1440x3120/560`.
- It has no keyboard window, and Android lets no app there read the clipboard. `pp type` puts the text into the field directly, with any character. A terminal has no such field: there it sends keys, and a character with no key is an error.
- The keys `home`, `power`, `sleep` and `app_switch` are refused there: they act on the whole phone.

## Environment

| Variable | Meaning |
|---|---|
| `PP_PKG` | The app under test. |
| `PP_SESSION` | The name of the session, else `MTTY_SESSION`. Each session has its own display and files. |
| `PP_OUT` | The state folder. Default: `pp-<session>` in the temporary folder. |
| `PP_WAIT` | Seconds that `tap`, `hold` and `xy` wait for a label (5). |
| `PP_DISPLAY` | Work on this display id. `0` is the phone screen. |
| `PP_IDLE` | Seconds until the second display sleeps (60). `0`: never. |
| `PP_HOME=1` | Also act on the home screen and the shade over it, for widgets and tiles. Phone screen only. |
| `PP_OVERLAYS=0` | Do not close known OEM windows (Samsung DeX and the like) over the app on a second display. |
| `PP_OVERLAY_PKGS` | The packages of those windows, with spaces. Replaces the built-in list. |
| `PP_SCRCPY_VERSION`, `PP_SCRCPY_SHA256` | Another scrcpy-server. The version needs its sum. |
| `ANDROID_SERIAL` | The device, when there are several. |
| `ANDROID_ADB_SERVER_ADDRESS`, `ANDROID_ADB_SERVER_PORT` | The adb server (127.0.0.1, 5037). |
| `ADB_READY_ADDR` | An address to connect to when no device answers, for example `localhost:5555`. |

## How it works

- `pp` speaks the protocol of the adb server itself. It starts the `adb` program only when no device answers: it restarts the adb server, looks for the Wireless debugging service, and opens port 5555.
- On the first step `pp` copies a small server to the phone and starts it as the shell user (`app_process`). One step is one request: the server checks, acts, and answers with the change.
- The server reads the screen through UiAutomation, the interface of `uiautomator`. Only one program at a time can hold it. The server lets it go 3 s after the last request and ends after 10 min with none.
- It listens on an abstract Unix socket, reached through adb. There is no TCP port. The name of the socket is random and is in a file that only the shell user can read, so no other app can answer in its place. The server answers only root and the shell user.
- An input that may have run is never sent again.
- On the phone screen `pp type` pastes through the clipboard and puts the old clipboard back. It never prints the clipboard.

## Limits

- **Tested on Android 17 only,** on the phone itself, on a second display. Not tested: Android 9 to 16, a PC with a phone over USB, the OEM windows of Samsung, and on the phone screen the paste of `type` and `PP_HOME`.
- Another program that holds UiAutomation (Appium, `uiautomator dump`) stops `pp`, and the other way round.
- A node with no text and no description has no label (games, some web pages). Use `pp ui`, or `pp shot` and `pp tapxy`.
- `perf`: compare a debug build only with a debug build.
- `settle`, `states`, `motion` and `display overlay` are gone.

## Files

```text
cmd/pp        the program
pp/           all commands, and the built phone parts (ppserve.jar, locked.dex)
server/       the phone side in Java: PpServe (the server), Match (labels, the top app), LockedDisplay
research/     how the display works with a locked phone
bin/adb-ready gets a lost adb device back, for mtty/bin/pt
mtty/         tools for the mtty app: pt, px and the protocol tests of mttyd. See mtty/README.md
```

After a change in `server/`, run `sh server/build.sh` (needs `javac` and the Android SDK) and commit the two built files. Tests: `CGO_ENABLED=0 go test ./...`. The tests of `Match.java` need `javac`; without it they are skipped.

## License

MIT. See [LICENSE](LICENSE).
