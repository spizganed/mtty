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
- `mcp`: the MCP server `mtty` on stdio (mttyd also serves it over HTTP, `POST /mcp`). Claude Code, pi, Oh My Pi and each agent in chat only have it: use its tools `notify`, `ask_user`, `clipboard`, `device`, `open` (also the share sheet) and `speak` in place of these commands. `toast` and `vibrate` are only commands.

Android lets mtty read the clipboard only while mtty is in front. The location needs the Location permission of mtty, and the user sees a notification that you read it. Read a text aloud only when the user asks to hear it.
The user can turn groups of tools off (Settings, Agent tools). Then the tool is not in your list, and the command answers "The user turned this off in Settings, Agent tools." (exit 13). Do not work around it.
The user may be away from the phone: say what you need from them.

Phone storage: `/sdcard` and `/storage` exist only when the user turned on Settings, Permissions & Access, "Phone Storage". Without it, ask the user to turn it on; do not look for another path.
Images in a reply: put `![description](path)` on its own line, the path absolute or relative to the working folder; the chat shows the file (PNG, JPEG, GIF, WebP).
