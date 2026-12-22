# Privacy

mtty has no telemetry. It has no account, no analytics and no ads. The app sends nothing to the author.

## What leaves the phone

- **Agents.** Claude Code, Codex and the other agents talk to their own services with your own logins. That traffic is between you and the maker of the agent.
- **Updates.** "Check for Updates on Start" asks GitHub for the release list at most every 6 hours. It sends no other data. You can turn it off in Settings, About mtty. The Beta update channel reads the same list.
- **Downloads.** Installing a Linux system, an agent or a tool downloads files from their public servers (for example GitHub, the Ubuntu mirrors, npm).
- **Sync.** mtty sync (repos and agent data) sends folders only to the devices that you pair. Sync runs on Wi-Fi by default.
- **Tailscale.** When you turn it on, it talks to the Tailscale servers with your account.
- **Voice input.** Dictation and voice mode use the speech service of Android. It turns your voice into text and can send the audio to its maker.
- **Offline Read Aloud.** Doosha runs in the Linux system. For a Piper or VITS voice, Settings, Chats and alerts, Voice downloads the sherpa-onnx package from npm. The text of a reply does not leave the phone.

## What stays on the phone

Chats, logins, keys and settings live in the app data. Android backup of the app is off. "Backup and restore" makes a file that you keep. Give it a passphrase to encrypt it; a plain backup has none.

## Logs

"Share Logs" makes one file for a bug report. It removes keys, tokens, passwords in links and private keys. Read the file before you send it.
