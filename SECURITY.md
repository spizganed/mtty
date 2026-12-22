# Security policy

## Report a problem

Report a security problem in private. Use [GitHub private vulnerability reporting](https://github.com/spizganed/mtty/security/advisories/new) of this repo. Do not open a public issue.

Give the version (About, in the app), the steps, and what an attacker gains. You get an answer in 7 days.

## What is in scope

- **mttyd** listens on a socket in the private files of the app, and on `127.0.0.1`. The app uses only the socket. Each connection needs the token in `~/.config/mtty/token`. Another app on the phone cannot read that file.
- **The desktop** helper and the VNC fallback need the secret in `~/.config/mtty/desktop-token`.
- **The app** exports three components: the launcher activity (it checks its extras), the share target, and the documents provider (only for the system Files app). Its Android backup is off, because the agent logins are in the app data.
- **Updates** come only from GitHub releases of `spizganed/mtty`, over https.
- **Shared logs** pass through a filter that removes keys and tokens (`Logs.kt`).

## What is out of scope

- A program that you install in the Linux system. It runs with the rights of the system, not of the phone.
- A phone with root or a debugger that already has access to the app data.
