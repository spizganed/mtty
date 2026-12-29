# PTY host

The PTY host (`mtty-ptyhost`) is a small C program that owns the terminals of the sessions, apart from mttyd. Every session runs in it: mtty does not use tmux.
For developers who change mttyd or the terminal. The idea comes from Rex (Superlogical, 2026): the host owns the terminals and sends their bytes, and each client parses them with libghostty and keeps its own view.

## Why

The host sends raw bytes, and each view has its own size and history. So a drag scrolls the app scrollback, a bubble never resizes the session of the main app, and no program parses and redraws the output between the agent and the app.
The host is C with libghostty-vt: the app and the host use one parser, and it needs little memory (the binary is about 2 MB; a Node host with `@xterm/headless` took 63 MB at start).

## Parts

- `tools/ptyhost/host.c` is the host. `tools/ptyhost/build.sh` builds `mtty-ptyhost` (arm64, glibc 2.28 or newer) into `mttyd/prebuilt` (needs `tools/libghostty/build.sh host` once). It also writes the hash of `host.c` next to the binary: `setup/pack-mttyd.sh` stops when `host.c` changed after the build. `tools/ptyhost/test.py` tests the binary on a socket of its own.
  One process runs for each socket (`~/.config/mtty/ptyhost.sock`). It owns the PTYs, parses each session with libghostty-vt (5000 history lines) and sends the output to each attached client in batches of at most 4 ms.
- `mttyd-go/ptyhost.go` is the mttyd side and the frame code (`hostConn`, `readHostFrame`, `hostFrame`). `connectHost` connects, or starts the host detached (a new session leader, `setsid`). An older host with no session is asked to `quit` and replaced; a newer host than mttyd is an error. The host binary is `$MTTY_PTYHOST`, else `mtty-ptyhost` beside mttyd or in the mttyd folder (`hostBinary`).

### The protocol

Frames are `[type][length][payload]` on the Unix socket. `J` is a JSON request or answer (`rid` matches them). `D` is the terminal bytes of one session.

| Op | What it does |
| --- | --- |
| `hello`, `list`, `quit` | Version and pid; the live sessions; end the host. |
| `spawn` | Starts a program. `name` is the harness (the window name). `replace: true` starts a new program in a live session: the terminal, its views and its size stay. |
| `attach`, `detach`, `resize` | Views. `attach` sends a snapshot first (history, screen, modes and cursor as escape codes, no palette: the app keeps its theme), then the live bytes. Each view has its own size. |
| `screen` | `{from, to, joined, styled}`: lines as `capture-pane` counts them (0 is the top row of the screen, negative is history), wrapped lines joined (`-J`), SGR codes (`-e`). It also gives the cursor, size, history rows, alternate screen and title. |
| `commands` | The OSC 133 marks (C starts the output, D;exit ends it) as tracked rows, so they stay right while the history scrolls. mttyd pairs them with the command log of the shell for `mtty-screen last` and `commands`. |
| `kill`, `forget` | End a session; drop an ended one. |

Events: `exit` to the views of the session; `status` (OSC 7501), `progress` (OSC 9;4) and `notify` (OSC 9, 99, 777) to every client; `error` with an `id` (`error`, `dropped`: the bytes) to the client whose input was dropped.

Input that a program does not read waits in a queue of 4 MB for each session. When it is full, the host drops the rest of the frame and sends the `error` event. The connection never waits for one session: mttyd sends the text, `kill` and `list` of all sessions over one connection. A message to an agent then fails in the app (`writeWhole`); keys typed in the terminal are lost.

## How mttyd uses it

- `lookAtHost` asks the host for `list` each second and ends the sessions whose program is gone; an ended one is dropped with `forget`. `attachHosted` gives each view its own host connection (`openView`). Input (binary frames), `resize`, `kill` and `send` go to the host.
- `screen` and `capture` use the host op `screen` (`ptyhost.go`: `Screen`, `hostScreenText`; `shells.go`: `shellCommands`). A switch of the program in a live session is a `spawn` with `replace`.
- The app scrolls its own history. A shell has no mouse mode. The messages `scrollbar` and `scroll-to` get an answer with no mode and no position; `scroll-end` makes the view take the session size again.
- One program runs in each host session. A resumed chat gets its own session (a number after the name), not a window in the session of its project. A switch to another agent in the same session is refused.
- A paste to an agent is a bracketed paste (all agents turn the mode on). A shell gets the text and a Return.
- Busy comes from the OSC 7501 state (`working`); a session with no state is idle. mttyd reads the `status` event of the host (`hostEvent`) and the done alert comes from the `Stop` hook of Claude Code or the turn count of a chat-only stream (`runStatusWatcher`, `streamEnded`).
- `MTTY_SESSION` in the environment of a host session lets `mtty-screen` find its session.

## What it keeps

- The host lives on when mttyd stops, crashes or updates; a new client gets the kept output.
- A host on a socket that answers stays, and a second host exits. A dead socket (a killed host) is removed.
- An update of the host: mttyd keeps an older host while sessions run in it, and asks it to `quit` only when it is empty. A newer host than mttyd is an error.
- Limit: Android ends the host when it ends the whole app (Force stop, low memory). 
