# Sync: requirements

Status: requirements only (2026-11-12). Nothing is built. The design comes after a deep search for tools, papers and code that can help.
Syncthing stays in the app until the new sync works better. Then Syncthing goes.

## What syncs

- **Repos.** Every machine has the same state at all times: the working tree, changes that are not committed, and commits that are not pushed. A pull model (push, then pull) is not enough.
- **Agent data, for every harness that MeowTTY supports:** Claude Code (all its accounts), Codex, OpenCode, pi, Oh My Pi, Hermes, Antigravity, Cursor. For each one:
  - the memories and the transcripts (chats);
  - the settings: skills, hooks, default model and effort, permissions, MCP servers, plugins.
- Logins and keys are a separate choice. They are off by default.

## What never syncs

- Caches and build outputs (`node_modules`, `build/`, `.gradle`, `target/`, `__pycache__`, and so on). A shared default list, plus a list for each repo.
- Big files that a rule marks (models, images of Linux systems).

## Rules

- **No broken repos.** Two machines that change one repo at the same time must not corrupt `.git`. The sync must handle git objects, refs and the index safely. A plain file copy of a live `.git` folder is not safe.
- **Paths differ between machines.** A project is `C:\Users\<name>\Projects\x` on Windows, `/home/<name>/Projects/x` on Linux and `/root/projects/x` in MeowTTY or Termux. The sync maps each project between machines. It also maps the paths inside agent data: Claude Code names a project memory folder after the path (`-root-projects-x`), and transcripts and settings hold absolute paths.
- **Conflicts** are rare and visible. The user sees them and picks a side in the app. No silent `.sync-conflict` files.
- **Fast.** Changes reach the other machine in seconds. A start after a long time offline catches up quickly.

## Where it runs

- Windows (x86_64, arm64), Linux (x86_64, arm64), MeowTTY (fastroot, arm64) and Termux (arm64).
- The link is SSH over Tailscale. No password.

## Setup

- A setup in 1, 2, 3 clicks with a real GUI: a companion app for Windows and Linux, and a page in MeowTTY. No config files to edit, no IDs to copy by hand.
- The GUI shows what syncs, the state of each machine, the conflicts and the ignore lists.

## Why not Syncthing

Syncthing does not know repos or agents. It needs `.stignore` files and folder IDs set up by hand on each machine. It copies `.git` as plain files, so two live machines can break a repo. It cannot map paths between machines. Its conflicts are `.sync-conflict` files.
