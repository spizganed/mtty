# mtty

A Linux computer in your pocket, with a chat for AI coding agents. This file lists the words the user sees. Code can use other names inside.

## Language

**Chat**:
A conversation with an AI coding agent, shown as messages.
_Avoid_: session, thread

**Terminal**:
A shell window in a Linux system.
_Avoid_: session, console

**Agent**:
An AI coding program that works in a workspace, for example Claude Code, Codex or OpenCode.
_Avoid_: bot, assistant

**Account**:
One login of one agent. Two Claude logins are two accounts.
_Avoid_: profile, user

**Workspace**:
A folder that holds a git repo. A chat and a terminal start in one.
_Avoid_: project

**Worktree**:
A workspace made from a parent workspace so two chats can use two branches of one repo.
_Avoid_: copy, clone

**Linux system**:
The installed Linux userland: Ubuntu. A phone can hold an older one (Debian, Fedora, Arch) beside it; the user picks the active one in Settings only.
_Avoid_: distro, userland, container

**Engine**:
The program that runs a Linux system on Android: fastroot.
_Avoid_: runtime, emulator

**Terminal core**:
The part of the app that reads terminal output and keeps the screen state: libghostty-vt (`packages/term/`).
_Avoid_: engine, emulator

**User**:
The Linux user that runs programs: root (default) or a normal user.
_Avoid_: account

**Module**:
An optional feature the user adds with one tap, for example the desktop.
_Avoid_: plugin, add-on

**Phone storage**:
The shared Android storage. Agents cannot use it unless the user turns it on.
_Avoid_: sdcard, external storage
