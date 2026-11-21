# Services

Background services: programs that MeowTTY starts and stops in its Linux system. The list is a file, so an agent can change it too. A service of one person's setup is not part of the app: it lives in `~/.config/meowtty/services.toml`, and a public build carries no entry for it.

Quick start: add an entry to `services.toml`, then run `meowtty-svc status <id>`. The app picks it up at once.

## The screen

Settings, "Servers" (title "Servers and services"). A header line says how many run. One row for each entry: an icon (a server with a port, a script without), the name, the state line (state, `127.0.0.1:<port>`, "Starts with the app"), and a switch. A tap opens the menu: **Open in Browser** (with a port), **Logs**, **Rename…**, **Edit…**, **Start with the App** (a check when on) and **Remove…**. Syncthing and Tailscale have **Set Up…** in place of Rename, Edit and Remove.

**Add** offers five presets: Syncthing, Tailscale, Hermes gateway (`hermes gateway run`), Run a script and Custom. Syncthing and Tailscale open their setup page (install, sign in, device ID); once installed, their rows are in the list. Websites and game servers are examples in the screen text, not presets: an agent adds the entry. SSH comes from Tailscale SSH (Servers, Tailscale, Set up). A preset fills the form; nothing starts before you save.

The form: name, command, working folder, port, "Start with the app", "Start again when it stops", and environment (one `NAME=value` per line).
One notification shows while services run: "N services running". A tap opens this screen. A wake lock keeps the CPU on.

## The file

```toml
[service.report]
label = "Report page"
command = "node /root/projects/report/serve.mjs"
cwd = "/root"
port = 48766
autostart = true
restart = true
env = { REPORT_PORT = "48766" }
```

- The app watches the file: a change shows at once, with no restart. It writes only the lines that change; comments and unknown keys stay.
- An entry with no `command`, a bad port or a bad environment line shows an error on its row. The other entries run.
- The file holds no secrets. A service reads secrets from its own files.
- `port` is optional. It only adds the Open button; the command must listen on that port itself.
- A command with `0.0.0.0` gets a warning: use `127.0.0.1`.

The app starts entries with `autostart = true` when it opens. With `restart = true` a crashed service starts again after 2 s. Each quick crash (a run under 10 s) doubles the wait, up to 16 s. Five quick crashes in a row stop it. A service the user switches off stays off.

How a service starts and stops:
- Start, stop and restart of one service run one after the other (one queue for each), so a quick off and on cannot start a second copy.
- The app finds every process of a service by `MEOWTTY_SVC=<id>` in its environment (`servicePids` in `Userland.kt`). Stop sends SIGKILL to all and waits up to 5 s. Start first ends any copy that still runs, also one of an earlier app process, so a restart never leaves an orphan copy.
- Syncthing and Tailscale are app features, not entries of `services.toml`. They use the same start and stop (ids `syncthing`, `tailscale`, `features()` in `Services.kt`), and the Servers screen lists them. "Start with the app" is an app choice (`sync`, `ts`). An entry in `services.toml` that runs one of them leaves the file at the next start; its autostart carries over.
- Syncthing reaches the tailnet through the Tailscale proxy (`ALL_PROXY`), with a direct fallback; the local network stays direct. tailscaled runs with `--no-logs-no-support`. A watchdog in its command restarts it when `tailscale status` gives no answer (`docs/PROOT-NETLINK.md`).

## The CLI

`meowtty-svc` runs in the Linux system and asks the app through meowttyd: `list [--json]`, `status <id>`, `start <id>`, `stop <id>`, `restart <id>`, `logs <id> [lines]` (200 by default).
Exit code 0 on success, 1 when the app says no, 3 when meowttyd does not answer. It waits until the service started or stopped, then prints the real state. It does not change the file: an agent that wants a lasting change edits `services.toml`.

## Logs

Each service writes to `~/.config/meowtty/logs/<id>.log`. The app cuts it to the last 1000 lines when it grows past 512 KB. The Logs page shows the last 200 lines. A program that writes nothing has an empty log.

## Limits

- A service runs only while the MeowTTY app process lives. Quit stops every service.
- The Dev and release apps have their own Linux systems, so the same port is free in both. Desktop ports: `docs/DESKTOP.md`.

## Scripts widget

"Scripts" in the widget list of the home screen (Android 12 or later): one row for each plain file in `~/.shortcuts` of the Linux system in use. A tap runs `bash ~/.shortcuts/<name>` in the background; a notification says "NAME finished" or "NAME failed (exit N)" with the last output line. Hidden files and names with a quote or a slash do not run.
There is no "Start at phone boot" switch: a boot receiver is a suspect for the Play Protect warning.
