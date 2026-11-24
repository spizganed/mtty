# Privacy

mtty has no telemetry. It has no account, no analytics and no ads. The app sends nothing to the author.

## What leaves the phone

- **Agents.** Claude Code, Codex and the other agents talk to their own services with your own logins. That traffic is between you and the maker of the agent.
- **Updates.** "Check for Updates on Start" asks GitHub for the release list at most every 6 hours. It sends no other data. You can turn it off in About.
- **Downloads.** Installing a Linux system, an agent or a tool downloads files from their public servers (for example GitHub, the Ubuntu mirrors, npm).
- **Sync.** Syncthing and mtty sync send folders only to the devices that you pair. Sync runs on Wi-Fi by default.

## What stays on the phone

Chats, logins, keys and settings live in the app data. Android backup of the app is off. "Backup and restore" makes a file that you keep. Encrypt it with a password.

## Logs

"Share Logs" makes one file for a bug report. It removes keys, tokens, passwords in links and private keys. Read the file before you send it.
