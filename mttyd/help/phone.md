# phone: reach the phone from the Linux system

`mtty-api <command>` asks the app. It waits for one answer (20 s; `dialog` 5 min). Exit 3: the app did not answer.
- `clipboard-get`, `clipboard-set [text]` (no text: reads stdin)
- `speak <text>`: reads the text aloud with the Android voice. No text: stops the speech.
- `toast <text>`, `vibrate`
- `notify <title> [text]`: a notification. Use it when a long job ends and the user can be away.
- `dialog <question>` (prints yes or no), `dialog --text <question>` (a typed answer), `dialog --choice a,b,c <question>` (up to 3 options): asks the user in a notification. No answer: exit 1.
- `battery`, `network`, `location`
- `open <url>`: opens a link or a page on the phone.
- `share <file>`, `share-text [text]`: the Android share sheet.
- `mcp`: the same calls as MCP tools on stdio (or HTTP `POST /mcp`). mtty gives this server to Claude Code and the ACP agents: as an agent, use the tools of the server `phone`.

Phone storage: `/sdcard` and `/storage` exist only when the user turned on Settings, Phone access, "Agents can use phone storage". Without it, ask the user to turn it on; do not look for another path.
Images in a reply: put `![description](path)` on its own line; the chat shows the file.
