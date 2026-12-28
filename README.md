# mtty

<p align="center">
  <img src="docs/img/icon.png" width="96" alt="mtty logo">
</p>

**A Linux computer in your pocket, with a native Android interface for AI coding agents.**

`mtty` runs a real Linux userland on Android (no root required) paired with a fast Go daemon (`mttyd`) and a native Jetpack Compose OLED interface. Launch, manage, and delegate work across multiple CLI coding agents—Claude Code, Antigravity, Codex, OpenCode, Oh My Pi, pi, Cursor, Grok, Hermes, and DeepSeek—from one place.

<p align="center">
  <img src="docs/img/chat.png" width="24%" alt="An agent tests the calculator app on a hidden screen">
  <img src="docs/img/voice.png" width="24%" alt="Voice settings: speech and voice run on the phone">
  <img src="docs/img/drawer.png" width="24%" alt="Connected OLED side menu">
  <img src="docs/img/appearance.png" width="24%" alt="Highly customizable Look settings with live chat preview">
</p>

<p align="center">
  <a href="https://spizganed.github.io/mtty/">Watch the demo video &amp; website</a> ·
  <a href="../../releases/latest">Download APK</a>
</p>

---

## Key Features

*   **Multi-Agent ACP Harness & Live Subagents:** Drive Claude Code, Antigravity, Codex, OpenCode, Oh My Pi, pi, Cursor, Grok, Hermes, and DeepSeek natively over ACP/CLI. Spin up subagents from other agents, watch their steps live, stop them, or message them while they work.
*   **Highly Customizable UI:** Tailor almost every part of the interface in **Settings → Look** with a live chat preview card—OLED, Dark, Light, or System themes, Soft Black, accent swatches + full color wheel, UI scale (85–115%), three Motion levels, Simple/Detailed density, compact/full tool steps, and plain-word or tool-name labels.
*   **Navigation Bar:** Swipe between the main pages with your finger. In **Settings → Navigation**, put your shortcuts in order, add sets, and pick how you change chats (hold the menu button, swipe the title, or chat tabs under the title bar).
*   **Terminal:** Your own keys row, text size, cursor, scroll-back and more in **Settings → Linux & Terminal → Terminal**. A tap on the title has search, copy all and close.
*   **Keys:** Keep tokens, logins and SSH keys encrypted in mtty (**Settings → Keys**). Agents use them without seeing them.
*   **On-Device Voice Mode & Dictation:** Talk to your agents, watch your words appear live (NVIDIA Parakeet), and hear 48 kHz spoken replies (Doosha, ~82 MB) with barge-in—running 100% on your phone. See [below](#voice-mode). Ships with one English voice today, with unpinned in-app voice updates so newer models/voices swap right in from Settings.
*   **Agents That Test Your App (`agentADB`):** Your agent builds an Android app, opens it on a **hidden second screen**, taps through it, reads it and takes pictures, while you keep using the phone. See [below](#agentadb-agents-that-use-the-phone).
*   **Native Linux Userland (`fastroot`):** Run Ubuntu directly on your phone with full terminal access, grouped background servers/services, Tailscale tunnels, Linux Sound routing (auto-muted non-agent apps with an inline unmute bar and built-in loudness limiter), and one-tap KDE Plasma desktop.
*   **mtty Remote:** Use mtty in the browser of your PC over https, at home or through Tailscale. The browser warns once, because mtty makes its own certificate.
*   **Unified Chat & Connected Drawer:** A new chat stays on the same screen when you send, next to a finger-driven OLED side menu.
*   **Quota & Cache Awareness:** Track 5-hour/7-day limits, context window usage, device RAM, daily token/cost breakdowns, and prompt-cache warmth—with automatic warnings before you reopen a cold, high-context chat.
*   **Raw CLI Auth & Android Integration:** Sign in through each agent's own CLI/TUI (zero account wrappers), reply from anywhere via Android Chat Bubbles, and build/test Android apps on-device with an optional JDK module.

---

## Quick Start

1.  **Install the APK** from [Releases](../../releases).
2.  **Pick an agent in the setup guide** (4 pages). Linux (Ubuntu 26.04 LTS) installs in the background.
    *   Grant notification and battery permissions so `mttyd` stays alive with the screen off.
    *   The picked agent installs by itself. Sign in there, or when its first chat asks.
3.  **Start Coding:** Pick a project folder and agent on the home screen and send your first prompt.

---

## agentADB: agents that use the phone

An agent that writes an Android app cannot see it. It builds, says "done", and you find the broken button. We wanted the agent to find it first, on the real phone, without taking the phone away from you.

`pp`, the command of [agentADB](packages/agentADB/README.md), does that:

*   **A screen of its own.** The app opens on a hidden display. You keep your screen, and it goes on while the phone is locked.
*   **Peek any time.** The chat says what the agent tests. A tap shows its screen live, inside mtty. You only watch, and closed it costs nothing.
*   **Text first.** The agent reads the screen as text and taps by label. Each step says what changed, so it needs fewer calls and few pictures.
*   **It stays in its app.** The phone checks before each tap that the app under test is on top at that very spot. Your chats and your bank app get no tap, and it never answers a permission dialog for you.
*   **You set the limits.** Settings → Linux & Terminal → agentADB: only the hidden screen or yours too, only the apps of the project or any app. The strict ones are the default. An agent that reaches for plain `adb` is sent to `pp`, or to you.

<p align="center">
  <img src="docs/img/agentadb.png" width="30%" alt="Settings, agentADB: which screen and which apps agents may use">
</p>

It is part of mtty: nothing to install. **It needs Always-on ADB once** (Settings → Linux & Terminal → Always-on ADB): the debug bridge of the phone to itself (`localhost:5555`), with no PC and no cable. After a restart of the phone, turn on Wireless debugging again.

---

## Voice mode

Put the phone down and talk to your agent. Your words show while you speak, and the answer comes aloud.

*   **On the phone.** [Parakeet](https://huggingface.co/nvidia/parakeet-tdt_ctc-110m) from NVIDIA turns speech into text, [Doosha](https://github.com/spizganed/doosha) speaks. With both models downloaded (221 MB, Settings → Voice), no audio leaves the phone.
*   **It lets you finish.** mtty waits longer when your sentence is not over. Settings → Voice has Faster, Normal and More Patient.
*   **Talk over it.** Start to speak and the voice stops.
*   **It says when it works.** A short "Let me check" when the agent starts a longer job without a word.
*   **Dictation** is the microphone in the message box: the same speech model, with no spoken answer.

---

## Architecture

| Layer | Tech | Responsibility |
| :--- | :--- | :--- |
| **Android App** | Kotlin, Jetpack Compose (`ui/kit`) | OLED UI, Chat, home composer, live Look preview, Usage analytics, Chat Bubbles |
| **Daemon (`mttyd`)** | Go (`mttyd-go/`) | One static program: agent processes, ACP bridge, cross-harness delegation, usage/cache tracking, the page for your PC |
| **PTY host** | C, libghostty (`tools/ptyhost/`) | Owns the terminals, so they go on when the daemon restarts or updates |
| **Linux Userland** | `fastroot` | ARM64 Linux environment hosting agent CLIs, Git, compilers, and dev servers |

---

## Building from Source

The build runs on arm64 Linux. `docs/BUILD.md` has the full guide. The short sequence:

```bash
git clone https://github.com/spizganed/mtty && cd mtty
bash tools/libghostty/build.sh android      # the terminal core (libmtty-vt.so)
make -C packages/fastroot CC=gcc install-app # fastroot libraries
sh tools/fetch-speech.sh                    # the speech engine of voice mode
sh tools/fetch-xvfb.sh                      # the X server of the desktop
sh setup/pack-mttyd.sh                      # builds mttyd (Go, static) and packs it
sh gradlew assembleDebug                    # app/build/outputs/apk/debug/mtty-debug.apk
```

*Development happens on `main`. See `docs/DESIGN.md` for UI rules and `docs/HARNESSES.md` for supported agent CLIs.*

---

## License

Licensed under the **GNU AGPL v3.0**. See [LICENSE](LICENSE) for details.
