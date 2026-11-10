# Programs that complain about root

Input for the feature "run one program as a fake normal user, with sudo" (`docs/HANDOFF.md`, next steps). fastroot shows uid 0 to every program.
Some programs refuse or warn at uid 0. List built on 2026-11-10 from web results and from knowledge. "Seen" means a source or the repo says it. "Likely" means not checked.

## Desktop (the main case)

- Firefox: refuses to start as root inside a session of another user (Mozilla bug 1323302). Seen. Tor Browser refuses root. Seen.
- Chromium, Chrome, Brave, Edge and every Electron app (VS Code, Discord, Obsidian, Signal, Slack): need `--no-sandbox` as root. VS Code also warns and wants `--user-data-dir`. Likely.
- Dolphin and other KDE apps: warn about root. Akonadi and KMail refuse root. Seen (KDE bug 293545).
- Steam: refuses root. Likely. Wine: warns. Likely. Wireshark: warns, and `dumpcap` splits the rights. Seen.
- GNOME session: warns at a root login. Seen. MATLAB: warns at uid 0, also in a container. Seen.

## Not desktop

- Claude Code `--dangerously-skip-permissions`: refuses root unless `IS_SANDBOX=1` (set in shell windows today). Seen in the repo.
- Homebrew, `makepkg`, `yay`, `paru`: refuse root. Likely.
- PostgreSQL (`postgres`, `initdb`), Elasticsearch, `mysqld` (without `--user`): refuse root. Likely.
- Unreal Engine dedicated server: refuses root. Seen.
- `pip`, Jupyter, Composer: warn. Likely. Nix single-user install: refuses root. Likely.

## What the feature must give

- A user with a home folder and the same files as root where the program needs them (`/` is 0700 today: `chmod 755 /`).
- `sudo` that works: fastroot has no setuid exec. Fix: a setuid rule at `execve` in `tools/fastroot/translate.c`, or a shim that runs the command as fake root.
- A desktop session of that user: X auth and `XDG_RUNTIME_DIR` must belong to the user, or the program cannot open the screen.
- One entry point for the agent too (`meowtty-as-user <program>`), and a line in its prompt.
