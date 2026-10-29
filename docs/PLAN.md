# Plan

## Shape

- One app. It needs no other app. The real Termux app is an optional host, not a need.
- The terminal uses the Termux `terminal-emulator` and `terminal-view` libraries (Apache 2.0).
- Userland: a normal Linux distro under `proot`. The user picks it at first start.
  - The APK ships `proot`, its loader, `libtalloc` and `libandroid-shmem` in the native lib folder (`lib*.so`), because Android starts programs only from there. proot is GPL-2: the repo links its source.
  - proot starts the distro's own glibc loader, so glibc programs run with no glibc-runner.
  - Distros: Arch Linux ARM, Debian, Ubuntu (Alpine later). Each comes as the official rootfs tarball of its project. proot-distro keeps a list of these sources.
  - Packages come from the distro's official repositories. Harnesses install with their official install scripts.
  - Was: our own Termux build (never: the user does not want our own package builds). Was: Termux's bootstrap as the core. Is: a normal distro under proot.
- Optional extras:
  - Termux userland: the official Termux bootstrap under proot, with `/data/data/com.termux/files` bound to the app folder. It gives the Termux packages.
  - Termux host: agentd runs in the real Termux app, at native speed. MeowTTY is then only the GUI (the dev setup now).
- `agentd` runs inside the userland. It owns one tmux session for each project, with one window for each harness.
- The UI talks to `agentd` over a loopback socket inside the app.
- Android tools come from the app, not from Termux: clipboard, open a link or file, share, notifications. agentd asks the app over its link.
- `/sdcard` shows in the userland after the app gets the storage permission.

## Proot test (2026-10-27, Nothing Phone 3a, Android 16, targetSdk 37)

Test app: `tools/prootrunner`. Results:
- proot, its loader, libtalloc and libandroid-shmem start from the APK native lib folder. No root is needed.
- The official Arch Linux ARM tarball: 790 MB over plain HTTP (the HTTPS certificate of the mirror fails), MD5 good. The redirect sent the phone to a North American mirror: 3.2 MB/s. Unpack with Android's toybox `tar` under `proot --link2symlink` (Android forbids hard links): 340 s, 2.1 GB. Some CA files in `etc/ca-certificates/extracted/cadir` fail; `update-ca-trust` repairs them.
- `/etc/resolv.conf` is a link to systemd's resolver: remove it, then write the file.
- pacman needs `DisableSandbox`, no `DownloadUser`, no `CheckSpace`.
- `pacman-key` and signatures work with the proot options of proot-distro: `--kill-on-exit --link2symlink --sysvipc -L`, and binds for `/dev/random` (to `/dev/urandom`), `/dev/fd`, `/dev/stdin`, `/dev/stdout`, `/dev/stderr` and `/dev/shm`. Was: `pacman-key` hung. Cause: `pacman-key` starts `gpg-agent` as a daemon, and proot without `--kill-on-exit` waits for it. `--kill-on-exit` alone fixes the hang; `--sysvipc` alone does not.
- A fresh run with `SigLevel = Required DatabaseOptional` (`rt/run5.sh`): unpack 306 s; `pacman-key --init` and `--populate archlinuxarm` 6 s; `pacman -Syu` with nodejs, npm and git 330 s, return code 0. No `gpg-agent` stays after the run.
- The tarball has read-only folders: `chmod -R u+w` before `rm -rf` of an old userland.
- Harmless messages in the pacman hooks: systemd-tmpfiles and the initcpio hook skip their work, because the root is not booted.
- Installed: node v26.12.1, npm 12.2.1, git 2.56.0, curl 8.23.0.
- Claude Code 2.1.311 installs with `curl -fsSL https://claude.ai/install.sh | bash` in 34 s and runs with Arch's glibc, with no glibc-runner.
- Speed, proot (Arch) against native Termux: 200 process starts 8165 against 7404 ms (1.1x); node start ×5 719 against 1202 ms (faster); 2 s compute equal; `git status` ×3 1838 against 170 ms (10.8x); `find` 572 against 81 ms (7.1x); `claude --version` ×2 241 against 343 ms (faster). Only file-heavy work is slow.
- HTTPS inside Arch after the update: `cadir` has 354 CA files, `curl https://github.com` returns 200, `git ls-remote` to GitHub works.
- Speed with the proot options (`rt/run6.sh`, mean of 2 rounds, ms):

  | Task | `-L`, seccomp | no `-L`, seccomp | `-L`, no seccomp | no `-L`, no seccomp | Termux |
  | --- | --- | --- | --- | --- | --- |
  | 200 process starts | 8775 | 8756 | 14101 | 14165 | 7404 |
  | node start ×5 | 739 | 755 | 1502 | 1514 | 1202 |
  | `git status` ×3 | 1754 | 1658 | 1987 | 1983 | 170 |
  | `find` | 636 | 597 | 897 | 878 | 81 |
  | `claude --version` ×2 | 231 | 232 | 556 | 535 | 343 |

  Termux's proot uses seccomp by default (`PROOT_NO_SECCOMP=1` turns it off). Keep it on: process starts are 1.6 times faster with it.
  `-L` costs about 6% on file work. Keep it for Debian and Ubuntu (proot-distro uses it for dpkg). Arch can run without it.
  No option fixes the file-heavy slowdown: `git status` stays 10 times slower. Each path system call stops in proot. Next try: fewer `lstat` calls in git (`core.untrackedCache`, `core.fsmonitor`).

Downloads and images (`rt/run7.sh`, `rt/fetch7.txt`, `Run.kt`, `Pgp.kt`):
- Mirror choice: a 1 MB Range request to each Arch Linux ARM mirror; the fastest wins. From the phone, `de4` won (3.3 MB/s in the test) and then gave about 12 MB/s: 790 MB in about 60 s. The 1 MB test shows less than the real speed (TCP slow start), but the order is right. `os.archlinuxarm.org` sent the phone to Florida (0.5 to 0.9 MB/s in the test). Some mirrors in the old `mirrorlist` give 404 or no answer.
- Resume: the download goes to `name.part`; a restart sends `Range: bytes=N-` and appends on 206. Test: app stopped at 339 MB, the download went on from there.
- Signatures: `Pgp.kt` checks a detached OpenPGP v4 RSA signature (SHA-256 or SHA-512, binary or ASCII armor) with `java.security`, with no gpg and no library. The app ships the signing keys in assets: Arch Linux ARM Build System `68B3537F39A313B3E574D06777193F152BDBE6A6`, Ubuntu CD Image Automatic Signing Key (2012) `843938DF228D22F7B3742BC0D94AA3F0EFE21092`. Both keys come from keyserver.ubuntu.com, not from the images. Arch tarball: good in 1.8 s. A `SHA256SUMS` with 1 changed byte: BAD, and the run stops.
- Android's toybox `sha256sum -c` does not check stdin: it returns 0 for a wrong hash. Compare the hash directly (in the app: in Kotlin).
- Arch Linux ARM: no official image is smaller than the 790 MB tarball. The kernel and firmware are 1317 MB of the 2015 MB unpacked. `tar --exclude ./boot --exclude ./usr/lib/firmware --exclude ./usr/lib/modules` gives 765 MB on disk, but the unpack is not faster (374 s): gzip is the slow part. Our own image (no kernel, no firmware, zstd) can be about 200 MB, but it needs a build job, our own signing key and hosting. Do it before the public release. An old image is good: `pacman -Syu` updates it at the first start.
- Ubuntu: the official Ubuntu Base tarball, 26.04.1 LTS, 35 MB, from cdimage.ubuntu.com over HTTPS. Check the signature of `SHA256SUMS`, then the SHA-256 of the tarball. Unpack 35 s, 120 MB. `apt-get update` and `install git` 86 s.
- Debian: Debian's official Docker rootfs (debuerreotype, `dist-arm64v8` branch of github.com/debuerreotype/docker-debian-artifacts, `trixie/oci/blobs/rootfs.tar.gz`), 13 trixie, 50 MB over HTTPS. It has no signature of its own. Unpack 30 s, 149 MB. `apt-get update` and `install git` 101 s.
- apt runs as root under proot `-0` with no extra settings. HTTPS to GitHub works in both.
- Unpack (2026-10-27, in the app): `TarExtract.kt` reads the gzip tar with plain file calls, with no proot, and the unpack reads the tarball while the download still writes it. Was: toybox `tar` under proot used about 2 cores (122% system CPU, ptrace stops for each file call) and took 300 s for Arch. Is: Arch unpacks as fast as it downloads (63% unpacked at 503 of 790 MB). Debian: download, unpack and package manager setup in 25 s. A hard link becomes a copy with the mode of its source; an absolute symlink in the archive cannot lead out of the folder. Left out: owners, times, device nodes, special mode bits. The signature or checksum check runs at the end of the download; if it fails, the install stops.
- Default distro: Debian (tested end to end). The Welcome list is Debian, Ubuntu, Arch.

## First start

One screen with steps. Each download and install has a progress bar. The user can leave the screen; the work goes on in the foreground service.

1. Welcome: the full cat, one sentence on what the app does.
2. Keep alive, before anything runs:
   - The app needs a foreground service and a wakelock (on by default) to keep agents running with the screen off.
   - Android 12 and later kill child processes (the phantom process killer). The screen shows how to switch it off: Developer options, "Disable child process restrictions" on Android 14 and later, or one `adb` command on 12 and 13.
   - The battery optimisation exemption, with one button.
3. Distro: Arch Linux ARM, Debian or Ubuntu. One line on each.
4. Packages, with checkmarks. Recommended items have the checkmark set:
   - Base (always): bash, tmux, nodejs, git, curl, ca-certificates.
   - Shells: bash (the default), fish, zsh. The default shell setting lists only the installed ones.
   - GitHub: gh. Archives: zip, unzip, p7zip. Search: ripgrep, fd. Editors: nano, micro, vim. Build: make, gcc or clang, python.
   - Network: openssh (sshd for the PC, ssh for the PC), tailscale (tailscaled), syncthing.
   - Termux userland (extra): the Termux packages next to the distro, under proot.
   Each item has one line on why the user wants it.
5. Harnesses, with checkmarks: Claude Code, OpenCode, dsh (DeepSeek Harness). Each installs with its official script. More harnesses come from user requests.
6. Providers and logins, in the same screen, after the installs:
   - Claude Code: the Claude login (the link flow, inside the app), or an API key.
   - OpenCode Go: the Go key. OpenCode itself: its own login.
   - GitHub: `gh auth login` with the device code flow.
   - Tailscale: the login link of tailscaled.
   The app never stores a key: it goes into each tool's own config.
7. Optional now or later in Settings: SSH (switch), Syncthing (switch), LAN access (switch).
8. Done: the New session screen.

Notes on the setup screen:
- ARM: every distro package is arm64. Programs only for x86 do not run: for example Google's `aapt2` (Android builds need the arm64 aapt2) and some npm packages with x86 prebuilt binaries. `box64` can emulate x86, slowly. The screen says this in one line.
- Debug: a temporary import button loads a config archive (for example `~/.claude`) from a file, so a test install does not need a full login each time. The clean app has no settings or skills of the developer.

## Network

- Tailscale: `tailscaled` in userspace mode runs inside the userland by default. An option uses the Tailscale Android app instead.
  - Incoming tailnet connections reach `127.0.0.1`, so sshd listens on loopback only.
  - Outgoing connections to tailnet peers go through tailscaled's SOCKS5 proxy. ssh uses `tailscale nc` as ProxyCommand. Syncthing uses `ALL_PROXY`.
  - The phone is its own device in the tailnet. With the Tailscale app and tailscaled both on, it shows twice.
- Ports: no port below 1024 (Android gives no app that right). sshd uses 8022, dev servers use 8080 and up. `tailscale serve` can map 443 to a local port.
- All apps share one network: a port that Termux uses already is not free. The app shows "port in use" with the program that holds it, if it can see it.
- LAN access is a separate switch. Default: key login only.
- No `ping` (no raw sockets), no `systemd` (agentd starts the services), no Docker.

## Guides in the app

A Guides screen. Each guide has a "Copy prompt" button: a prompt for a coding agent on the user's PC that does the setup, and the manual steps below it.
- Always-on ADB: wireless debugging, pairing, `adb tcpip`, and the local ADB link on the phone itself. With it, the app can switch off the phantom process killer.
- Tailscale on PC and phone, SSH both ways (PC to phone, phone to PC), and Syncthing between them.

## Harnesses

A session runs one harness in a tmux window. The New session screen picks it.

| Harness | What runs | Account |
| --- | --- | --- |
| `claude` | Claude Code | The user's own Claude login |
| `opencodeGO` | Claude Code with OpenCode Go as the model provider (`CLAUDE_CONFIG_DIR=~/.claude-go`) | OpenCode Go key |
| `shell` | The shell from Settings (bash by default) | none |

- Planned: OpenCode with its own TUI, and `dsh` (DeepSeek Harness). `dsh` has no TUI in its core package; add it only if its community TUI plugin works well.
- `opencodeGO` keeps its own config dir, so the Claude login and settings of `claude` stay separate.
- Go serves Qwen 3.8, MiniMax M3 and Claude Haiku 5.5 on its Anthropic route. Claude Code uses these with no proxy.
- DeepSeek V4.1 Flash is only on Go's OpenAI chat route. It needs a translating proxy, such as claude-code-router.

## Screens

Done:
- **Main:** the top bar (sessions menu, logo, title and folder, busy dot, chat or terminal switch, usage ring), the context bar, the chat view or the terminal view, the prompt card, the model pill, and the chat box.
- **Chat view:** the Claude Code transcript as native UI: Markdown, code blocks with copy, tool cards that fold, Edit diffs, images. A copy button on each reply.
- **Terminal view:** the Termux `terminal-view`, fed by the agentd byte stream, with the keys row. Copy screen (`tmux capture-pane -p -J`) opens the text with normal selection.
- **Chat box:** sends with bracketed paste. Slash command hints. Attach from the file picker (the file goes to `<project>/.attach/`, the box adds `@.attach/<name>`). The send button turns into Stop (Esc) while the agent works.
- **Prompt card:** a Claude Code choice (permission, folder trust, question) as one button for each option.
- **Image viewer:** all images of the chat; swipe and arrow buttons, Save (Pictures/MeowTTY), Close.
- **Sheets for short pickers:** model, effort and permission mode; usage (5 h, 7 d, context); OpenCode Go key.
- **Settings screen:** permission mode and bypass switch for new windows, the shell, model checkmarks, the Local AI models, Forget token.
- **New session screen:** project (with create, clone from GitHub, trash), harness, model, effort.

Planned:
- **First start** (see above), **Guides** (see above).
- **Files:** explorer for `~/`, the project and `/sdcard`. Viewer with syntax colours (Sora Editor), Markdown render, copy all, copy path, attach.
- **Share to MeowTTY:** share an image or text from any app into the current session.

## Projects

- Every project lives in `~/projects`. The app reads only that folder.
- agentd watches `~/projects`. A folder that an agent or a shell makes shows in the app at once.
- The project list shows the git branch and the count of changed files.
- "+" makes a folder with `git init -b main`, or clones one of the user's repos with `gh repo clone`.
- Trash moves a folder to `~/.local/share/meowtty/trash`. Nothing is deleted.

## Sessions and hosts

- A session is one tmux session: one project folder and its harness. Many sessions can run at the same time.
- The drawer has a card for each session (name, harness, title, folder, busy dot, close), then the New session card, and the Settings row at its foot.
- Sessions keep running when the app closes. The app attaches again when it opens. A notification comes when an agent finishes or waits.
- A host is a machine that runs `agentd`. The phone userland is the first host.
- Planned: a remote host is a PC on Tailscale. The app opens an SSH tunnel to the `agentd` on that PC; the protocol is the same, so every screen works the same. linuxPC runs `agentd` with Node and tmux; windowsPC needs WSL.
- Planned: a swipe on the terminal goes to the next session; a long press on a card renames it.
- Claude Remote Control in the official Claude app is a separate path. MeowTTY does not use its private protocol.

## Keys bar

Was: the Termux extra-keys row, small and hard to hit. Is:

- One row by default: Esc, Tab, Shift-Tab, Ctrl, Alt, `/`, `@`, and a cursor pad.
- Ctrl and Alt latch for one key. A double tap locks them. The key shows the state.
- The cursor pad is one key: a drag moves the cursor in that direction and repeats while held.
- A swipe up on a key gives its second key, for example `|` on `/` and Ctrl-C on Esc.
- A swipe up on the bar opens a full PC panel: F1 to F12, Home, End, PgUp, PgDn, Ins, Del.
- Large hit areas and a haptic tick.
- Edit mode: a long press on the bar opens it, with no settings page. Keys wiggle. A drag moves a key. A tap on the "x" removes it. A "+" opens a palette of all keys and macros. A tap on a key sets its swipe-up key. "Done" saves.
- A macro key sends a text, for example `/compact` or `git status`.
- The bar hides while the chat box has focus.

## Sync and SSH

- Syncthing runs in the userland. A native screen shows folders, devices, the sync state, and pause and resume. It uses the Syncthing REST API on `127.0.0.1:8384` with the key from its config.
- An import step copies an existing Syncthing config and keys, so the device ID stays the same.
- SSH: `sshd` in the userland on port 8022, key login only. One switch turns it on and off.
- `sshd` listens on loopback for tailscaled (see Network). The LAN switch adds Wi-Fi.
- Tailscale: `tailscaled` in userspace mode by default; the Tailscale Android app as an option (see Network).
- The switch and the Syncthing state also show in the notification.

## Keep alive

- Now: `LinkService`, a foreground service of type `specialUse`, keeps the agentd link and the alerts alive. Its notification has an Exit action.
- Planned: the same service owns the userland processes, as `EngineService` in Misa. A partial wakelock is on by default; a notification action turns it off.
- First start asks for the battery optimisation exemption and explains the phantom process killer (see First start).

## Logo

The black cat: `art/source` (the drawings), `art/*.svg` (traced), `art/trace.py` (makes the SVGs, the Android drawables and `colors.xml`). In use: the launcher icon (adaptive, with a monochrome layer), the notification icon, the top bar and drawer (head), the empty screens and the README (full cat).

## History

- Exec test (2026-10-27, Android 16, targetSdk 37): a file in app data does not start (`EACCES`); `/system/bin/linker64 <file>` and files in the APK native lib folder do. `linker64` cannot load the glibc loader. Was: a native core with our own Termux build and the glibc loader in the APK. Is: a distro under proot (see Shape).

## Publish rules

- Do not use "Termux" or "Claude" in the app name or logo.
- The app never stores credentials. Each user signs in with each CLI's own flow. agentd puts a key the user gives (OpenCode Go) into the tool's own config, and reads the Claude login on the device only for the usage endpoint.
- The app runs the unmodified `claude` binary. It adds only `--settings` (status line, Stop hook) and `--append-system-prompt-file`, and types into the terminal.
- Licenses: the Termux terminal libraries (Apache 2.0) are in the source; proot (GPL-2) ships in the APK with a source link. Decide the app license with the user before any publish.

## Desktop (idea, 2026-10-29)

Goal: a real graphical Linux desktop (X11 or Wayland) inside MeowTTY, shown as a native Android view, with the phone GPU. The Linux system stays under proot.

What is known:
- Termux:X11 is a full X server built with the NDK, with an Android app as its display. It is GPL-3.0 (github.com/termux/termux-x11). It works with proot when the client and the server share one `/tmp` (proot-distro `--shared-tmp`). MeowTTY is AGPL-3.0, which can include GPL-3.0 code.
- Our own test (2026-10-28): a glibc userland under proot cannot load the phone's GPU libraries. OpenCL worked only in Termux itself. So GPU use needs a bridge: a process outside the userland uses the Android GPU, and the userland sends it the drawing commands over a socket.

Plan, in order:
1. Software desktop first. Run the X server from the Termux:X11 project (prebuilt, fetched by a script like `fetch-proot.sh`, not built by us), show it in a `SurfaceView`, start `xfce4` or a lighter desktop in the userland with `DISPLAY` set. Check the speed.
2. Input: touch as mouse, a keyboard that works with the soft keyboard, the keys row.
3. GPU: test a bridge (for example virglrenderer on the Android side with the Mesa virgl driver in the userland). NOT verified on this phone. Measure before we promise it.
4. A "Desktop" entry in the drawer, off by default. Nothing big goes in the APK: the desktop packages are a download on request.

Open questions: the size of the X server libraries in the APK; whether Android lets the app run the X server as a child process; the battery use.

## Subagents across harnesses (idea, 2026-10-29)

Goal: an agent can hand a part of its work to an agent in another harness (for example Claude Code starts a Codex or pi run). The person sees every running subagent in the app and can open it.

Now (done): the environment note for every agent says it can start other agents from the shell (`claude -p`, `pi -p`, `opencode run`, `codex exec`) and must say what it started. Such a run is invisible to the app: it is a plain child process of the parent's shell.

Plan:
1. A small `meowtty` command in the userland that talks to agentd over its socket: `meowtty spawn <harness> "<task>"` starts a new tmux window for that harness in the same project, with the task as the first message, and prints the window id. `meowtty list` shows the child windows and their state. `meowtty read <id>` prints the last reply of a child. `meowtty send <id> "<text>"` sends it a message.
2. agentd records the parent of each child (session and window). The drawer shows children under their parent, with the busy dot, and a count on the parent card.
3. The agent note then names `meowtty spawn` instead of the raw CLIs, so every subagent is visible. A guide in the app explains the feature to the person.
4. Open: how a child returns its result to the parent (the parent polls `meowtty read`, or the child writes a file); limits on how many children run at once on a phone with little memory; cost warnings when a child uses a paid model.

Codex is a harness now (terminal view only). A chat view for Codex needs a reader for its session files in `~/.codex/sessions`.

## Local models in other harnesses (2026-10-29)

Pi is the recommended harness for models on the phone: its prompt is about 1,300 tokens. OpenCode sends about 7,900 and Claude Code more. At the measured read speed of LFM3 (about 100 to 150 tokens/s) that is about 10 s of reading for pi and over a minute for OpenCode before the first word. llama.cpp keeps the prompt in its cache, so the next turns are faster.
Done: the app says so (harness hints, Local AI page). Idea, not built: offer local models in OpenCode as a "slow" option through its OpenAI-compatible provider settings pointing at the llama.cpp server. Claude Code with a local model needs a translation layer (its system prompt breaks some chat templates; see the 2026-10-28 notes).
