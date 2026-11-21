# Sync

The own sync tool is its own repo: **mtty sync** (`github.com/spizganed/mtty-sync`, private, Apache-2.0). Its
`docs/ARCHITECTURE.md` says how it works. This file keeps the requirements that the user set, and how mtty uses it.
Syncthing stays in the release app until mtty sync replaces it.

## How mtty uses it

- The daemon `mtty-sync` runs in the Linux system of mtty (arm64, under fastroot), with no window. The commands
  `mtty-sync status`, `pair`, `accept`, `take` and `agent` answer from the phone.
- The window `mtty-sync-gui` (Rust, gpui) runs on the Linux PC and on Windows. It does not show in the mtty desktop:
  gpui needs a Vulkan surface that the X servers of the app do not give (Turnip fails to make one; lavapipe draws
  nothing on Xvfb).
- Not done yet: a service entry or a module that installs and starts the daemon in mtty, and a page in the app.

## Requirements (user)

### What syncs

- **Repos.** Every machine has the same state at all times: the working tree, uncommitted changes and unpushed commits. A pull model is not enough.
- **Agent data** for every harness mtty supports (Claude Code with all accounts, Codex, OpenCode, pi, Oh My Pi, Hermes, Antigravity, Cursor): memories, transcripts, and settings (skills, hooks, default model and effort, permissions, MCP servers, plugins). Logins and keys are a separate choice, off by default.
- **The config of any program.** The user can add any program; its config syncs by itself. The agent harnesses are the built-in profiles of this feature.
- **Whole folders and single files.** Each machine picks its own place for each (for example the Desktop on Windows, `~/projects` on the Linux PC and in mtty).
- **File modes** (for example the execute bit) stay the same between Linux machines and mtty. Windows has none: the sync keeps them in its own data and gives them back on Linux.
- **Across operating systems.** Most agent data is the same on Windows and Linux. Some parts depend on the system: hook commands, MCP server commands, plugins with binaries, and the folder names that Claude Code makes from a path. A profile marks such a part "for each system" or "for each machine".

Never syncs: caches and build outputs (`node_modules`, `build/`, `.gradle`, `target/`, `__pycache__`; a shared default list plus one for each repo), and big files that a rule marks (models, Linux system images).

### Rules

- **No broken repos.** Two machines that change one repo at once must not corrupt `.git`. The sync handles git objects, refs and the index safely. A plain copy of a live `.git` is not safe.
- **Paths differ between machines** (`C:\Users\<name>\Projects\x`, `/home/<name>/Projects/x`, `/root/projects/x`). The sync maps each project, and the paths inside agent data (Claude Code names a project memory folder after the path, `-root-projects-x`; transcripts and settings hold absolute paths).
- **No fights.** The sync merges, or picks one result by a clear rule. Machines never overwrite each other in a loop.
- **Quiet repo (user idea, 2026-11-12).** The sync writes into a repo only when it is quiet: no git process, no `index.lock`, no rebase or merge, no file changed for a few seconds. Sending only reads the repo, so it can run at any time. A repo that never gets quiet shows in the GUI, so the user can let the sync in.
- **Conflicts** that the sync cannot merge are rare and visible. The user picks a side in the app. No silent `.sync-conflict` files.
- **No fork** of Syncthing, Mutagen or another tool. Own small, fast code. Libraries are fine.
- **Fast.** Changes reach the other machine in seconds. A start after a long time offline catches up quickly.

### Where it runs and setup

- Windows, Linux and mtty (fastroot, arm64). The target PC is CachyOS. macOS can come later. The link is TLS between the devices, on the LAN or the tailnet. No password, no account.
- Setup in 1, 2, 3 clicks: no config files, no IDs to copy.
- The GUI is native, not a web page: gpui, in the look of mtty (user, 2026-11-21). It shows what syncs, the state of each machine and the conflicts.
- The app finds the agents and their files by itself and asks once about each.

### Why not Syncthing

It does not know repos or agents. It needs `.stignore` files and folder IDs set by hand on each machine. It copies `.git` as plain files, so two live machines can break a repo. It cannot map paths. Its conflicts are `.sync-conflict` files.

### Decided model (user, 2026-11-12): one writer for each repo

- **Lease.** One machine at a time writes in a repo. The GUI on the others says which machine works there.
- **Mirror.** The other machines pull everything by themselves, uncommitted changes too, but do not write.
- **Handover.** When the holder is quiet for a few seconds, or the user starts to work on another machine, that machine pulls the last state and takes the lease. No merge.
- **Lease lost.** A heartbeat with a timeout frees the lease of an offline machine. The GUI can also take it over.
- **Fallback.** A program that writes without the lease, or two machines that lost their link: one side's changes go to a saved side snapshot and show as a conflict. Nothing is lost. The merge is only this fallback.

