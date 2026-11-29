# Contributing to mtty

Thanks for helping. Bug reports with logs help the most. Code is welcome too.

## Report a bug

Open an [issue](https://github.com/spizganed/mtty/issues) with the Bug form. Give:

1. The mtty version (Settings, About mtty), the phone and the Android version.
2. The agent and the mode: chat only (no terminal), or a terminal window (Switch to Terminal in the More menu of the chat).
3. What happens, and what you expected.
4. The log: Settings, Errors and logs, Share Logs. The app removes keys and tokens from the file. Read it before you attach it: it can still hold file names and project names.

## Build and test

[BUILD.md](BUILD.md) builds the app from a clean clone and runs the tests.

## Where things are

- [ARCHITECTURE.md](ARCHITECTURE.md): the parts, how they connect, and why.
- [CODEMAP.md](CODEMAP.md): where to change what in the big files.
- [PROTOCOL.md](PROTOCOL.md): the messages between the app and mttyd.
- [HARNESSES.md](HARNESSES.md): what each agent can do, and how to give every agent the same features.
- [DESIGN.md](DESIGN.md): the theme tokens and the UI rules.

The terminal core (`term/`, [mtty-term](https://github.com/spizganed/mtty-term)) and fastroot (`tools/fastroot/`, [fastroot](https://github.com/spizganed/fastroot)) are separate repos. Send a change to them there.

## Rules that matter

- **One change for every agent.** A chat feature works for each agent that can have it (see HARNESSES.md), in chat only and in the terminal. Say which agents you tested.
- **Docs change with the code.** A new message goes into PROTOCOL.md. A change of structure goes into ARCHITECTURE.md in the same commit. Docs say what is true now: no history.
- **No literal colors, sizes or durations in a screen.** Use the tokens of DESIGN.md. Touch targets are 48 dp or more. Every state change animates.
- **Tests for logic that can break.** mttyd has a `*.test.js` beside each pure module. A bug fix gets a test that fails without the fix.
- **Plain English** in docs, comments and commit messages: short sentences, active voice, one term for one thing.
- **No new dependency** when a few lines do the job.
- **No outside code.** Do not copy code from other projects into mtty, also not code under a permissive license. Write new code from the public specifications (for example the xterm documentation, vt100.net, the Unicode standard), and name the specification in a comment.

## Pull requests

Fork, branch from `main`, and keep one change in each pull request. Say what you tested, on which phone and with which agents.

## License of your contribution

mtty is under the AGPL-3.0 with the conditions of [NOTICE](../NOTICE). Before the owner merges your pull request, you must agree to the [Contributor License Agreement](CLA.md). Tick the box in the pull request template. You keep your copyright.
