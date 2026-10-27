<p align="center"><img src="art/cat.svg" width="200" alt="Purrminal, a black cat with a terminal tag"></p>

# Purrminal

One Android app: a built-in Linux userland and a GUI for terminal coding agents.
You see the live agent terminal. Under it, a native chat box sends text and files.
Clean copy and a file explorer fix the weak parts of a phone terminal.

Status: a working prototype. agentd runs in Termux for now; the built-in userland comes next. See [docs/PLAN.md](docs/PLAN.md) and [docs/HANDOFF.md](docs/HANDOFF.md).

## Parts

```text
app/      Android app, Kotlin + Compose, OLED black
agentd/   Node daemon inside the bundled userland
setup/    first-start script for the userland
docs/     the plan, the protocol, the handoff
art/      the cat logo: sources, SVGs, and trace.py, which also makes the Android icons
```

## Needs

- Nothing else. The app holds its own userland.
