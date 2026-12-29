# Contributing to mtty

Thanks for helping. Bug reports with logs help the most. Code is welcome too.

## Report a bug

Open an [issue](https://github.com/spizganed/mtty/issues) with the Bug form. Give:

1. The mtty version (Settings, Update mtty), the phone and the Android version.
2. The agent and the mode: chat only (no terminal), or a terminal window (opened from the Terminal shortcut of the menu drawer).
3. What happens, and what you expected.
4. The log: Settings, Check & logs, Logs (**Share logs**). The app removes keys and tokens from the file. Read it before you attach it: it can still hold file names and project names.

## Build and test

[BUILD.md](BUILD.md) builds the app from a clean clone and runs the tests.

## Where things are

- [ARCHITECTURE.md](ARCHITECTURE.md): the parts, how they connect, and why.
- [CODEMAP.md](CODEMAP.md): where to change what in the big files.
- [PROTOCOL.md](PROTOCOL.md): the messages between the app and mttyd.
- [HARNESSES.md](HARNESSES.md): what each agent can do, and how to give every agent the same features.
- [DESIGN.md](DESIGN.md): the look, what never to do, and the words.

The terminal core (`packages/term/`), sidepod (`packages/sidepod/`) and agentADB (`packages/agentADB/`) live in this repo. Send changes here. The standalone sidepod and agentADB repos are read-only mirrors.

## Rules that matter

- **One change for every agent.** A chat feature works for each agent that can have it (see HARNESSES.md), in chat only and in the terminal. Say which agents you tested.
- **Docs change with the code.** A new message goes into PROTOCOL.md. A change of structure goes into ARCHITECTURE.md in the same commit. Docs say what is true now: no history.
- **No literal colors, sizes or durations in a screen.** Use the tokens in `packages/kit` (DESIGN.md names them). Touch targets are 48 dp or more. Every state change animates.
- **Tests for logic that can break.** mttyd (`mttyd-go/`) has tests in the `_test.go` files (`CGO_ENABLED=0 go test -C mttyd-go ./...`). A bug fix gets a test that fails without the fix.
- **Plain English** in docs, comments and commit messages: short sentences, active voice, one term for one thing.
- **No new dependency** when a few lines do the job.
- **No outside code.** Do not copy code from other projects into mtty, also not code under a permissive license. Write new code from the public specifications (for example the xterm documentation, vt100.net, the Unicode standard), and name the specification in a comment.

## Pull requests

Fork, branch from `main`, and keep one change in each pull request. Say what you tested, on which phone and with which agents.

## License of your contribution

mtty is under the AGPL-3.0 with the conditions of [NOTICE](../NOTICE). You keep your copyright.
