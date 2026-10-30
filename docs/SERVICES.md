# Services

MeowTTY starts and stops background programs in its Linux system. The list is a file, so an agent can change it too.
The app has no shell step and no agent step for this.

The screen is for the services of the person who uses the app. A service of one person's setup is not part of the app:
it lives in `~/.config/meowtty/services.toml`, and a public build carries no entry and no program for it.

## The screen

Settings, Services. One row for each entry: the name, a dot (green running, grey stopped, red failed) and a switch.
A row with a port has an **Open** button that opens `http://127.0.0.1:<port>/`.
The menu of a row has **Rename**, **Edit**, **Logs** and **Remove**.

**Add** offers five presets: Syncthing, QuickBuds dashboard, SSH server, Run a script, Custom. A preset fills the form; nothing starts
before you save it.

The form has: name, command, working folder, port, "Start with the app", "Start again when it stops" and the
environment (one `NAME=value` on each line).

The app shows one notification while services run: "N services running". A tap opens this screen. A wake lock keeps
the CPU on while a service runs.

## The file

`~/.config/meowtty/services.toml` inside the Debian userland.

```toml
[service.dashboard]
label = "QuickBuds dashboard"
command = "node /opt/meowtty/agentd/dashboard/dashboard.mjs"
cwd = "/root"
port = 48766
autostart = true
restart = true
env = { QB_DASH_PORT = "48766" }
```

Rules:

- The app watches the file. A change shows on the screen at once, with no restart.
- The app writes only the lines that change. Comments and keys that it does not know stay.
- An entry with no `command`, a bad port or a bad environment line shows an error on its row. The other entries run.
- The file holds no secrets. A service reads its secrets from its own files.
- `port` is optional. It only adds the Open button; the command must listen on that port itself.
- A command that contains `0.0.0.0` gets a warning: it listens on every address. Use `127.0.0.1`.

The app starts the entries with `autostart = true` when it opens. A service with `restart = true` starts again
2 seconds after it stops. A service that the user switches off stays off.

## The CLI

`meowtty-svc` runs in the same Linux system and asks the app through agentd.

```sh
meowtty-svc list                 # id, state, name
meowtty-svc list --json          # the same as JSON
meowtty-svc status dashboard     # one service
meowtty-svc start dashboard
meowtty-svc stop dashboard
meowtty-svc restart dashboard
meowtty-svc logs dashboard 50    # the last 50 lines (200 by default)
```

Exit code 0 on success, 1 when the app says no, 3 when agentd does not answer.

The CLI starts and stops a service now. It does not change the file: an agent that wants a lasting change edits
`services.toml`.

## Logs

Each service writes to `~/.config/meowtty/logs/<id>.log`. The app keeps the last part of the file: it cuts it to
the last 1000 lines when it grows past 512 KB. The Logs page shows the last 200 lines.

## Ports of the two builds

The Dev app and the release app have their own Linux systems, so the same port number is free in both.

## Limits

- A service runs only while the MeowTTY app process lives. Quit stops every service.
- The app reads the screen of a service only through its log file. A program that writes nothing has an empty log.

## The QuickBuds dashboard

The app carries the dashboard (`/opt/meowtty/agentd/dashboard`, unpacked with agentd). The preset needs no install and no
copy. One manual step: put the Cloudflare read-only D1 token in `~/.config/cloudflare/d1-token` of the Linux system.
The last data stays in `~/.config/meowtty/dashboard-data.json`; the Update button reads the database again.
