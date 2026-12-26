# mtty

<p align="center">
  <img src="docs/img/icon.png" width="96" alt="mtty logo">
</p>

**A Linux computer in your pocket, with a native Android interface for AI coding agents.**

`mtty` runs a real Linux userland on Android (no root required) paired with a fast Rust daemon (`mttyd`) and a native Jetpack Compose OLED interface. Launch, manage, and delegate work across multiple CLI coding agents—Claude Code, Antigravity, Codex, OpenCode, Oh My Pi, pi, Cursor, Grok, Hermes, and DeepSeek—from one place.

<p align="center">
  <img src="docs/img/chat.png" width="24%" alt="Real agent chat session in mtty with Plan card, tool steps, and Voice Mode">
  <img src="docs/img/newchat.png" width="24%" alt="Unified New Chat screen with glass composer">
  <img src="docs/img/drawer.png" width="24%" alt="Connected OLED side menu">
  <img src="docs/img/appearance.png" width="24%" alt="Highly customizable Look settings with live chat preview">
</p>

<p align="center">
  <a href="https://spizganed.github.io/mtty/">Watch the demo video &amp; website</a> ·
  <a href="../../releases/latest">Download APK</a>
</p>

---

## Key Features

*   **Multi-Agent ACP Harness & Live Helpers:** Drive Claude Code, Antigravity, Codex, OpenCode, Oh My Pi, pi, Cursor, Grok, Hermes, and DeepSeek natively over ACP/CLI. Spin up cross-harness helpers, watch their steps live, stop them, or message them while they work.
*   **Highly Customizable UI:** Tailor almost every part of the interface in **Settings → Look** with a live chat preview card—OLED, Dark, Light, or System themes, Soft Black, accent swatches + full color wheel, Sharp/Rounded/Round corners, UI scale (85–115%), Glass Blur, Calm Motion, 7 thinking animations (**Wave**, Sphere, Yarn, Laser, Knot, Cube, Lattice), Simple/Detailed density, compact/full tool steps, plain-word or tool-name labels, optional bottom bar, and 3 chat-switching styles (hold-and-slide menu, swipe title, or face strip over the composer).
*   **On-Device Voice Mode & Dictation:** Talk to your agents, watch your words appear live (Moonshine Base), and hear 48 kHz spoken replies (Doosha, ~79 MB—under 100 MB) with barge-in—running 100% on your phone. Ships with one English voice today, with unpinned in-app voice updates so newer models/voices swap right in from Settings.
*   **Native Linux Userland (`fastroot`):** Run Ubuntu, Debian, Fedora, or Arch Linux directly on your phone with full terminal access, grouped background servers/services, Tailscale tunnels, Linux Sound routing (auto-muted non-agent apps with an inline unmute bar and built-in loudness limiter), and one-tap KDE Plasma desktop.
*   **Unified Chat, Connected Drawer & PC Companion:** Starting a new chat stays on the same screen when you send, paired with a finger-driven OLED side menu and a matching browser companion on your PC.
*   **Quota & Cache Awareness:** Track 5-hour/7-day limits, context window usage, device RAM, daily token/cost breakdowns, and prompt-cache warmth—with automatic warnings before you wake a cold, high-context chat.
*   **Raw CLI Auth & Android Integration:** Sign in through each agent's own CLI/TUI (zero account wrappers), reply from anywhere via Android Chat Bubbles, and build/test Android apps on-device with optional JDK/ADB modules.

---

## Quick Start

1.  **Install the APK** from [Releases](../../releases).
2.  **Pick an agent in the setup guide** (4 pages). Linux installs in the background (Ubuntu 26.04 LTS by default).
    *   Pick your look and how much agents ask before they act.
    *   Grant notification and battery permissions so `mttyd` stays alive with the screen off.
    *   Install your first coding agent CLI. Sign in when its first chat starts.
3.  **Start Coding:** Pick a project folder and agent on the home screen and send your first prompt.

---

## Architecture

| Layer | Tech | Responsibility |
| :--- | :--- | :--- |
| **Android App** | Kotlin, Jetpack Compose, Haze (`ui/kit`) | OLED UI, Chat, home composer, live Look preview, Usage analytics, Chat Bubbles |
| **Daemon (`mttyd`)** | Rust (`mttyd-rs/`) | Agent process lifecycle, ACP bridge, cross-harness delegation, usage/cache tracking, background services |
| **Linux Userland** | `fastroot` | Isolated ARM64 Linux environment hosting agent CLIs, Git, compilers, and dev servers |

---

## Building from Source

The build runs on arm64 Linux. `docs/BUILD.md` has the full guide. The short sequence:

```bash
git clone https://github.com/spizganed/mtty && cd mtty
bash tools/libghostty/build.sh android      # the terminal core (libmtty-vt.so)
make -C packages/fastroot install-app       # fastroot libraries
sh tools/fetch-speech.sh                    # the speech engine of voice mode
sh tools/fetch-xvfb.sh                      # the X server of the desktop
sh setup/pack-mttyd.sh                      # builds mttyd (Rust, static) and packs it
sh gradlew assembleDebug                    # app/build/outputs/apk/debug/mtty-debug.apk
```

*Development happens on the `beta` branch. See `docs/DESIGN.md` for UI rules and `docs/HARNESSES.md` for supported agent CLIs.*

---

## License

Licensed under the **GNU AGPL v3.0**. See [LICENSE](LICENSE) for details.
