# Sync: requirements

Requirements for an own sync tool: what it syncs, the rules and the model the user decided.
Status: requirements only (2026-11-12). Nothing is built. It becomes its own project and repo, later, maybe after the public release. Syncthing stays in the app until the new sync works better.

## What syncs

- **Repos.** Every machine has the same state at all times: the working tree, uncommitted changes and unpushed commits. A pull model is not enough.
- **Agent data** for every harness MeowTTY supports (Claude Code with all accounts, Codex, OpenCode, pi, Oh My Pi, Hermes, Antigravity, Cursor): memories, transcripts, and settings (skills, hooks, default model and effort, permissions, MCP servers, plugins). Logins and keys are a separate choice, off by default.
- **The config of any program.** The user can add any program; its config syncs by itself. The agent harnesses are the built-in profiles of this feature.
- **Whole folders and single files.** Each machine picks its own place for each (for example the Desktop on Windows, `~/projects` on the Linux PC and in MeowTTY).
- **File modes** (for example the execute bit) stay the same between Linux machines and MeowTTY. Windows has none: the sync keeps them in its own data and gives them back on Linux.
- **Across operating systems.** Most agent data is the same on Windows and Linux. Some parts depend on the system: hook commands, MCP server commands, plugins with binaries, and the folder names that Claude Code makes from a path. A profile marks such a part "for each system" or "for each machine".

Never syncs: caches and build outputs (`node_modules`, `build/`, `.gradle`, `target/`, `__pycache__`; a shared default list plus one for each repo), and big files that a rule marks (models, Linux system images).

## Rules

- **No broken repos.** Two machines that change one repo at once must not corrupt `.git`. The sync handles git objects, refs and the index safely. A plain copy of a live `.git` is not safe.
- **Paths differ between machines** (`C:\Users\<name>\Projects\x`, `/home/<name>/Projects/x`, `/root/projects/x`). The sync maps each project, and the paths inside agent data (Claude Code names a project memory folder after the path, `-root-projects-x`; transcripts and settings hold absolute paths).
- **No fights.** The sync merges, or picks one result by a clear rule. Machines never overwrite each other in a loop.
- **Quiet repo (user idea, 2026-11-12).** The sync writes into a repo only when it is quiet: no git process, no `index.lock`, no rebase or merge, no file changed for a few seconds. Sending only reads the repo, so it can run at any time. A repo that never gets quiet shows in the GUI, so the user can let the sync in.
- **Conflicts** that the sync cannot merge are rare and visible. The user picks a side in the app. No silent `.sync-conflict` files.
- **No fork** of Syncthing, Mutagen or another tool. Own small, fast code. Libraries are fine.
- **Fast.** Changes reach the other machine in seconds. A start after a long time offline catches up quickly.

## Where it runs and setup

- Windows (x86_64, arm64), Linux (x86_64, arm64), MeowTTY (fastroot, arm64), Termux (arm64). The link is SSH over Tailscale. No password.
- Setup in 1, 2, 3 clicks: no config files, no IDs to copy.
- The GUI is a web page that the sync serves (HTML, CSS, JS), as Syncthing does, but well designed and comfortable (decided 2026-11-12). MeowTTY opens the same page. It shows what syncs, the state of each machine, conflicts and ignore lists.

## Why not Syncthing

It does not know repos or agents. It needs `.stignore` files and folder IDs set by hand on each machine. It copies `.git` as plain files, so two live machines can break a repo. It cannot map paths. Its conflicts are `.sync-conflict` files.

## Decided model (user, 2026-11-12): one writer for each branch

- **Lease.** One machine at a time writes in a branch. The GUI on the others says which machine works there.
- **Mirror.** The other machines pull everything by themselves, uncommitted changes too, but do not write.
- **Handover.** When the holder is quiet for a few seconds, or the user starts to work on another machine, that machine pulls the last state and takes the lease. No merge.
- **Lease lost.** A heartbeat with a timeout frees the lease of an offline machine. The GUI can also take it over.
- **Fallback.** A program that writes without the lease, or two machines that lost their link: one side's changes go to a saved side snapshot and show as a conflict. Nothing is lost. The merge is only this fallback.

## Design ideas to test (2026-11-12)

The research report in `reports/` (not in git) has the base design. A second review gave these changes, which need a test on the phone:
- A sidecar bare repo for each project, owned by the sync: snapshots, gc and prune stay out of the user's `.git`.
- Fetch only, never push: no machine writes the disk of another, so a push cannot start `gc --auto` in a busy repo.
- One engine: git also carries agent data and configs, with merge drivers (JSONL union, JSON by key) and clean and smudge filters for path tokens.
- The same projects path on the phone and the Linux PC (a fastroot bind): equal paths need no tokens.
- Risks: 3 machines from day one, submodules, big untracked files, `core.autocrlf`, agents that refuse an edit when a file changed under them, the battery cost of git under fastroot.
