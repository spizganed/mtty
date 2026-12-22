# mtty

<p align="center">
  <img src="docs/img/icon.png" width="96" alt="mtty logo">
</p>

**A Linux computer in your pocket, with a native Android interface for AI coding agents.**

`mtty` runs a real Linux userland on Android (no root required) paired with a fast Rust daemon (`mttyd`) and a native Jetpack Compose OLED interface. Launch, manage, and delegate work across multiple CLI coding agents—Claude Code, Antigravity, Codex, OpenCode, Oh My Pi, pi, Cursor, Grok, Hermes, and DeepSeek—from one place.

<p align="center">
  <img src="docs/img/chat.png" width="24%" alt="Real agent chat session in mtty">
  <img src="docs/img/newchat.png" width="24%" alt="New Chat home screen">
  <img src="docs/img/drawer.png" width="24%" alt="Sessions drawer">
  <img src="docs/img/appearance.png" width="24%" alt="Appearance screen with live chat preview">
</p>

---

## Key Features

*   **Multi-Agent ACP Harness:** Drive your favorite terminal coding agents natively over ACP/CLI. Spin up cross-harness subagents (e.g., an Antigravity session delegating work to Claude Code or Codex) and track their live progress in a floating subagents sheet.
*   **Native Linux Userland (`fastroot`):** Run Ubuntu, Debian, Fedora, or Arch Linux directly on your phone with full terminal access, background services, Tailscale/WireGuard tunnels, and optional KDE Plasma desktop support.
*   **Built for OLED & Speed:** True `#000000` OLED dark UI (`ui/kit`) with frosted floating chrome, responsive swipe drawer (single `≡` button moving with the header), compact task/monitor timer pills (`20/30s`, `1m30s/5m`), and 120 Hz adaptive frame pacing.
*   **Live Appearance Preview & Custom Marks:** Customize theme, UI scale, effort style, chat font/density, and thinking animations (**Wave** default, plus Sphere, Yarn, Laser, Knot, Cube, and Lattice) with a live chat preview card right in **Settings → Appearance**, paired with animated tool/status marks (swinging hammer, draw-on checkmark/error X, bobbing download arrow, 2D loading circle).
*   **Quota & Cache Awareness:** Track 5-hour/7-day limits, context window usage, device RAM, daily token/cost breakdowns, and prompt-cache warmth—with automatic warnings before resuming cold, high-context chats.
*   **Raw CLI Authentication:** Zero custom account wrappers. Sign in to any agent through a temporary raw terminal running the agent's own CLI/TUI.
*   **Android Native Integration:** Reply from anywhere with Android Chat Bubbles, use hands-free Voice Mode, and build/test Android apps directly on-device with optional JDK/ADB developer modules.

---

## Quick Start

1.  **Install the APK** from [Releases](../../releases).
2.  **Complete the First-Start Setup Guide:**
    *   Grant background battery & notification permissions so `mttyd` stays alive with the screen off.
    *   Initialize your Linux distro (Ubuntu 26.04 LTS recommended).
    *   Install your first coding agent CLI and sign in via its terminal flow.
3.  **Start Coding:** Land straight on the Welcome composer, pick a project folder and agent, and send your first prompt.

---

## Architecture

| Layer | Tech | Responsibility |
| :--- | :--- | :--- |
| **Android App** | Kotlin, Jetpack Compose, Haze (`ui/kit`) | OLED UI, Chat, Welcome composer, live Appearance preview, Usage analytics, Voice Mode, Chat Bubbles |
| **Daemon (`mttyd`)** | Rust (`mttyd-rs/`) | Agent process lifecycle, ACP bridge, cross-harness delegation, usage/cache tracking, background services |
| **Linux Userland** | `fastroot` | Isolated ARM64 Linux environment hosting agent CLIs, Git, compilers, and dev servers |

---

## Building from Source

The build runs on arm64 Linux. `docs/BUILD.md` has the full guide. The short sequence:

```bash
git clone https://github.com/spizganed/mtty && cd mtty
bash tools/libghostty/build.sh android      # the terminal core (libmtty-vt.so)
make -C packages/fastroot install-app       # fastroot libraries
sh tools/fetch-xvfb.sh                      # the X server of the desktop
sh tools/fetch-mtty-sync.sh                 # the mtty sync daemon
sh setup/pack-mttyd.sh                      # builds mttyd (Rust, static) and packs it
sh gradlew assembleDebug                    # app/build/outputs/apk/debug/mtty-debug.apk
```

*Development happens on the `beta` branch. See `docs/DESIGN.md` for UI rules and `docs/HARNESSES.md` for supported agent CLIs.*

---

## License

Licensed under the **GNU AGPL v3.0**. See [LICENSE](LICENSE) for details.
