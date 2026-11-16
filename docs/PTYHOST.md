# PTY host

The PTY host (`meowtty-ptyhost`) is a small C program that owns the terminals of the sessions, apart from meowttyd. It replaces tmux as the default for new sessions.
This file explains why it exists, how it works and what it keeps. It is for developers who change meowttyd or the terminal. The idea comes from Rex (Superlogical, 2026): the host owns the terminals and sends their bytes, and each client parses them with libghostty and keeps its own view.

## Why

With tmux, meowttyd put every session in tmux. The app attached through `node-pty` running `tmux attach`, and meowttyd made about 90 tmux calls (`send-keys`, `capture-pane`, `display-message`). That caused these problems:
- A drag scrolled too far, because tmux copy mode scrolls, not the scrollback of the app.
- One tmux window has one size, so a bubble resized the session of the main app.
- tmux parsed all output with its own terminal code and drew it again for the client. The output was parsed twice, and tmux changed some escape codes.

The host sends raw bytes, and each view has its own size and its own history.

## Default and fallback

A new session runs in the host. The file `~/.config/meowtty/ptyhost-off` keeps new sessions in tmux (`hostNew()` in `server.js`).
The sign-in helpers (OpenCode auth, Antigravity usage) always stay in tmux.

Was: a Node host with `@xterm/headless` (63 MB at start, 144 MB for 5 full sessions). Is: C with libghostty-vt, with one parser for the app and the host and much less memory (the binary is about 2 MB).

## Parts

- `tools/ptyhost/host.c` is the host. `tools/ptyhost/build.sh` builds `meowtty-ptyhost` (arm64, glibc 2.28 or newer) into `meowttyd/prebuilt`. See `bash tools/ptyhost/build.sh` (needs `tools/libghostty/build.sh host` once).
  One process runs for each socket (`~/.config/meowtty/ptyhost.sock`). It owns the PTYs, parses each session with libghostty-vt (5000 history lines) and sends the output to each attached client in batches of at most 4 ms.
- `meowttyd/ptyhost-client.mjs` is the meowttyd side and the frame code. `ensureHost` connects, or starts the host as a detached process (a new session leader) and connects. An older host with no session is asked to `quit` and replaced.

### The protocol

Frames are `[type][length][payload]` on the Unix socket. `J` is a JSON request or answer (`rid` matches them). `D` is the terminal bytes of one session.

| Op | What it does |
| --- | --- |
| `hello`, `list`, `quit` | Version and pid; the live sessions; end the host. |
| `spawn` | Starts a program. `name` is the harness (the tmux window name). `replace: true` starts a new program in a live session: the terminal, its views and its size stay. |
| `attach`, `detach`, `resize` | Views. `attach` sends a snapshot first (history, screen, modes and cursor as escape codes, no palette: the app keeps its theme), then the live bytes. Each view has its own size. |
| `screen` | `{from, to, joined, styled}`: lines as `capture-pane` counts them (0 is the top row of the screen, negative is history), wrapped lines joined (`-J`), SGR codes (`-e`). It also gives the cursor, size, history rows, alternate screen and title. |
| `commands` | The OSC 133 marks (C starts the output, D;exit ends it) as tracked rows, so they stay right while the history scrolls. meowttyd pairs them with the command log of the shell for `meowtty-screen last` and `commands`. |
| `kill`, `forget` | End a session; drop an ended one. |

Events to every client: `exit`, `status` (OSC 7501), `progress` (OSC 9;4) and `notify` (OSC 9, 99, 777).

## How meowttyd uses it

- `tmux()` in `server.js` sends each call for a host session to `hostTmux()`. `capture-pane` (`-S`, `-E`, `-J`, `-e`) becomes `screen`, `send-keys` becomes bytes (`keyBytes`), `display` formats come from `list` and `screen`, `kill-session` is `kill`, and `respawn-window -k` is `spawn` with `replace`. Copy mode and `select-window` do nothing. So the busy check, prompts, login cards and answers need no change.
- `sessions()` lists the host sessions with the tmux ones (`hosted: true`). `attach` gives each view its own host connection. Input, `resize`, `kill` and `send` go to the host. No tmux key (`LATEST_KEY`) goes to a host session.
- The app scrolls its own history. A shell has no mouse mode, so there is no tmux copy mode.
- One program runs in each host session. A resumed chat gets its own session (a number after the name), not a window in the session of its project. A switch to another agent in the same session is refused.
- A paste to an agent is a bracketed paste (all agents turn the mode on). A shell gets the text and a Return.
- Busy comes from the OSC 7501 state (`working`). A session with no state uses the screen check. A notification (OSC 9, 99, 777) of an agent other than Claude Code is an alert (Claude Code has its `Stop` hook).
- `MEOWTTY_SESSION` in the environment of a host session lets `meowtty-screen` find its session.

## What it keeps

- The host lives on when meowttyd stops, crashes or updates. Seen in the Dev app on fastroot: meowttyd was killed and started again, the host kept its session running, and a new client got the kept output.
- A host on a socket that answers stays, and a second host exits. A dead socket (a killed host) is removed.
- An update of the host: meowttyd keeps an older host while sessions run in it, and asks it to `quit` only when it is empty. A newer host than meowttyd is an error.
- Limit: Android ends the host when it ends the whole app (Force stop, low memory). The tmux server has the same limit.

## Status

Seen in the Dev app: typed input, a meowttyd restart, reattach with the old output, the app screen, Close, and 5 agents over `pt`. `setup/pack-meowttyd.sh` copies the host binary into the app. Open: the user check on the real screen.
