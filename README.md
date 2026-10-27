# Conch

An Android GUI on top of Termux for terminal coding agents.
You see the live agent terminal. Under it, a native chat box sends text and files.
Clean copy and a file explorer fix the weak parts of a phone terminal.

Status: plan only. No code yet. See [docs/PLAN.md](docs/PLAN.md).

## Parts

```text
app/      Android app, Kotlin + Compose, OLED black
agentd/   Node daemon that runs in Termux, loopback WebSocket
setup/    install.sh: one command in Termux
docs/     the plan
```

## Needs

- Termux from F-Droid or GitHub, with `allow-external-apps=true` in `~/.termux/termux.properties`.
- `tmux`, `nodejs`, and the agent CLIs in Termux.
