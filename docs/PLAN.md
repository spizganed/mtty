# Plan

## Shape

- One app. It holds its own Linux userland. It needs no other app and no bridge to Termux.
- The terminal uses the Termux `terminal-emulator` and `terminal-view` libraries (Apache 2.0).
- Backend: `proot` with a Debian arm64 rootfs and normal `apt`.
  - `proot` ships in `jniLibs`. The rootfs downloads on first start.
  - The official Claude Code linux-arm64 build and Debian `nodejs` and `tmux` run with no rebuild.
  - Cost: slower system calls. Step 0 measures Claude, git and node speed.
  - Step 0 also proves the proot loader with a recent targetSdk.
  - Was: a Termux fork with its own package name. Is: dropped, because it needs its own package repo.
- `agentd` runs inside the userland. It owns one tmux session for each project, with one window for each harness.
- The UI talks to `agentd` over a pipe or a loopback socket inside the app.
- The built-in terminal tab can run `tmux attach -t <project>` and show the same session.

## Harnesses

| Window | What runs | Account |
| --- | --- | --- |
| `claude` | Claude Code | The user's own Claude login |
| `claude-go` | Claude Code with OpenCode Go as the model provider | OpenCode Go key |
| `shell` | bash | none |

- `claude-go` uses its own `CLAUDE_CONFIG_DIR`. The Claude login and settings of the `claude` window stay separate.
- Go serves Qwen 3.8, MiniMax M3 and Claude Haiku 5.5 on its Anthropic route. Claude Code uses these with no proxy.
- DeepSeek V4.1 Flash is only on the OpenAI chat route. It needs a translating proxy, such as claude-code-router, in Termux.
- DeepSeek Harness (`dsh`) has no TUI in its core package. A TUI exists only as a community plugin. Add a `dsh` window only if that plugin works well.

## Screens

- **Term:** Termux `terminal-view` fed by the `agentd` byte stream. Harness chips on top. A keys row: Esc, Ctrl-C, Tab, arrows, Shift-Tab, `/`.
- **Composer:** a native text box under the terminal. It sends with `tmux load-buffer` and `tmux paste-buffer -p`.
- **Attach:** photo picker, file picker, explorer, and share-to-app. The file goes to `<project>/.attach/`, and the box adds `@.attach/<name>`.
- **Copy screen:** `tmux capture-pane -p -J`. The text opens in a sheet with normal selection.
- **Reader:** clean Markdown from the Claude transcript JSONL, with a copy button on each reply and code block.
- **Files:** explorer for `~/`, the project and `/sdcard`. Viewer with syntax colours (Sora Editor), Markdown render, copy all, copy path, attach, open Termux here.
- **Bars:** top shows 5 h, 7 d and context use from the status line JSON. Bottom shows the skill chips.

## Milestones

1. **Step 0:** check proot with a recent targetSdk, node-pty in the rootfs, the tmux paste path, the transcript path, and the Go setup for `claude-go`.
2. **Prototype:** `agentd` with tmux, the byte stream, send, capture and upload. App with Term, keys row, composer, harness chips, copy screen, attach from the file picker, and an "open Termux" button.
3. Files screen with the viewer.
4. Reader and bars.
5. Polish: animations, share-to-app, settings.

## Publish rules

- Do not use "Termux" or "Claude" in the app name or logo.
- The app never reads or stores credentials. Each user signs in with each CLI's own flow.
- The app runs the unmodified `claude` binary. It types into the terminal only.
