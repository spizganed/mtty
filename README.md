# Purrminal

One Android app: a built-in Linux userland and a GUI for terminal coding agents.
You see the live agent terminal. Under it, a native chat box sends text and files.
Clean copy and a file explorer fix the weak parts of a phone terminal.

Status: plan only. No code yet. See [docs/PLAN.md](docs/PLAN.md).

## Parts

```text
app/      Android app, Kotlin + Compose, OLED black
agentd/   Node daemon inside the bundled userland
setup/    first-start script for the userland
docs/     the plan
```

## Needs

- Nothing else. The app holds its own userland.
