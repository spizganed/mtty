# Programs that complain about root

This is a reference list and a how-to for `mtty-as-user`. fastroot shows uid 0 to every program, and `mtty-as-user` runs one program as a normal user with sudo.
Some programs refuse or warn at uid 0. List built on 2026-11-10 from web results and from knowledge. "Seen" means a source or the repo says it. "Likely" means not checked.

## Desktop (the main case)

- Firefox: refuses to start as root inside a session of another user (Mozilla bug 1323302). Seen. Tor Browser refuses root. Seen.
- Chromium, Chrome, Brave, Edge and every Electron app (VS Code, Discord, Obsidian, Signal, Slack): need `--no-sandbox` as root. VS Code also warns and wants `--user-data-dir`. Likely.
- Dolphin and other KDE apps: warn about root. Akonadi and KMail refuse root. Seen (KDE bug 293545).
- Steam: refuses root. Likely. Wine: warns. Likely. Wireshark: warns, and `dumpcap` splits the rights. Seen.
- GNOME session: warns at a root login. Seen. MATLAB: warns at uid 0, also in a container. Seen.

## Not desktop

- Claude Code `--dangerously-skip-permissions`: refuses root unless `IS_SANDBOX=1`. mttyd sets it in every window that it starts. Seen in the repo.
- Homebrew, `makepkg`, `yay`, `paru`: refuse root. Likely.
- PostgreSQL (`postgres`, `initdb`), Elasticsearch, `mysqld` (without `--user`): refuse root. Likely.
- Unreal Engine dedicated server: refuses root. Seen.
- `pip`, Jupyter, Composer: warn. Likely. Nix single-user install: refuses root. Likely.

## What `mtty-as-user` gives

- A user with a home folder and the same files as root where the program needs them. Done: the app sets `/` to 0755 at each start.
- `sudo` that works: done (setuid at `execve` in `packages/fastroot/translate.c`).
- A desktop session of that user: X auth and `XDG_RUNTIME_DIR` must belong to the user, or the program cannot open the screen.
- One entry point for the agent too: done (`mtty-as-user <program>`, a line in the agent notes). Open: a desktop session of the user.

## Run one program as a normal user

`mtty-as-user [program]` (`mttyd/mtty-as-user.sh`, installed by mttyd). Root stays the default.
It makes `/` 0755, adds the user `user` (uid 1000), gives `sudo` its setuid bit back and a `NOPASSWD` rule (one for each user name it ran with), then runs the program
with `runuser`. With no program: a login shell of the user. fastroot honors the setuid bit at `execve` and gives the loader the
`RUNPATH` folders, so `sudo` works (it failed before, also for root). Seen in the Dev app with the test shim.

- The program writes in `/home/user` and cannot read root-only files. Open a repo to it with `chmod -R a+rwX`.
