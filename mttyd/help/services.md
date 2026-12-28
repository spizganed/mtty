# services: servers, services and scripts that keep running

The app starts and stops background programs from `~/.config/mtty/services.toml`. The app reads the file at once after a change: no restart.

```toml
[service.report]
label = "Report page"
command = "node /root/projects/report/serve.mjs"
cwd = "/root/projects/report"
port = 48766          # optional: adds an Open button; the program must listen on it
autostart = true      # starts when the app opens
restart = true        # starts again after a crash (2 s, then longer; 5 quick crashes stop it)
env = { REPORT_PORT = "48766" }
```

- Ports from 1024 to 65535 only. Listen on 127.0.0.1, not 0.0.0.0 (the app warns).
- Pick a free port.
- Put no secrets in the file. A service reads its secrets from its own files.
- Control: `mtty-svc list [--json] | status <id> | start <id> | stop <id> | restart <id> | logs <id> [lines]`. It waits for the real state. Exit 0 ok, 1 the app said no, 3 no answer.
- As an agent with the MCP server `mtty`, use its tool `service` (`action`, `id`) for the same.
- `mtty-svc` does not change the file. For a lasting change, edit `services.toml`.
- Logs: `~/.config/mtty/logs/<id>.log` (past 512 KB it moves to `<id>.log.1` and a new one starts; `mtty-svc logs` shows only the new one). Python services get `PYTHONUNBUFFERED=1`.
- The user sees each service on `Settings, Servers` (state, the end of its log, start, stop, restart, edit) and in the chat: `mtty-svc start|stop|restart` shows as a row with Open, Log and Stop.
- A Minecraft server: use Paper, and ask the user to accept the Minecraft EULA before you write `eula=true`.
- A server that the user wants to keep: make a service of it. A server from a plain command ends with that command.
- Built-in app features (not entries of `services.toml`): Tailscale (`Settings, Tunnels`, see `mtty-help network`), Hermes gateway (`Settings, Hermes gateway`), and mtty Remote (`Settings, mtty Remote`: browser access on port `7777`, dev `17777`, or portless over Tailscale).
- The user reaches a port from other devices over Tailscale: `http://<phone name>:<port>`.

## systemctl and journalctl

Ubuntu runs with no systemd. `systemctl` and `journalctl` are mtty commands: they run a unit file as an mtty service.

- `systemctl start <unit>`: add the unit to `~/.config/mtty/services.toml` and start it. The service id is the unit name (`postgresql@18-main` gives `postgresql-18-main`).
- `systemctl enable [--now] <unit>`: set autostart (and start it now). `disable` turns autostart off.
- `systemctl stop|restart|status|is-active|is-enabled|cat <unit>`.
- `journalctl -u <unit> [-n N] [-f]`: the log of the service.

Only `.service` units run. Timers and sockets do not. For a timer, use a scheduled chat or a cron service (`apt install cron`, then `systemctl enable --now cron`).
