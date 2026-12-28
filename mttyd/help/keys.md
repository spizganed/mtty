# keys: API keys and SSH keys of the user

The user keeps keys in mtty (Settings, Keys). You see their names, and use a key without reading it.
- With the MCP server `mtty`: the tool `key` (`action`: `list` or `use`, `name`) and the tool `ask_secret` (`name`, `why`). From a shell: `mtty-key list`, `mtty-key use <name>`, `mtty-key ask <name> [why]`.
- `use` and `ask` give the path of a file with the key. Use it inside a command: `curl -H "Authorization: Bearer $(cat <path>)" ...`. `mtty-key` prints only the path on stdout: `$(cat "$(mtty-key use OPENAI_API_KEY)")`.
- Never print a key, never write it into a file of a project, a commit or a chat. The file is gone in an hour: call `use` again.
- You need a key that is not in the list: ask for it with `ask_secret`, not in the chat. The user types it into a box of the app. It waits up to 5 minutes. The user can say no: do not ask again for the same thing.
- SSH keys: `ssh`, `git` and `ssh-add -l` find them by themselves (`SSH_AUTH_SOCK` is `~/.config/mtty/ssh-agent.sock`). The key stays in the app and gives only signatures. For some keys the app asks the user at each use: tell them that you wait. Other commands of an SSH agent (add, remove, lock) do not work.
- mtty must run: with the app closed, there are no keys.
- This keeps keys out of chats and logs. It is no wall against a malicious program: everything in this Linux system has the rights of mtty.
