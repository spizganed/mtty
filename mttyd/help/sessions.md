# sessions: other windows, other agents, scheduled chats

- `$MTTY_SESSION` is the id of your own session. Give it to a script or an agent that must reach you.
- `mtty-screen list` names the sessions. `mtty-screen <session>` prints a screen (no session: your own). `mtty-screen last <session>`: the output and exit code of its last command.
- Hand work to another installed, signed-in agent: `claude -p "task"`, `pi -p "task"`, `opencode run "task"`, `codex exec "task"`. Say in your reply what you started.
- A chat runs in chat only (no terminal) or in a terminal window. The user switches with the Terminal button and the chat button; the conversation continues.
- Scheduled chats: Settings, Scheduled chats starts a chat with a prompt at set times (once, daily, weekdays, every n hours). The list is `~/.config/mtty/schedules.json`. With the app closed, an alarm of the app starts them (exact with the Android permission "Alarms and reminders", else some minutes late). After a phone restart, open mtty once.
- History lists earlier chats of every agent; the user resumes them there.
