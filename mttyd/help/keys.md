# keys: use the keys of the user without reading them

The user keeps API keys, logins, files and SSH keys in mtty (Settings, Keys). You see names and variables, never a value.
- The list: the MCP tool `key`, or `mtty-key list`. `[key NAME]` in a message or in an output is such a key.
- Use one: `mtty-key run [--direct] <name> [<name>...] -- <command> [args]`. The command gets the variables of the list. A file field gives the path of a private file that is there only while the command runs. In the output each secret value becomes `[key NAME]`, also in base64, URL and JSON form. The exit code, signals, stdin and the folder stay as they are.
- Web requests to known hosts get a placeholder (`mtty_key_...`) and a per-run HTTPS proxy in the app (`HTTPS_PROXY` and a temporary CA bundle, for that command only): the real key never enters Linux. Use `--direct` before the names when a tool ignores proxy variables; if `HTTPS_PROXY` is already set, `mtty-key` runs direct and says so on stderr.
- The shell in which you type does not have the variables, only the command after `--`. Put a line that needs them into `sh -c` with single quotes:
  - An API: `mtty-key run OPENAI_API_KEY -- sh -c 'curl -H "Authorization: Bearer $OPENAI_API_KEY" https://api.openai.com/v1/models'`
  - Sign an APK: `mtty-key run "App signing" -- sh -c 'apksigner sign --ks "$KEYSTORE_FILE" --ks-key-alias "$KEY_ALIAS" --ks-pass env:KEYSTORE_PASSWORD --key-pass env:KEY_PASSWORD app.apk'`. Take the names from the list.
  - A database: `mtty-key run "My database" -- sh -c 'psql "$DATABASE_URL" -c "select 1"'`
  - A server: use the same line as the `command` of a service only when the user is there: a key can ask them at each start.
- You need a key that is not in the list: ask with the tool `ask_secret` (`name`, `why`, `fields`: labels, or one service like AWS) or `mtty-key ask <name> [why] [--field <label>]...`, never in the chat. The user types it into a box of the app, for at most 5 minutes. You get the name. If they say no, do not ask again for the same thing.
- git over https: git finds a login of the user by itself in a fetch, a push or a clone (the helper `git-credential-mtty`, after the helpers of the user). `git credential fill` gets nothing.
- SSH: `ssh`, `git` and `ssh-add -l` find the keys by themselves (`SSH_AUTH_SOCK` is `~/.config/mtty/ssh-agent.sock`). The app gives only signatures.
- Some keys ask the user at each use: say that you wait. With the app closed, there are no keys.
- You cannot import or export keys: the user does that in Settings, Keys.
- Do not try to get a value out: no file of it, no other coding, no part of it. This keeps keys out of chats and logs. SSH keys and web requests through the mtty proxy never leave the app; direct keys and files are no wall against a malicious program because everything in this Linux system has the rights of mtty.
