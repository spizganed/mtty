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
  - Termux host: agentd runs in the real Termux app, at native speed. Purrminal is then only the GUI (the dev setup now).
- `agentd` runs inside the userland. It owns one tmux session for each project, with one window for each harness.
- The UI talks to `agentd` over a loopback socket inside the app.
- Android tools come from the app, not from Termux: clipboard, open a link or file, share, notifications. agentd asks the app over its link.
- `/sdcard` shows in the userland after the app gets the storage permission.

## Proot test (2026-10-27, Nothing Phone 3a, Android 16, targetSdk 37)

Test app: `tools/prootrunner`. Results:
- proot, its loader, libtalloc and libandroid-shmem start from the APK native lib folder. No root is needed.
- The official Arch Linux ARM tarball: 790 MB over plain HTTP (the HTTPS certificate of the mirror fails), MD5 good. The redirect sent the phone to a North American mirror: 3.2 MB/s. Unpack with Android's toybox `tar` under `proot --link2symlink` (Android forbids hard links): 340 s, 2.1 GB. 1 CA link failed; `update-ca-trust` repairs it.
- `/etc/resolv.conf` is a link to systemd's resolver: remove it, then write the file.
- pacman needs `DisableSandbox`, no `DownloadUser`, no `CheckSpace`.
- Open problem: `pacman-key --init` and the keyring hooks hang on `gpg-agent` under our proot options. The test used `SigLevel = Never`, which the real setup must not use. Next try: the proot options of proot-distro (`--sysvipc`, `--kill-on-exit`, binds for `/dev/fd`, `/dev/shm` and `/tmp`, fake `/proc` files), because Arch under proot-distro runs pacman-key.
- Installed before the hang: node v26.12.1, npm 12.2.1, git 2.56.0, curl 8.23.0.
- Claude Code 2.1.311 installs with `curl -fsSL https://claude.ai/install.sh | bash` in 34 s and runs with Arch's glibc, with no glibc-runner.
- Speed, proot (Arch) against native Termux: 200 process starts 8165 against 7404 ms (1.1x); node start ×5 719 against 1202 ms (faster); 2 s compute equal; `git status` ×3 1838 against 170 ms (10.8x); `find` 572 against 81 ms (7.1x); `claude --version` ×2 241 against 343 ms (faster). Only file-heavy work is slow.

Setup notes from the test:
- Pick the fastest mirror with a 1 MB test of a few mirrors; use the same order in pacman's `mirrorlist`. Resume broken downloads with HTTP Range.
- Check the tarball's GPG signature (`.sig`), not only the MD5.
- Look for a smaller official image: the tarball holds a kernel and firmware that proot does not use.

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

| Window | What runs | Account |
| --- | --- | --- |
| `claude` | Claude Code | The user's own Claude login |
| `opencodeGO` | Claude Code with OpenCode Go as the model provider | OpenCode Go key |
| `shell` | fish (the user can pick bash) | none |

- `opencodeGO` uses its own `CLAUDE_CONFIG_DIR`. The Claude login and settings of the `claude` window stay separate.
- Go serves Qwen 3.8, MiniMax M3 and Claude Haiku 5.5 on its Anthropic route. Claude Code uses these with no proxy.
- DeepSeek V4.1 Flash is only on the OpenAI chat route. It needs a translating proxy, such as claude-code-router, in Termux.
- DeepSeek Harness (`dsh`) has no TUI in its core package. A TUI exists only as a community plugin. Add a `dsh` window only if that plugin works well.

## Screens

- **Term:** Termux `terminal-view` fed by the `agentd` byte stream. Harness chips on top. A keys row: Esc, Ctrl-C, Tab, arrows, Shift-Tab, `/`.
- **Composer:** a native text box under the terminal. It sends with `tmux load-buffer` and `tmux paste-buffer -p`.
- **Stop:** while the agent runs a task, the send button turns into a stop button. Stop sends Esc. The busy state comes from the title the agent sets (the Claude spinner). When the task ends, the send button comes back.
- **Attach:** photo picker, file picker, explorer, and share-to-app. The file goes to `<project>/.attach/`, and the box adds `@.attach/<name>`.
- **Copy screen:** `tmux capture-pane -p -J`. The text opens in a sheet with normal selection.
- **Reader:** clean Markdown from the Claude transcript JSONL, with a copy button on each reply and code block.
- **Files:** explorer for `~/`, the project and `/sdcard`. Viewer with syntax colours (Sora Editor), Markdown render, copy all, copy path, attach, open Termux here.
- **Bars:** top shows 5 h, 7 d and context use from the status line JSON. Bottom shows the skill chips.

## Projects

- Every project lives in `~/projects`. The app reads only that folder.
- agentd watches `~/projects`. A folder that an agent or a shell makes shows in the app at once.
- The project list shows the git branch and the count of changed files.
- "+" makes a folder with `git init -b main`, or clones one of the user's repos with `gh repo clone`.
- Trash moves a folder to `~/.local/share/purrminal/trash`. Nothing is deleted.
- Logins stay in each CLI: `gh auth login`, `wrangler login`. The app never stores a token.

## Sessions and hosts

- A session is one tmux session: one project folder, with its harness windows. Many sessions can run at the same time.
- A drawer lists the sessions of each host. Was: the Termux drawer, which shows only the terminal title. Is: a card for each session with the host, the harness icon, the folder, the title the agent sets, and a busy dot.
- A swipe on the terminal switches to the next session. A long press on a card renames or closes the session.
- "New session" asks for the host, the folder and the harness in one sheet.
- A host is a machine that runs `agentd`. The phone core is the first host.
- A remote host is a PC on Tailscale. The app opens an SSH tunnel (OpenSSH in the core, key login) to the `agentd` on that PC. The protocol is the same, so every screen works the same: terminal, chat box, copy, attach, explorer.
- linuxPC runs `agentd` with Node and tmux. windowsPC needs WSL for tmux; leave it out of the first version.
- Sessions on a host keep running when the app closes. The app attaches again when it opens.
- Claude Remote Control in the official Claude app is a separate path. Purrminal does not use its private protocol.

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

- A foreground service of type `specialUse` owns the core processes, as `EngineService` in Misa. Its notification stays while a session runs.
- The notification has actions: wakelock on/off and exit.
- The wakelock is a partial wakelock. It is on by default. The notification action turns it off.
- First start asks for the exemption from battery optimisation.
- Android 12 and later can kill child processes (the phantom process killer). The app shows how to switch this off: Developer options, "Disable child process restrictions" on Android 14 and later, or one `adb` command on Android 12 and 13.

## Logo space

The logo is a black cat. It is not drawn yet. Keep a place for it in:

- the app icon (adaptive, with a monochrome layer for themed icons),
- the notification icon (monochrome),
- the first-start screen, while the core unpacks,
- the left end of the top bar, small,
- the empty state of a new session and of the explorer.

## Milestones

1. **Step 0:** build the core bootstrap on the PC, check exec from the app with a recent targetSdk, node-pty in the core, the tmux paste path, the transcript path, and the Go setup for `opencodeGO`.
   - Exec result (2026-10-27, Android 16, targetSdk 37): direct exec of a file in app data fails with `EACCES`. `/system/bin/linker64 <file>` works. A file in the APK native lib dir works. So the core starts every bionic binary through `linker64`, as termux-exec does with system linker exec.
   - glibc result (same day): `linker64` cannot load the glibc `ld-linux-aarch64.so.1` ("Could not find a PHDR"). The glibc loader runs when it is in the APK native lib dir (`libgld.so`, 240 KB). It then loads libc and the program from app data. Claude Code 2.1.308, downloaded into app data over loopback, prints its version this way. Was: the APK ships the glibc loader as `libgld.so`. Is: no longer needed, because the userland runs under proot (see Shape), and proot starts the distro's own glibc loader.
2. **Prototype:** `agentd` with tmux, the byte stream, send, capture and upload. App with Term, keys row, composer, harness chips, copy screen, attach from the file picker, and an "open Termux" button.
3. Files screen with the viewer.
4. Reader and bars.
5. Polish: animations, share-to-app, settings.

## Publish rules

- Do not use "Termux" or "Claude" in the app name or logo.
- The app never reads or stores credentials. Each user signs in with each CLI's own flow.
- The app runs the unmodified `claude` binary. It types into the terminal only.
