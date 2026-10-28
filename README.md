<p align="center"><img src="art/cat.svg" width="200" alt="Purrminal, a black cat with a terminal tag"></p>

# Purrminal

One Android app: a GUI for terminal coding agents (Claude Code, OpenCode) on its own Linux userland.
The agent's conversation shows as a native chat: Markdown, code with copy, tool cards, diffs, images.
The live terminal is one tap away. Notifications tell you when an agent finishes or waits for an answer.

Status: a working prototype. For now agentd runs in Termux and the app connects to it.
Next: the app downloads a Linux distro (Arch Linux ARM, Debian or Ubuntu) and runs it under proot, so it needs no other app.
See [docs/PLAN.md](docs/PLAN.md), [docs/PROTOCOL.md](docs/PROTOCOL.md) and [docs/HANDOFF.md](docs/HANDOFF.md).

## Parts

```text
app/      Android app, Kotlin + Compose, OLED black
agentd/   Node daemon: tmux sessions, the transcript reader, alerts; runs inside the userland
setup/    dev only: starts agentd in Termux
tools/    prootrunner: the test app for the userland under proot
docs/     the plan, the protocol, the handoff
art/      the cat logo: sources, SVGs, and trace.py, which also makes the Android icons
```

## Needs

- Now (dev): Termux with node, tmux and the harnesses; `setup/dev-agentd.sh` starts agentd.
- Goal: nothing else. The app downloads its userland at first start.

## Support

Purrminal is free. You can support it on [Ko-fi](https://ko-fi.com/spizganed).

## License

AGPL-3.0-or-later. See `LICENSE`. Code under `com/termux/*` keeps its Apache License 2.0 (see `NOTICE`).
