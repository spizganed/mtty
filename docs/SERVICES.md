# Services

Background services: programs that mtty starts and stops in its Linux system. The list is a file, so an agent can change it too. A service of one person's setup is not part of the app: it lives in `~/.config/mtty/services.toml`, and a public build carries no entry for it.

Quick start: add an entry to `services.toml`, then run `mtty-svc status <id>`. The app picks it up at once.

## The screen

Settings, Servers and remote access, Servers, or the Servers shortcut of the menu drawer (title "Servers"). The entries are in three groups, and a group shows only when it has rows. Each row has its mark (the tunnel, a server with a port, a script) with a dot for its state (green runs, accent starts, red failed), the name and a switch.

- **Needs a look**: a failed service or an entry with an error. The reason shows in red, 2 lines.
- **Running**: the header has the count, the footer the RAM use. One line says the port and the uptime ("Port 8080 · up 3 h 5 min"), "Starting", or why it starts again. A service with a port has an Open button before the switch.
- **Off**: the name and the switch. The tunnel also says what it does.

Tailscale shows as "Tunnel": its id stays `tailscale`.

A tap opens the page of the service (`ServiceDetail` in `ServicesScreen.kt`):
- the state card: the state and the uptime (`Services.since`), Start or Stop and Restart, and Open in Browser for a service with a port that runs;
- the newest 8 log lines, live, and **Full Log** (the last 200 lines, newest at the end; Copy, and Share with keys and tokens removed);
- Tailscale: sign-in, name, address and SSH (`TailscaleSettings(embedded = true)`);
- the settings: address, command, folder, "Start with the app", "Start again when it stops", **Edit**, and **Remove Service** (not for Tailscale).

**Add** offers five presets: Tunnel (Tailscale), Web server (`python3 -m http.server 8080`), Hermes gateway (`hermes gateway run`), Run a script and Custom. Tailscale opens its setup page (install); once installed, it is a row of the list.

The form: name, command, working folder, port, "Start with the app", "Start again when it stops", and environment (one `NAME=value` per line). Save says why it cannot save: no command, a port outside 1024 to 65535, a port that another service uses, or an environment line that is not `NAME=value` with a plain name (letters, digits, `_`).
Each service gets `PYTHONUNBUFFERED=1`, so a Python service writes its log lines at once.
Services have no notification of their own while they run: "mtty is running" is the only one. A service that fails posts an alert. A wake lock keeps the CPU on while a service runs or an agent works.

## In a chat

- A step of an agent that starts, stops or restarts a service is a row of its own ("Restarted report"; `serviceStep` in `ToolWords.kt`). The newest such step of each service has buttons under it: Open, Log, and Stop or Start (`ServiceStepActions`).
- **Servers** in the menu of a chat lists the ports that the chat names and the services with a port, running first. A tap opens a running server in the browser and starts a stopped service. **More** has Copy Address, and Restart and Stop or Start for a service. A server that is no service has **Keep It Running**: it sends the agent the request to make a service of it (`keepRequest`). **Stop All** shows when 2 or more services run.
- `mtty-svc` sends `$MTTY_SESSION`: the page of the service names the chat that started it (`Services.startedBy`, in memory only).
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

`systemctl` and `journalctl` in the Linux system are mtty commands (`mttyd-go/cli_extra.go`, `svc.go`; `docs/ARCHITECTURE.md`, "systemctl with no systemd"). `systemctl start <unit>` adds the unit as a service with the id of the unit name (`postgresql@18-main` gives `postgresql-18-main`) and starts it. `enable` sets `autostart = true`; `--now` also starts it. `journalctl -u <unit> [-n N] [-f]` shows its log.

## Sound

Programs in the terminal and your agents play sound on this phone. The sound is a part of mttyd (`mttyd-go/settings.go`), not an entry of `services.toml`.
- The app sends `sound-enable` with the state of its switch (`PROTOCOL.md`). On: mttyd runs PulseAudio as its child and starts it again when it dies. Off, or the end of mttyd, ends it.
- When `pulseaudio` or `pactl` is missing, or `services.toml` still has `[service.sound]`, mttyd runs `mttyd/modules/sound.sh` first (also `mtty-module install sound`). The script installs the packages and removes that block. On Debian and Ubuntu it installs the ALSA plugin and writes `/etc/asound.conf` (only when there is none), so ALSA programs play too.
- Programs reach PulseAudio through `/etc/pulse/client.conf.d/mtty.conf` (the Unix socket `/tmp/mtty-pulse`, no login: other Android apps cannot open it). mttyd writes this file and `/etc/pulse/mtty.pa`.
- Two sinks: `held`, a null sink and the default, and `phone`, a pipe sink that writes raw PCM into the FIFO `/tmp/mtty-sound`. The app plays that FIFO (`PipeAudio.kt`). So each new stream is silent from its first sample. An idle sink stops after 1 s.
- A stream of an agent program itself (`claude`, `agy`, `codex`, `opencode`, `pi`, `omp`, `hermes`, `cursor-agent`, `grok`, `dsh`) moves to `phone` at once. Every other stream, also of a program that an agent started, stays muted until the user unmutes it.
- The choice of the user holds for that program name in that chat (`MTTY_SESSION`) until mttyd ends.
- The desktop has its own PulseAudio (`docs/DESKTOP.md`, "Sound"); the two do not share a socket or a FIFO.

## Logs

Each service writes to `~/.config/mtty/logs/<id>.log`. Past 512 KB the app moves it to `<id>.log.1` and starts a new one. The Logs page shows the last 200 lines. A program that writes nothing has an empty log.

## Limits

- A service runs only while the mtty app process lives. Quit stops every service.
- The Dev and release apps have their own Linux systems, so the same port is free in both. Desktop ports: `docs/DESKTOP.md`.

## Scripts widget

"Scripts" in the widget list of the home screen (Android 12 or later): one row for each plain file in `~/.shortcuts` of the Linux system in use. A tap runs `bash ~/.shortcuts/<name>` in the background; a notification says "NAME finished" or "NAME failed (exit N)" with the last output line. Hidden files and names with a quote or a slash do not run.
There is no "Start at phone boot" switch: a boot receiver is a suspect for the Play Protect warning.
