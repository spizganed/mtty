# Sync: requirements

This is a requirements document for an own sync tool: what it must sync, the rules it follows and the model that the user decided. It is for the user and for agents that design the tool.

Status: requirements only (2026-11-12). Nothing is built. It becomes a project and repo of its own, later, maybe after the public release of MeowTTY.
Syncthing stays in the app until the new sync works better. Then Syncthing goes.

## What syncs

- **Repos.** Every machine has the same state at all times: the working tree, changes that are not committed, and commits that are not pushed. A pull model (push, then pull) is not enough.
- **Agent data, for every harness that MeowTTY supports:** Claude Code (all its accounts), Codex, OpenCode, pi, Oh My Pi, Hermes, Antigravity, Cursor. For each one:
  - the memories and the transcripts (chats);
  - the settings: skills, hooks, default model and effort, permissions, MCP servers, plugins.
- Logins and keys are a separate choice. They are off by default.
- **The config of any program.** A user can add any program: its config files sync between machines, and a change syncs by itself. The agent harnesses are only the built-in profiles of this general feature.

- **Whole folders and single files.** Each machine picks its own place for each one: for example the Desktop on Windows, `~/projects` on the Linux PC and in MeowTTY.
- **File modes.** The modes (for example the execute bit) stay the same between Linux machines and MeowTTY. Windows has no such modes: the sync keeps them in its own data and gives them back on Linux.
- **Across operating systems.** Most agent data is the same on Windows and Linux (skills, memories, transcripts, most settings). Some parts depend on the system: hook commands (bash or PowerShell), MCP server commands, plugins with binaries, and the folder names that Claude Code makes from a path. A profile marks such a part "for each system" or "for each machine", so it does not sync to a system where it cannot work.

## What never syncs

- Caches and build outputs (`node_modules`, `build/`, `.gradle`, `target/`, `__pycache__`, and so on). A shared default list, plus a list for each repo.
- Big files that a rule marks (models, images of Linux systems).

## Rules

- **No broken repos.** Two machines that change one repo at the same time must not corrupt `.git`. The sync must handle git objects, refs and the index safely. A plain file copy of a live `.git` folder is not safe.
- **Paths differ between machines.** A project is `C:\Users\<name>\Projects\x` on Windows, `/home/<name>/Projects/x` on Linux and `/root/projects/x` in MeowTTY or Termux. The sync maps each project between machines. It also maps the paths inside agent data: Claude Code names a project memory folder after the path (`-root-projects-x`), and transcripts and settings hold absolute paths.
- **No fights.** Two machines can write the same file or repo at the same time. The sync merges the changes, or picks one result by a clear rule, and the machines do not overwrite each other in a loop.
- **Quiet repo (user idea, 2026-11-12).** The sync writes into a repo only when it is quiet: no git process runs in it, no `index.lock`, no rebase or merge, and no file changed for a few seconds. To send its own changes, a machine only reads the repo, so a send can run at any time. An agent can keep a repo busy for hours: a repo that never gets quiet shows in the GUI, so the user can let the sync in.
- **Conflicts** that the sync cannot merge are rare and visible. The user sees them and picks a side in the app. No silent `.sync-conflict` files.
- **No fork.** Do not fork Syncthing, Mutagen or another sync tool. Our own code, small, fast and easy to use. Libraries are fine.
- **Fast.** Changes reach the other machine in seconds. A start after a long time offline catches up quickly.

## Where it runs

- Windows (x86_64, arm64), Linux (x86_64, arm64), MeowTTY (fastroot, arm64) and Termux (arm64).
- The link is SSH over Tailscale. No password.

## Setup

- A setup in 1, 2, 3 clicks. No config files to edit, no IDs to copy by hand.
- The GUI is a web page that the sync serves (HTML, CSS and JS), as Syncthing does, but well designed and easy to use, with as much comfort as possible (decided 2026-11-12). MeowTTY opens the same page.
- The GUI shows what syncs, the state of each machine, the conflicts and the ignore lists.

## Why not Syncthing

Syncthing does not know repos or agents. It needs `.stignore` files and folder IDs set up by hand on each machine. It copies `.git` as plain files, so two live machines can break a repo. It cannot map paths between machines. Its conflicts are `.sync-conflict` files.

## Decided model (user, 2026-11-12): one writer for each branch

- **Lease.** One machine at a time writes in a branch: it holds the lease. The GUI on the others says which machine works there.
- **Mirror.** The other machines pull everything by themselves, uncommitted changes too, but they do not write.
- **Handover.** When the holder is quiet for a few seconds, or the user starts to work on another machine, that machine pulls the last state and takes the lease. No merge.
- **Lease lost.** A heartbeat with a timeout frees the lease of a machine that went offline. The GUI can also take it over.
- **Fallback.** A program that writes without the lease, or two machines that lost their link: the changes of one side go to a saved side snapshot and show as a conflict. Nothing is lost. The merge is only this fallback.

## Design ideas to test (2026-11-12)

The research report in `reports/` (not in git) has the base design. A second review gave these changes. They need a test on the phone:
- A sidecar bare repo for each project, owned by the sync: snapshots, gc and prune stay out of the user's `.git`.
- Fetch only, never push: no machine writes the disk of another machine, so a push cannot start `gc --auto` in a busy repo.
- One engine: git also carries agent data and configs, with merge drivers (JSONL union, JSON by key) and clean and smudge filters for path tokens.
- The same projects path on the phone and the Linux PC (a fastroot bind): equal paths need no tokens.
- Risks: 3 machines from day one, submodules, big untracked files, `core.autocrlf`, agents that refuse an edit when a file changed under them, the battery cost of git processes under fastroot.
