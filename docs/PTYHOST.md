# PTY host: sessions without tmux

The plan to replace the tmux server with our own process, after the idea of Rex (Superlogical, 2026): the host owns the terminals and sends their bytes; each client parses them with libghostty and keeps its own view.

## Why

agentd puts every session in tmux. The app attaches through `node-pty` running `tmux attach`. agentd makes about 90 tmux calls (`send-keys`, `capture-pane`, `display-message`).
tmux parses all output with its own terminal code and draws it again for our client. That gives these problems:
- a drag scrolls too far (tmux copy mode, not our scrollback);
- one tmux window has one size: a bubble resizes the session of the main app;
- the output is parsed twice, and tmux changes some escape codes.

## Parts

- `agentd/ptyhost.mjs`: the host. One process for each socket (`~/.config/meowtty/ptyhost.sock`). It owns the PTYs (`node-pty`), keeps the newest 2 MB of output of each session, and sends the output to each attached client.
- `agentd/ptyhost-client.mjs`: the agentd side. `ensureHost` connects, or starts the host as a detached process (a new session leader) and connects.
- Protocol: frames of `[type][length][payload]` on the Unix socket. `J` is a JSON request or answer (`rid` matches them). `D` is terminal bytes of one session. Ops: `hello`, `spawn`, `list`, `attach`, `detach`, `resize`, `kill`, `forget`, `quit`; event `exit`.

## Persistence (phase 1, done)

- The host lives on when agentd stops, crashes or updates. Seen in the Dev app on fastroot (2026-11-12): agentd was killed and started again; the host (parent pid 1) kept its session running; a new client got the kept output.
- A host on a socket that answers stays; a second host exits. A dead socket (a killed host) is removed.
- An update of the host: agentd keeps an older host while sessions run in it, and asks it to `quit` only when it is empty. A newer host than agentd is an error.
- Limit: Android ends the host when it ends the whole app (Force stop, low memory). The tmux server has the same limit.

## Next phases

2. agentd starts shell sessions in the host, behind a switch. The app attaches to the host, not to `tmux attach`. On attach the host sends a screen snapshot (libghostty in the host, glibc build), not the raw tail. Each client keeps its own size and scroll place.
3. `meowtty-screen`, the busy check and `send` read the host screen, not `capture-pane`. Agents move to the host. Agents that use tmux on their own keep it.
4. agentd reads OSC 7501 (the Program Status Protocol of Rex): an agent that sends it gives exact idle, working, waiting, done and failed states. The screen check stays as the fallback.
