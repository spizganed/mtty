# Services

Background services: programs that mtty starts and stops in its Linux system. The list is a file, so an agent can change it too. A service of one person's setup is not part of the app: it lives in `~/.config/mtty/services.toml`, and a public build carries no entry for it.

Quick start: add an entry to `services.toml`, then run `mtty-svc status <id>`. The app picks it up at once.

## The screen

Settings, Servers and remote access, Servers, or the Servers shortcut of the menu drawer (title "Servers"). A header line says how many run. One row for each entry: its mark (the tunnel, a server with a port, a script) with a dot for its state (green runs, accent starts, red failed), the name, one line (the uptime, the port and the chat that started it; a problem in red; or "Off"), and a switch. Tailscale shows as "Tunnel": its id stays `tailscale`.

A tap opens the page of the service (`ServiceDetail` in `ServicesScreen.kt`):
- the state card: the state and the uptime (`Services.since`), Start or Stop and Restart, and Open in Browser for a service with a port that runs;
- the newest 8 log lines, live, and **Full Log** (the last 200 lines, newest at the end; Copy, and Share with keys and tokens removed);
- Tailscale: sign-in, name, address and SSH (`TailscaleSettings(embedded = true)`);
- the settings: address, command, folder, "Start with the app", "Start again when it stops", **Edit**, and **Remove Service** (not for Tailscale).

**Add** offers five presets: Tunnel (Tailscale), Web server (`python3 -m http.server 8080`), Hermes gateway (`hermes gateway run`), Run a script and Custom. Tailscale opens its setup page (install); once installed, it is a row of the list.

The form: name, command, working folder, port, "Start with the app", "Start again when it stops", and environment (one `NAME=value` per line). Save says why it cannot save: no command, a port outside 1024 to 65535, a port that another service uses, or an environment line that is not `NAME=value` with a plain name (letters, digits, `_`).
Wi-Fi only (`SyncNetwork.kt`): mtty sync runs only on a network that is not metered, unless "Use mobile data" is on (its page; pref `sync_mobile_data`, off by default). On a metered network the app stops it and its page says "Waits for Wi-Fi"; on Wi-Fi it starts it again. A start on a metered network waits the same way. Not tested on mobile data yet.
Each service gets `PYTHONUNBUFFERED=1`, so a Python service writes its log lines at once.
One notification shows while services run: "N services running". A tap opens this screen. A wake lock keeps the CPU on while a service runs or an agent works.

## In a chat

- A step of an agent that starts, stops or restarts a service is a row of its own ("Restarted report"; `serviceStep` in `ToolWords.kt`). The newest such step of each service has buttons under it: Open, Log, and Stop or Start (`ServiceStepActions`).
- The Servers button of the chat bar lists the ports that the chat names. A server that is no service has **Keep It Running**: it sends the agent the request to make a service of it (`keepRequest`).
- `mtty-svc` sends `$MTTY_SESSION`: the row and the page of the service name the chat that started it (`Services.startedBy`, in memory only).
- A service that failed for good posts an alert. "Ask an agent to fix it" (also on its page) opens Home with the request in the message box (`fixRequest`); the user sends it.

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
- The app finds every process of a service by `MTTY_SVC=<id>` in its environment (`servicePids` in `Userland.kt`). Stop sends SIGTERM to all, then SIGKILL after 1.5 s. Start first ends any copy that still runs, also one of an earlier app process, so a restart never leaves an orphan copy.
- Tailscale is an app feature, not an entry of `services.toml`. It uses the same start and stop (id `tailscale`, `features()` in `Services.kt`), and the Servers screen lists them. "Start with the app" is an app choice (`ts`). An entry in `services.toml` that runs it leaves the file at the next start; its autostart carries over.
- tailscaled runs with `--no-logs-no-support`. A watchdog in its command asks `tailscale status` every 5 min and restarts it after 2 calls with no answer.

## The CLI

`mtty-svc` runs in the Linux system and asks the app through mttyd: `list [--json]`, `status <id>`, `start <id>`, `stop <id>`, `restart <id>`, `logs <id> [lines]` (200 by default).
Exit code 0 on success, 1 when the app says no, 3 when mttyd does not answer. It waits until the service started or stopped, then prints the real state. It does not change the file: an agent that wants a lasting change edits `services.toml`.

## systemctl

`systemctl` and `journalctl` in the Linux system are mtty commands (`mttyd-rs/src/cli/systemctl.rs`; `docs/ARCHITECTURE.md`, "systemctl with no systemd"). `systemctl start <unit>` adds the unit as a service with the id of the unit name (`postgresql@18-main` gives `postgresql-18-main`) and starts it. `enable` sets `autostart = true`; `--now` also starts it. `journalctl -u <unit> [-n N] [-f]` shows its log.

## Sound

The module Sound (Settings, Advanced, Developer tools, or `mtty-module install sound`) lets programs outside the desktop play sound. The script `mttyd/modules/sound.sh` installs PulseAudio and adds `[service.sound]` to `services.toml`.
- Programs reach it through `/etc/pulse/client.conf.d/mtty.conf` (the Unix socket `/tmp/mtty-pulse`, no login: other Android apps cannot open it). A program that uses ALSA only is not covered.
- PulseAudio (`/etc/pulse/mtty.pa`) writes raw PCM into the FIFO `/tmp/mtty-sound`. While the service runs, the app plays that FIFO (`PipeAudio.kt`, started in `App.kt`). An idle sink stops after 1 s, and the audio track of the app stops too.
- It is a service because libpulse does not start PulseAudio by itself for root.
- The desktop has its own PulseAudio (`docs/DESKTOP.md`, "Sound"); the two do not share a socket or a FIFO.

## Logs

Each service writes to `~/.config/mtty/logs/<id>.log`. Past 512 KB the app moves it to `<id>.log.1` and starts a new one. The Logs page shows the last 200 lines. A program that writes nothing has an empty log.

## Limits

- A service runs only while the mtty app process lives. Quit stops every service.
- The Dev and release apps have their own Linux systems, so the same port is free in both. Desktop ports: `docs/DESKTOP.md`.

## Scripts widget

"Scripts" in the widget list of the home screen (Android 12 or later): one row for each plain file in `~/.shortcuts` of the Linux system in use. A tap runs `bash ~/.shortcuts/<name>` in the background; a notification says "NAME finished" or "NAME failed (exit N)" with the last output line. Hidden files and names with a quote or a slash do not run.
There is no "Start at phone boot" switch: a boot receiver is a suspect for the Play Protect warning.
