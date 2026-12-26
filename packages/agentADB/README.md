# agentADB

Lives in [github.com/spizganed/mtty](https://github.com/spizganed/mtty) under `packages/agentADB/`. The standalone repo is a read-only mirror; open issues and PRs at spizganed/mtty.

**Drive an Android app from the command line, on a phone that a person also uses.**

`pp` is a small shell tool on top of `adb`. It taps, types, waits, reads the screen as text and takes screenshots.
Its main rule: **it acts only when your app is in front.** If you open another app, `pp` stops and does nothing.
This protects you. A script cannot tap your messages or your bank app by mistake.

It is made for AI coding agents (Claude Code, Codex, OpenCode and others) that test an app on a real phone. A person can use it as well.

## Why not raw `adb shell input`?

| Problem with raw adb | What `pp` does |
|---|---|
| `input tap 540 1200` needs the pixel position of a button. Positions change with every layout and screen size. | `pp tap "Save"` finds the button by its **text or description** and taps its centre. |
| A tap lands on whatever app is in front. The user switched apps: the tap goes into the wrong app. | Every input command first checks that your app is in front. If not, it exits with code 10. |
| A model needs a screenshot to read the screen. Images cost many tokens. | `pp texts` prints every visible text, one per line. No image is needed. |
| `input text` drops characters and cannot type spaces and symbols well. | `pp type` pastes through the clipboard (with termux-api): the exact text arrives. |
| You do not know whether a screen has loaded. | `pp wait "Done" 10` waits until a text shows. |
| A manual accessibility check takes many screenshots. | `pp audit` finds small touch targets and unlabeled controls from the UI tree. No image. |

## What you need

- A computer (or a phone with a Linux shell) with `adb` and `bash`.
- `python3` (3.8 or newer). The commands `compare` and `states` also need the Python package `Pillow`.
- An Android phone with USB debugging or wireless debugging on, connected to `adb` (check with `adb devices`).
- The app id of the app to test. Example: `com.example.app`. Find it with `adb shell pm list packages | grep name`.

## Install

```sh
git clone https://github.com/spizganed/agentADB.git
cd agentADB
export PATH="$PWD/bin:$PATH"      # add this line to ~/.bashrc to keep it
export PP_PKG=com.example.app     # your app id: required
```

Check it works. Open your app on the phone, then run:

```sh
pp front && echo "app is in front"
pp texts
```

You should see the texts of the screen.

## A first session

This logs in to an app and checks the result. Each line is one command.

```sh
pp open                          # bring the app to the front
pp wait "Sign in" 10             # wait up to 10 s for the login screen
pp tap "Email"                   # focus the field
pp tap "Install" 3               # the third node with that label (a list of rows with one button each)
pp hold "Message"                # long press (about 800 ms): opens a menu or an action
pp tapxy 540 1200                # a position, on the screen pp uses (never a raw adb input: the id of the second display changes)
pp type 'me@example.com'
pp tap "Password"
pp type 'my secret & symbols'
pp go "Sign in" "Welcome"        # tap Sign in, then wait for Welcome
pp texts                         # read what the screen shows now
pp shot                          # take a screenshot; prints the file path
```

The same in one call. An agent saves a turn for each step, and `pp` checks the phone once:

```sh
pp run <<'EOF'
open
wait "Sign in" 10
tap "Email"
type 'me@example.com'
try tap "Not now"        # a failure here does not stop the run
go "Sign in" "Welcome"
expect "Welcome"         # fails at once when the text is not there
texts
EOF
```

`pp run` reads all lines first, so a typo stops it before the first step. It stops at the first step that fails, names the line and prints the screen. `pp run steps.txt` reads a file. `display`, `states` and `motion` do not work inside a run.

## Commands

| Command | What it does |
|---|---|
| `pp front` | Exit code 0 when the app is in front. Prints nothing. |
| `pp run [file]` | Many steps in one call, one per line without `pp`. Extra steps: `expect "text"`, `sleep SECS`, `try <step>`. The exit code is the one of the step that failed. |
| `pp open [--restart] [args]` | Bring the app to the front and wait until it shows (20 s). `--restart` ends it first. The rest goes to `am start` (`--es key value`, `-d uri`). |
| `pp texts [pattern]` | List the visible texts and descriptions, one per line. With a pattern: only those that match, in any case. |
| `pp tap "label" [n]` | Wait for the node (`PP_WAIT`, 5 s) until it stands still, then tap it, the first or the n-th. Exit 2 if none matches: it prints close labels and the screen. |
| `pp tapxy X Y` | Tap a position on the screen that `pp` uses (the second display too). |
| `pp fling up\|down [n]` | n fast flings in one command (default 3). `pp fling up` goes to the top of a list. |
| `pp xy "label" [n]` | Print the centre `x y` of a node. A later `pp tapxy` taps it with no dump in between (a timing test). |
| `pp hold "label" [n]` | Long press a node (about 800 ms). |
| `pp wait "text" [secs]` | Wait until a text that contains this text shows. Default 20 s. Exit 3 on timeout, with the screen. `pp wait --gone "text"` waits until it is gone. |
| `pp go "label" "text" [secs]` | `tap`, then `wait`. The usual way to move between screens. |
| `pp type "text"` | Type into the focused field: through the clipboard with termux-api, else through the keyboard layer (some characters are lost). |
| `pp key NAME` | Send a key: `enter`, `back`, `del`, `paste`, or an Android key code number. |
| `pp swipe x1 y1 x2 y2` | Swipe between two points. Use it to scroll. |
| `pp scroll down\|up` | Scroll most of one screen in the middle of the screen. |
| `pp find "label" [n]` | Scroll down until the label shows (at most n screens, default 8). Then `pp tap` it. |
| `pp shot [file]` | Screenshot. Wakes the screen first. Prints the file path. |
| `pp audit` | List touch targets under 48 dp and controls with no label. |
| `pp compare a.png b.png` | Print the screen regions that differ between two screenshots. |
| `pp locked` | Exit code 0 when the phone is locked. |
| `pp display overlay\|hidden\|locked\|off` | Work on a second display, so the person keeps the phone screen. See below. |
| `pp perf start\|show` | Frame stats of the app since `start`: frames, slow frames, frame times. Also the app's log lines with the tag `Perf`. |
| `pp motion <command>` | Record the screen while a `pp` command runs, and print how the change moved. See below. |
| `pp states [file]` | One image of the screen in light mode, dark mode and 200% text. |
| `pp init` | Add a short `pp` block to `AGENTS.md` and `CLAUDE.md` in the current folder, so an agent knows the tool. |

Exit codes: `0` ok, `2` no matching node, `3` wait timed out, `10` your app is not in front.

### Widgets and tiles: `PP_HOME=1`

A widget lives on the home screen, and a quick settings tile in the shade over it. With `PP_HOME=1`, the front check also passes when the home app (the one that answers the HOME intent) is in front. Every other app still stops `pp`. Use it only for widget and tile work, on the phone screen: a second display has no home screen. Open the shade with `pp swipe` from the top edge.

### `pp audit`: accessibility without images

It reads the UI tree and prints one line for each problem (`small` or `nolabel`, with the size and the position), then a count. A problem is a clickable element smaller than 48 dp, or a control with no text or description (a screen reader cannot name it). Fix the app, run it again, and the list gets shorter.

### `pp display`: a second screen for the agent

After `pp display overlay` or `pp display hidden`, `open`, `texts`, `tap`, `type`, `key`, `swipe` and `shot` act on the second display. The phone screen stays free. `pp display off` goes back.

- `overlay`: Android's own simulated display. No download. A small preview window floats over the phone screen.
- `hidden`: no window. On Android 14 and newer it is the `locked` display below, so it works with the phone locked too; older Android uses scrcpy-server. `open`, `texts`, `tap`, `swipe` and `shot` work. It has no keyboard window, but `pp type` works through `input text` into the focused field (some characters are lost; no clipboard). Tested on Android 17. `pp` checks the SHA-256 of the download; another `PP_SCRCPY_VERSION` needs `PP_SCRCPY_SHA256`.
- A locked phone and no second display: input commands stop with exit code 11 and say to run `pp display hidden`. `pp locked` exits 0 when the phone is locked.
- The hidden display has its own focus and cannot take the top focus (`VIRTUAL_DISPLAY_FLAG_OWN_FOCUS` and `STEAL_TOP_FOCUS_DISABLED`, Android 14 and newer): a `pp open` or `pp tap` there does not close the keyboard of the user on the phone screen.
- `locked`: no window, and it keeps working while the phone is locked. It is a display of a virtual device, with its own power group: the power button sleeps only the phone screen. It makes a companion association for the adb shell once. No keyboard window, as `hidden`. Android 14 and newer. Why and how: `research/LOCKED-DISPLAY.md`.
- The second display stays awake: `locked` holds a wakelock for its own power group (not the phone screen), so a short screen-off timeout (20 s on some Samsung builds) does not sleep it. The idle sleep (`PP_IDLE`) still works. Every `pp` command also wakes a display whose state is OFF, whatever put it to sleep. The lock goes with `pp display off` or when the helper dies.
- OEM overlays: when the top activity of the second display belongs to a known OEM package (Samsung DeX onboarding and the like), `pp open` and the front check press back on that display, up to 3 times. `PP_OVERLAY_PKGS="pkg1 pkg2"` replaces the list (default in `bin/pp`, `OVERLAY_PKGS`). `PP_OVERLAYS=0` turns it off. The default package names are a best guess, not checked on a Samsung phone.
- Each call is tested on Android 16. `pp states` and `pp audit` still use the phone screen.

### `pp states`: light, dark and large text in one image

It changes the dark mode and the font scale of the **whole phone** for about 10 seconds, takes three screenshots and joins them. Both settings come back when it ends, also after an error. Run it only when you are not using the phone.

### `pp perf`: motion as numbers

`pp perf start` resets the frame stats of the app (`dumpsys gfxinfo`). Do the action. `pp perf show` prints the frame count, the slow frames and the frame times. It also prints the app's log lines with the tag `Perf`, so an app can log its own counts (for example how often a list row redraws). `start` also sets the main log buffer to 8 MB (until the next phone start): some phones keep only 20 s of log. A debug build is slower than a release build: compare a build with a build of the same type.

### `pp motion`: is a change smooth?

`pp motion tap "Settings"` records the screen (scrcpy-server, any display) while the command runs, compares each frame with the one before, and prints one line:

- `ms`: how long the change took.
- `biggest`: the share of the change in one frame. 100 % is a flash: no motion at all.
- `pause`: the longest time with no new frame during the change. `hitches` counts the pauses over 34 ms.

`no change` means that the tap hit nothing that moves. A part that loops on the screen (a spinner) counts as a change, so measure without one. Recording costs time of its own: compare rows with each other. It needs `ffmpeg`.

### `pp compare`: did the screen change?

Take a screenshot before and after a change. `pp compare before.png after.png` prints the regions that differ, on a 24 px grid. An agent can then look at the changed region only.

## Use it with an AI agent

Run `pp init` in your project folder. It adds a short block to `AGENTS.md` and `CLAUDE.md` that lists the commands. The agent then knows how to test the app and to prefer `pp texts` over a screenshot.

A good loop for an agent: build, install, `pp run` through the flow (no `sleep`: `tap` and `wait` wait), `pp texts` to check, `pp audit` for accessibility, `pp shot` only when it must see the picture.

## Safety

- Every input command (`tap`, `type`, `key`, `swipe`, `shot`, `audit`, `states`) checks the front app first. This is the whole point of the tool.
- `pp` does not work around that check. If it stops, the person is using the phone: wait.
- `pp states` changes phone-wide settings and restores them. Do not run it while someone uses the phone.
- `pp` never rotates the screen. It also guards auto-rotate: it notes the value at its first command, puts it back after each command, and logs a change to `$PP_OUT/rotation.log` with the command before it. Some phones turn auto-rotate on during a test session; the cause is not known yet. Delete `$PP_OUT/rotation` to take a new value.

## Good to know

- **Typing.** `pp type` uses `termux-clipboard-set` (Termux:API) when it exists. Without it, `pp` falls back to `adb shell input text`, which can drop characters. Tap the text field itself, not its hint text, before `type`: a tap on the hint can leave the field without focus.
- **Floating bubbles.** An Android chat bubble of another app lies over your app and takes a tap at its spot. Move the bubble, or tap by coordinates away from it.
- **Several devices.** Set `ANDROID_SERIAL` to the device you want. `pp` passes it to `adb`.
- **Where files go.** Screenshots and the display state go to `$PP_OUT`. The default is `$TMPDIR/pp-<session>` (the session is `$PP_SESSION`, else `$MTTY_SESSION`), or `$TMPDIR/pp` with no session. So each agent has its own second display.
- **A lost display stops pp.** When the second display of a session is gone, every command exits with code 12. pp never falls back to the phone screen of the user then: run `pp display hidden` again, or `pp display off`. The screen dump on the phone goes to `$PP_PHONE_DIR`, by default `/sdcard/Download/ADB`, not to the root of the shared storage.
- **Speed.** Each `tap`, `texts` and `wait` poll reads the screen from the dump server (`server/PpServe.java`). pp starts it on the phone at the first dump: `app_process` as the shell user, port `PP_SERVE_PORT` (default 9017). It holds one UiAutomation connection, so a dump takes about 50 ms, against about 3 s for a new `uiautomator dump`. A whole pp command takes about 0.5 s. The server stops after 10 min with no request. From a PC, pp adds an `adb forward` to it; on the phone itself it needs none.
- **The dump server holds UiAutomation.** While it runs, another `uiautomator dump` on the phone fails. `PP_SERVE=0` makes pp use `uiautomator dump` again. Every app on the phone can reach the port, so each start makes a secret in `/data/local/tmp/ppserve.secret` (readable by the shell user only): the server answers only requests with its first word, and pp believes only answers with its second. The server ends by itself after 10 min with no request. After a change to `server/PpServe.java`, run `sh server/build.sh` (needs javac and the Android SDK) and commit `server/ppserve.jar`: pp pushes a changed jar at the next start.
- **Labels.** `tap` takes the full text, in any case. When nothing matches after 2 s, it takes the one label that contains your text and says so. With two or more it taps none.
- **Webviews and games.** Nodes with no text and no description cannot be found by label. Use `pp swipe` and `pp tapxy X Y` there.

## Files

```text
bin/pp        the tool: one bash script
bin/adb-ready restarts a hung adb server and finds the Wireless debugging port again
lib/find.py   finds a node in the UI tree by label
lib/ui.py     audit, compare and the screenshot sheet
lib/init.py   writes the pp block into AGENTS.md and CLAUDE.md
lib/hidden.js the hidden display through scrcpy-server (Android 13 and older)
lib/locked/   the locked display: LockedDisplay.java and its dex
```

The script is about 310 lines. Read it before you run it.

## Related

- [skills](https://github.com/spizganed/skills): the `audit-ui` skill uses `pp audit` for its cheap checks.

## For the mtty app: `mtty/`

`pt` types into the terminals and agents of the [mtty](https://github.com/spizganed/mtty) app through its daemon, `px` runs a command in its Linux system, and `mtty/tests` holds the protocol tests of mttyd. Put `mtty/bin` on PATH next to `bin`. See [mtty/README.md](mtty/README.md).

## License

MIT. See [LICENSE](LICENSE).
