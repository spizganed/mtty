# mtty

<p align="center">
  <img src="docs/img/icon.png" width="96" alt="mtty logo">
</p>

**Run Claude Code, Codex, OpenCode and 7 more AI coding agents on Android, in a real Ubuntu Linux system, no root.**

`mtty` is an open-source Android app that puts Ubuntu on your phone, with a native chat, a terminal, a KDE Plasma desktop and voice mode on top. Start, watch and hand over work between Claude Code, Codex, Antigravity, OpenCode, Oh My Pi, pi, Cursor, Grok, Hermes and DeepSeek from one place. No PC needed.

<p align="center">
  <img src="docs/img/chat.png" width="24%" alt="Claude Code builds a coffee timer and hands work to Codex and Antigravity">
  <img src="docs/img/question.png" width="24%" alt="Claude Code asks two questions with answers to tap">
  <img src="docs/img/agentadb-chat.png" width="24%" alt="Codex tests the calculator app on a hidden screen and shows its results">
  <img src="docs/img/keys.png" width="24%" alt="An agent asks for a key: it goes into mtty, not into the chat">
</p>

<p align="center"><sub>Real chats on a phone: Claude Code builds a coffee timer and hands work to Codex and Antigravity, asks what comes next, Codex tests an app on a hidden screen, and an agent asks for a key.</sub></p>

<p align="center">
  <a href="https://spizganed.github.io/mtty/">Watch the demo video &amp; website</a> ·
  <a href="../../releases/latest">Download APK</a>
</p>

---

## Key Features

**Agents**

*   **Ten agents, one app:** Claude Code, Codex, Antigravity, OpenCode, Oh My Pi, pi, Cursor, Grok, Hermes and DeepSeek, each through its own CLI and its own sign-in. Each one keeps the last model and effort you used.
*   **Agents that hand work to each other:** Claude Code can let Codex review and Antigravity write the docs, side by side. You watch their steps live, message them, or stop them.
*   **Keys (the keyring):** Tokens, logins and SSH keys live encrypted in mtty, and agents use them without seeing them. See [below](#keys-agents-use-them-without-seeing-them).
*   **agentADB:** Your agent opens an Android app on a **hidden second screen**, taps through it and takes pictures, while you keep using the phone. See [below](#agentadb-agents-that-use-the-phone).
*   **You stay in charge:** Each agent's own permission modes behind one button, questions with answers to tap, a step limit, a guard for your other projects, and file checkpoints to rewind what a turn changed.
*   **Limits in sight:** 5-hour and weekly limits, context, cost and a year of usage. mtty warns before a big chat with a cold cache costs you.

**Phone**

*   **Voice mode and dictation:** Talk to your agent hands-free, with speech and voice on the phone. See [below](#voice-mode).
*   **Works while you do not look:** Chats go on with the screen off. Alerts, chat bubbles and home screen widgets bring you back, and scheduled chats start by themselves.
*   **mtty Remote:** Your chats, terminals and servers in the browser of your PC over https, at home or through Tailscale. The browser warns once, because mtty makes its own certificate.
*   **Looks like you want:** OLED, Dark or Light, any accent color, outlines, text and UI scale, three motion levels, and a live preview for all of it (**Settings → Look**). Swipe anywhere for the side menu, and put your own tools in the bottom bar.

**Linux**

*   **Real Ubuntu, no root:** `apt`, `git`, `node`, compilers and a full terminal with your own key rows, on [`sidepod`](https://github.com/spizganed/sidepod). Update its packages with one button.
*   **Servers:** A website, a bot or an API that keeps running. Start, stop and open it from its page or right in the chat. See [below](#servers).
*   **KDE Plasma desktop** with one tap, sound of Linux programs, and Tailscale.
*   **Backup:** One file with your projects, chats and settings, encrypted if you set a password. Every night if you like, with copies to your PC or Google Drive. No PC is needed to restore it.
*   **Android builds on the phone:** An optional module with the JDK and the SDK.

---

## Quick Start

1.  **Install the APK** from [Releases](../../releases).
2.  **Pick an agent in the setup guide** (4 pages). Linux (Ubuntu 26.04 LTS) installs in the background.
    *   Grant notification and battery permissions so `mttyd` stays alive with the screen off.
    *   The picked agent installs by itself. Sign in there, or when its first chat asks.
3.  **Start Coding:** Pick a project folder and agent on the home screen and send your first prompt.

---

## Keys: agents use them without seeing them

An agent needs your GitHub token to push, and once the token is in the chat it is in the model, the log and the history. In mtty it never gets there.

<p align="center">
  <img src="docs/img/keys.png" width="30%" alt="Key needed: Only Now, Keep in mtty or No">
</p>

*   **Encrypted on the phone,** with a key from the Android key store.
*   **One command at a time.** mtty hands the key to the command that needs it and hides it in the output.
*   **Web keys do not even enter Linux.** For services such as GitHub, OpenAI or Cloudflare the command gets a placeholder. mtty puts the real key into the request, and only for that service.
*   **SSH keys sign, they never leave the app.**
*   **You decide.** "Ask Each Time" shows you the command first. An agent that needs a new key asks with a card, and what you type stays out of the chat. A key that you paste into a message by accident is noticed before it is sent.
*   **Bring your own:** import from Bitwarden, 1Password, KeePass or a CSV file.

It protects you from leaks and careless agents. It is no wall against a program that attacks you on purpose: all Linux programs run as the same app.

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
  <img src="docs/img/agentadb-chat.png" width="30%" alt="Codex checks four calculations in the calculator app and shows a table and a picture">
  <img src="docs/img/agentadb.png" width="30%" alt="Settings, agentADB: which screen and which apps agents may use">
</p>

It is part of mtty: nothing to install. **It needs Always-on ADB once** (Settings → Linux & Terminal → Always-on ADB): the debug bridge of the phone to itself (`localhost:5555`), with no PC and no cable. After a restart of the phone, turn on Wireless debugging again.

---

## Servers

Ask an agent to keep something running, or add it yourself: a folder as a website, or any command. mtty starts it with the app if you like, restarts it after a crash, and shows its address, its log and its buttons. Your other devices reach it through Tailscale.

<p align="center">
  <img src="docs/img/server.png" width="30%" alt="The page of a running server: Open, Stop, Restart, its address and its settings">
</p>

---

## Voice mode

Put the phone down and talk to your agent. Your words show while you speak, and the answer comes aloud.

<p align="center">
  <img src="docs/img/voice.png" width="30%" alt="Voice settings: the volume, and how long mtty waits before it sends">
  <img src="docs/img/appearance.png" width="30%" alt="Look settings with a live chat preview">
</p>

*   **On the phone.** [Parakeet](https://huggingface.co/nvidia/parakeet-tdt_ctc-110m) from NVIDIA turns speech into text, [Phonon](https://github.com/gradium-ai/xn-ptts) by Gradium speaks, with 42 English voices to pick from. With both models downloaded (204 MB, Settings → Voice), no audio leaves the phone.
*   **More than 70 languages.** It understands them offline with [TinyASR](https://github.com/dkaraush/tinyasr) from Telegram, about 35 MB for each. The voice speaks English.
*   **It lets you finish.** mtty waits longer when your sentence is not over. Settings → Voice has Faster, Normal and More Patient.
*   **Talk over it.** Start to speak and the voice stops.
*   **On your PC too.** In mtty Remote the browser of the PC listens and speaks. The phone gets only text.
*   **It says when it works.** A short "Let me check" when the agent starts a longer job without a word.
*   **Dictation** is the microphone in the message box: the same speech model, with no spoken answer.

---

## Architecture

| Layer | Tech | Responsibility |
| :--- | :--- | :--- |
| **Android App** | Kotlin, Jetpack Compose (`packages/kit`, `ui/kit`) | OLED UI, Chat, home composer, live Look preview, Usage analytics, Chat Bubbles |
| **Daemon (`mttyd`)** | Go (`mttyd-go/`) | One static program: agent processes, ACP bridge, cross-harness delegation, usage/cache tracking, the page for your PC |
| **PTY host** | C, libghostty (`tools/ptyhost/`) | Owns the terminals, so they go on when the daemon restarts or updates |
| **Linux Userland** | `sidepod` | ARM64 Linux environment hosting agent CLIs, Git, compilers, and dev servers |

---

## Building from Source

The build runs on arm64 Linux. `docs/BUILD.md` has the full guide. The short sequence:

```bash
git clone https://github.com/spizganed/mtty && cd mtty
bash tools/libghostty/build.sh android      # the terminal core (libmtty-vt.so)
make -C packages/sidepod CC=gcc install-app # sidepod libraries
sh tools/fetch-speech.sh                    # the speech engine of voice mode
sh tools/fetch-xvfb.sh                      # the X server of the desktop
sh setup/pack-mttyd.sh                      # builds mttyd (Go, static) and packs it
sh gradlew assembleDebug                    # app/build/outputs/apk/debug/mtty-debug.apk
```

*Development happens on `main`. See `docs/DESIGN.md` for UI rules and `docs/HARNESSES.md` for supported agent CLIs.*

---

## License

Licensed under the **GNU AGPL v3.0**. See [LICENSE](LICENSE) for details.
