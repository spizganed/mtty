# Plan

## Shape

- One app. It holds its own Linux userland. It needs no other app and no bridge to Termux.
- The terminal uses the Termux `terminal-emulator` and `terminal-view` libraries (Apache 2.0).
- Backend: a native userland with our own package name, plus proot for extra tools.
  - Native core: a bootstrap built from termux-packages for our package name. It holds bash, fish, tmux, nodejs, git, gh, ripgrep, openssh, syncthing, glibc and glibc-runner. The Cloudflare CLIs (`cf`, `wrangler`) come from npm.
  - The agents run in the native core, at native speed. Claude Code runs through glibc-runner, as in Termux now.
  - Termux packages have the `com.termux` path built in, so the core packages need our own small apt repo.
  - Optional: `proot` with a Debian arm64 rootfs, for tools that are not in the core. It uses normal `apt` and is slower.
  - Was: proot for everything. Is: native core first, proot only when a tool needs it.
- `agentd` runs inside the userland. It owns one tmux session for each project, with one window for each harness.
- The UI talks to `agentd` over a pipe or a loopback socket inside the app.
- The built-in terminal tab can run `tmux attach -t <project>` and show the same session.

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

- Syncthing runs in the core. A native screen shows folders, devices, the sync state, and pause and resume. It uses the Syncthing REST API on `127.0.0.1:8384` with the key from its config.
- An import step copies an existing Syncthing config and keys, so the device ID stays the same.
- SSH: `sshd` in the core on port 8022, key login only. One switch turns it on and off.
- `sshd` listens only on the Tailscale address (`100.x`), not on Wi-Fi or mobile data.
- First version: the Tailscale Android app gives the tailnet.
- Later: embed Tailscale in the app (`tailscaled` in userspace mode, or `tsnet`), so the app needs no other app.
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
   - glibc result (same day): `linker64` cannot load the glibc `ld-linux-aarch64.so.1` ("Could not find a PHDR"). The glibc loader runs when it is in the APK native lib dir (`libgld.so`, 240 KB). It then loads libc and the program from app data. Claude Code 2.1.308, downloaded into app data over loopback, prints its version this way. Decision: the APK ships the unchanged LGPL glibc loader as `libgld.so`, with a link to its source. All other core files come by download at first start.
2. **Prototype:** `agentd` with tmux, the byte stream, send, capture and upload. App with Term, keys row, composer, harness chips, copy screen, attach from the file picker, and an "open Termux" button.
3. Files screen with the viewer.
4. Reader and bars.
5. Polish: animations, share-to-app, settings.

## Publish rules

- Do not use "Termux" or "Claude" in the app name or logo.
- The app never reads or stores credentials. Each user signs in with each CLI's own flow.
- The app runs the unmodified `claude` binary. It types into the terminal only.
