# PTY host: sessions without tmux

The plan to replace the tmux server with our own process, after the idea of Rex (Superlogical, 2026): the host owns the terminals and sends their bytes; each client parses them with libghostty and keeps its own view.

## Why

meowttyd puts every session in tmux. The app attaches through `node-pty` running `tmux attach`. meowttyd makes about 90 tmux calls (`send-keys`, `capture-pane`, `display-message`).
tmux parses all output with its own terminal code and draws it again for our client. That gives these problems:
- a drag scrolls too far (tmux copy mode, not our scrollback);
- one tmux window has one size: a bubble resizes the session of the main app;
- the output is parsed twice, and tmux changes some escape codes.

## Parts

- `tools/ptyhost/host.c`: the host, the binary `meowtty-ptyhost` (`tools/ptyhost/build.sh`, arm64, glibc 2.28 or newer, into `meowttyd/prebuilt`). One process for each socket (`~/.config/meowtty/ptyhost.sock`). It owns the PTYs, parses each session with libghostty-vt (the parser of the app, 5000 history lines) and sends the output to each attached client, in batches of at most 4 ms.
- `meowttyd/ptyhost-client.mjs`: the meowttyd side and the frame code. `ensureHost` connects, or starts the host as a detached process (a new session leader) and connects. An older host with no session is asked to `quit` and replaced.
- Protocol: frames of `[type][length][payload]` on the Unix socket. `J` is a JSON request or answer (`rid` matches them). `D` is terminal bytes of one session. Ops: `hello`, `spawn`, `list`, `attach`, `detach`, `resize`, `screen`, `commands`, `kill`, `forget`, `quit`. Events to every client: `exit`, `status` (OSC 7501), `progress` (OSC 9;4), `notify` (OSC 9, 99, 777).
- `attach` sends a snapshot first (history, screen, modes and cursor as escape codes, no palette: the app keeps its theme), then the live bytes.
- `screen {from, to, joined, styled}`: lines as `capture-pane` counts them (0 is the top row of the screen, negative is history), wrapped lines joined (`-J`), SGR codes (`-e`). With the cursor, size, history rows, alternate screen and title.
- `commands`: the OSC 133 marks (C starts the output, D;exit ends it) as tracked rows, so they stay right while the history scrolls. meowttyd pairs them with the command log of the shell for `meowtty-screen last` and `commands`.

Was: a Node host with `@xterm/headless` (63 MB at start, 144 MB for 5 full sessions). Is: C with libghostty-vt: one parser for the app and the host, and much less memory.

## Persistence (phase 1, done)

- The host lives on when meowttyd stops, crashes or updates. Seen in the Dev app on fastroot (2026-11-12): meowttyd was killed and started again; the host (parent pid 1) kept its session running; a new client got the kept output.
- A host on a socket that answers stays; a second host exits. A dead socket (a killed host) is removed.
- An update of the host: meowttyd keeps an older host while sessions run in it, and asks it to `quit` only when it is empty. A newer host than meowttyd is an error.
- Limit: Android ends the host when it ends the whole app (Force stop, low memory). The tmux server has the same limit.

## Shell sessions in the host (phase 2a, done)

- The switch: none since phase 3. Was: the file `ptyhost-shells` turned the host on. Is: the host is the default; the file `~/.config/meowtty/ptyhost-off` keeps new sessions in tmux.
- `sessions()` lists the host sessions with the tmux ones (`hosted: true`). `attach` gives each view its own host connection: the kept output, then the live bytes. Input, `resize`, `kill` and `send` go to the host. No tmux key (`LATEST_KEY`) goes to a host session.
- The app scrolls its own history: a shell has no mouse mode, so there is no tmux copy mode.
- Seen in the Dev app (2026-11-12): typed input, a meowttyd restart, reattach with the old output, the app screen, Close.

## Agents in the host (phase 3, done)

- `tmux()` in `server.js` sends each call for a host session to `hostTmux()`: `capture-pane` (`-S`, `-E`, `-J`, `-e`) becomes `screen`, `send-keys` becomes bytes (`keyBytes`), `display` formats come from `list` and `screen`, `kill-session` is `kill`, `respawn-window -k` is `spawn` with `replace`. Copy mode and `select-window` do nothing. So the busy check, prompts, login cards and answers need no change.
- `spawn` takes `name` (the harness: the window name of tmux); `list` gives it with the title. `replace: true` starts a new program in a live session: the terminal, its views and its size stay (switch between chat only and the terminal).
- One program for each host session. A resumed chat gets its own session (a number after the name), not a window in the session of its project. A switch to another agent in the same session is refused.
- A paste to an agent is a bracketed paste (all agents turn the mode on); a shell gets the text and a Return.
- The sign-in helpers (OpenCode auth, Antigravity usage) stay in tmux.

## Next phases

2b. Done (2026-11-12): the C host, screen reads, command marks, `MEOWTTY_SESSION` for `meowtty-screen`, a size for each view, the slider follows the history of the view.
3. Done (2026-11-12): agents in the host (section above). Left: the user check on the real screen.
4. Done (2026-11-12): busy comes from the OSC 7501 state (`working`); a session with no state uses the screen check. A notification of an agent other than Claude Code is an alert.
