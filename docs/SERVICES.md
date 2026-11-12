# Services

MeowTTY starts and stops background programs in its Linux system. The list is a file, so an agent can change it too.
The app has no shell step and no agent step for this.

The screen is for the services of the person who uses the app. A service of one person's setup is not part of the app:
it lives in `~/.config/meowtty/services.toml`, and a public build carries no entry and no program for it.

## The screen

Settings, "Servers, services and scripts" (the screen title is "Servers and services"). One card for each entry: a state dot (green running, grey stopped, red failed), the name, the state line and a switch. The foot of the card has **Open** (with a port), **Logs** and a menu. A line on top says how many run.
A card with a port has an **Open** button that opens `http://127.0.0.1:<port>/`.
The menu of a row has **Rename**, **Edit**, **Logs** and **Remove**.

**Add** offers four presets: Syncthing, Tailscale, Run a script, Custom. Syncthing and Tailscale open their setup page (install, sign in, device ID); their rows are in the list once installed, and the row menu has **Set up** and **Logs**. Websites and game servers are examples in the screen text, not presets: an agent sets them up and adds the entry. SSH now comes from Tailscale SSH (Servers, Tailscale, Set up). A preset fills the form; nothing starts
before you save it.

The form has: name, command, working folder, port, "Start with the app", "Start again when it stops" and the
environment (one `NAME=value` on each line).

The app shows one notification while services run: "N services running". A tap opens this screen. A wake lock keeps
the CPU on while a service runs.

## The file

`~/.config/meowtty/services.toml` inside the Linux system.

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

Rules:

- The app watches the file. A change shows on the screen at once, with no restart.
- The app writes only the lines that change. Comments and keys that it does not know stay.
- An entry with no `command`, a bad port or a bad environment line shows an error on its row. The other entries run.
- The file holds no secrets. A service reads its secrets from its own files.
- `port` is optional. It only adds the Open button; the command must listen on that port itself.
- A command that contains `0.0.0.0` gets a warning: it listens on every address. Use `127.0.0.1`.

The app starts the entries with `autostart = true` when it opens. A service with `restart = true` starts again
2 seconds after a crash. Each quick crash doubles the wait. Five quick crashes in a row stop it. A service that the user switches off stays off.

How a service starts and stops:
- Start, stop and restart of one service run one after the other (one queue for each service). A quick off and on cannot start a second copy.
- The app finds every process of a service by `MEOWTTY_SVC=<id>` in its environment (`Userland.servicePids`). Stop sends SIGKILL to all of them and waits up to 5 s until none is left.
  Was: stop killed only proot; the program inside it lived on as an orphan, and each restart added a copy. Is: the program goes too.
- Start first ends any copy that still runs, also one of an earlier app process.
- Syncthing and Tailscale are features of the app, not entries of `services.toml`. They use the same start and stop (ids `syncthing` and `tailscale`, see `features()` in `Services.kt`), and the Servers screen lists them. Was: their own Settings pages. Is: a row in Servers; the old setup page opens from the row menu (Set up). `meowtty-svc` still knows them.
  "Start with the app" is a choice of the app (`sync`, `ts`). An entry in `services.toml` that runs one of them (an older app, or the user's own) leaves the file at the next start; its autostart carries over.
- Syncthing reaches the tailnet through the Tailscale proxy (`ALL_PROXY`), with a direct fallback; the local network stays direct. tailscaled runs with `--no-logs-no-support`: no log upload to Tailscale; the local log shows on the page. A watchdog in its command starts it again when `tailscale status` gives no answer (`docs/PROOT-NETLINK.md`).

## The CLI

`meowtty-svc` runs in the same Linux system and asks the app through meowttyd.

```sh
meowtty-svc list                 # id, state, name
meowtty-svc list --json          # the same as JSON
meowtty-svc status report        # one service
meowtty-svc start report
meowtty-svc stop report
meowtty-svc restart report
meowtty-svc logs report 50      # the last 50 lines (200 by default)
```

Exit code 0 on success, 1 when the app says no, 3 when meowttyd does not answer.

The CLI waits until the service started or stopped, then prints the real state. It starts and stops a service now. It does not change the file: an agent that wants a lasting change edits
`services.toml`.

## Logs

Each service writes to `~/.config/meowtty/logs/<id>.log`. The app keeps the last part of the file: it cuts it to
the last 1000 lines when it grows past 512 KB. The Logs page shows the last 200 lines.

## Ports of the two builds

The Dev app and the release app have their own Linux systems, so the same port number is free in both.

## Limits

- A service runs only while the MeowTTY app process lives. Quit stops every service.
- The app reads the screen of a service only through its log file. A program that writes nothing has an empty log.

## Scripts widget and start at boot

- **Scripts widget** ("Scripts" in the widget list of the home screen): one row for each plain file in `~/.shortcuts` of the Linux
  system in use (the folder of Termux:Widget). A tap runs `bash ~/.shortcuts/<name>` in the background. A notification says "NAME finished"
  or "NAME failed (exit N)", with the last output line. The list refreshes when the widget updates.
  Hidden files and names with a quote or a slash do not run. The widget needs Android 12 or later.
- **Start at phone boot** (Servers and services, the switch at the top): `BootReceiver` starts the app service after a restart of the phone.
  The services with "Start with the app" then come up. It is off by default.
- Not tested on a real boot (Android refuses `BOOT_COMPLETED` from `adb`) and not tested on a home screen: the Dev app has the code, the switch works.
