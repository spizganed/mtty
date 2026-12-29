# Privacy

mtty has no telemetry. It has no account, no analytics and no ads. The app sends nothing to the author.

## What leaves the phone

- **mtty Remote** (off by default). The phone serves a page to the PCs that you pair, on your own network or over Tailscale. It is encrypted: by Tailscale, or with a certificate that mtty makes on the phone. The browser warns about that one once. No server of ours is between them.
- **Agents.** Claude Code, Codex and the other agents talk to their own services with your own logins. That traffic is between you and the maker of the agent.
- **Updates.** "Check for Updates" asks GitHub for the release list when the app comes to the front, at most every 30 minutes. It sends no other data. You can turn it off in Settings, Update mtty. The Beta update channel reads the same list.
- **Downloads.** Installing Ubuntu, an agent, a tool or the speech models downloads files from their public servers (for example GitHub, the Ubuntu mirrors, npm, Hugging Face). Settings, Voice and voice mode ask Hugging Face for a newer voice. The list of models and their prices comes from models.dev.
- **Tailscale.** When you turn it on, it talks to the Tailscale servers with your account.
- **Camera.** Only while you scan the QR code of mtty Remote or take a photo for a message. The scanner reads its picture on the phone and keeps nothing.
- **Voice log.** Off by default (Settings, Voice). It keeps the words of your spoken turns, their times and the loudness of the microphone, no sound, in `~/.config/mtty/voice-log.jsonl` on the phone. mtty sends it nowhere.
- **Voice on a PC.** In mtty Remote the browser of the PC downloads the speech models from Hugging Face and keeps them. Your voice stays on that PC: the phone gets only the words.
- **Voice.** With the speech models on the phone, dictation and voice mode work on the phone: your voice is not sent anywhere. Without them, dictation uses the speech service of Android, which can send the audio to its maker.

## What stays on the phone

Chats, logins, keys and settings live in the app data. Android backup of the app is off. "Backup" makes a file that you keep. Give it a password to encrypt it; a plain backup has none.

**Keys** (Settings, Keys). mtty keeps your keys, logins, files and SSH keys encrypted with a key of the Android key store. It sends them nowhere. Agents use a key through `mtty-key run` (or the git credential helper): for services with known HTTPS hosts, the command gets a placeholder (`mtty_key_...`) and a per-run HTTPS proxy in the app inserts the real secret only for those hosts, and only where a login belongs (a login header or parameter), strips it from answers, and closes when the command ends. For other keys, files, and `--direct` runs, the app writes one private file that is deleted as soon as the command reads it (and after 10 seconds at most), puts the values into that command only, and masks secret values in its output. SSH keys stay in the app: agents get signatures only. This keeps keys out of chats and logs. For non-proxied keys it does not stop a malicious program: everything in Linux has the rights of mtty. A backup holds these keys only when it has a password.

## Logs

"Share logs" (in Settings, Check & logs, Logs) makes one file for a bug report. It removes keys, tokens, passwords in links and private keys. Read the file before you send it.
