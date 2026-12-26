# sessions: other windows, other agents, scheduled chats

- `$MTTY_SESSION` is the id of your own session. Give it to a script or an agent that must reach you.
- `mtty-screen list` names the sessions. `mtty-screen <session>` prints a screen (no session: your own). `mtty-screen last <session>`: the output and exit code of its last command.
- Hand work to another installed, signed-in agent with `mtty-delegate <agent> [--role "Title"] [--model M] [--effort E] [--cwd DIR] [--bg] "<task>"` (claude, codex, opencode, antigravity, pi, pimono, hermes). The user sees its live steps in the subagent view.
- An agent CLI with no screen (`claude -p`, `agy -p`, `codex exec`) is refused in Claude Code chats (`mttyd helper-guard`): the user could neither see nor stop it.
- Background delegates (`--bg`) auto-notify the parent session when they finish (with the result, or path if truncated) or enter the `waiting` state (permission prompt). Manage delegates from the CLI with `mtty-delegate list [--all]`, `status <id>`, `result <id>`, `wait <id> [--timeout S]`, and `stop <id>`, or via the `phone` MCP tools `delegate`, `delegate_status`, `delegate_result`, and `delegate_wait`.
- Background subagent permissions: when a background subagent needs tool approval, mtty shows a permission card in the chat (with the subagent label, tool, command, and reason) and sends a notification with Allow/Deny actions. An optional auto-deny timeout (off by default) in Settings denies unanswered subagent requests automatically after the configured minutes.
- A chat runs either in chat only (no terminal) or as a plain terminal window. The Terminal button in a chat opens a shell in that folder; the chat stays chat only.
- Scheduled chats: Settings, Chats and alerts, Scheduled chats starts a chat with a prompt at set times (once, daily, weekdays, every n hours). The list is `~/.config/mtty/schedules.json`. With the app closed, an alarm of the app starts them (exact with the Android permission "Alarms and reminders", else some minutes late). After a phone restart, open mtty once.
- The Chats page lists every chat of every agent. A chat that is not in use sleeps; a tap wakes it.
