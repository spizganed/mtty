# Privacy

mtty has no telemetry. It has no account, no analytics and no ads. The app sends nothing to the author.

## What leaves the phone

- **mtty Remote** (off by default). The phone serves a page to the PCs that you pair, on your own network or over Tailscale. Tailscale encrypts it. On plain Wi-Fi it is not encrypted. No server of ours is between them.
- **Agents.** Claude Code, Codex and the other agents talk to their own services with your own logins. That traffic is between you and the maker of the agent.
- **Updates.** "Check for Updates" asks GitHub for the release list when the app comes to the front, at most every 30 minutes. It sends no other data. You can turn it off in Settings, Updates. The Beta update channel reads the same list.
- **Downloads.** Installing a Linux system, an agent, a tool or the speech models downloads files from their public servers (for example GitHub, the Ubuntu mirrors, npm, Hugging Face). Settings, Voice and voice mode ask Hugging Face for a newer voice. The list of models and their prices comes from models.dev.
- **Tailscale.** When you turn it on, it talks to the Tailscale servers with your account.
- **Voice log.** Off by default (Settings, Voice). It keeps the words of your spoken turns, their times and the loudness of the microphone, no sound, in `~/.config/mtty/voice-log.jsonl` on the phone. mtty sends it nowhere.
- **Voice.** With the speech models on the phone, dictation and voice mode work on the phone: your voice is not sent anywhere. Without them, dictation uses the speech service of Android, which can send the audio to its maker.

## What stays on the phone

Chats, logins, keys and settings live in the app data. Android backup of the app is off. "Backup" makes a file that you keep. Give it a passphrase to encrypt it; a plain backup has none.

**Keys** (Settings, Keys). mtty keeps API keys and SSH keys encrypted with a key of the Android key store. It sends them nowhere. An agent that uses an API key gets a file in Linux that is deleted after about an hour (when mtty is not running then, at its next start), and it can read that file. SSH keys stay in the app: agents get signatures only. This keeps keys out of chats and logs. It does not stop a malicious program: everything in Linux has the rights of mtty. A backup holds these keys only when it has a password.

## Logs

"Share logs" (in Settings, Check & logs, Logs) makes one file for a bug report. It removes keys, tokens, passwords in links and private keys. Read the file before you send it.
