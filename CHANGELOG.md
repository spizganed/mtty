# Changelog

Each release has one section, newest first. `scripts/release.sh` takes the section of the version in `VERSION` as the
release notes on GitHub, and the in-app updater shows them. Write what changes for the user, in short lines.
Nightly builds have no section: their notes are the commit subjects (`docs/RELEASES.md`).

## Next

- Changes: see the git changes of a project, with a diff of each file. Stage, unstage or revert a file or one change.
- The file viewer finds text, goes to a line, wraps lines, shows JSON pretty, shows images and can edit a small file.
- Files: breadcrumbs, sort, hidden files, a filter, recent files and git marks.
- Edit cards in a chat show their change as a diff.
- Update channels: Stable and Nightly.
- Fixed: a scheduled chat-only chat never got its prompt.

## 1.0.1

- Fixed: the chat crashed when a late message line met a queued message.
- Messages that wait in the queue now survive a crash or restart of the app.
- Hermes sign-in: key prompts, choices and long model lists now work on the sign-in page. The page names the model and provider that Hermes uses.
- A cancelled sign-in no longer says "Signed In".
- Chat errors of Hermes, Antigravity, Cursor, Grok and DeepSeek now show their cause, not only "Internal error".
- No more false "No answer from the service" while a tool runs.
- A message that the agent never took says so.
- The subagent screen has its back button on the leading side.

## 1.0.0

- The first public release.
