#!/bin/sh
# Packs the Claude Code chats of this Termux session for the Linux system inside MeowTTY, so `claude --resume` works there.
# Output: ~/storage/downloads/meowtty-sessions.tar.gz. In MeowTTY: Files, System, the folder /root, Import, Unpack.
#
# A chat is a .jsonl file in ~/.claude/projects/<slug>/. The slug is the working folder with "/" and "." turned into "-". The folders have
# other paths inside MeowTTY, so the slugs change, and so do the paths inside each file (the History and the resume read the folder
# from the file). Run it again for newer chats; the import replaces files with the same name.
set -eu
OUT=${OUT:-$HOME/storage/downloads/meowtty-sessions.tar.gz}
S=$(mktemp -d)
trap 'rm -rf "$S"' EXIT
P=$HOME/.claude/projects
T=$(printf '%s' "$HOME" | tr '/.' '--')

move() { # <termux slug> <meowtty slug>
  [ -d "$P/$1" ] || return 0
  d="$S/.claude/projects/$2"; mkdir -p "$d"
  for f in "$P/$1"/*; do
    case "$f" in
      */memory) ;; # the memory has its own sync
      *.jsonl) sed -e "s|$HOME/projects/Purrminal|/root/projects/MeowTTY|g" -e "s|$HOME/QuickBuds|/root/projects/QuickBuds|g" -e "s|$HOME|/root|g" "$f" > "$d/${f##*/}" ;;
      *) cp -r "$f" "$d/" ;;
    esac
  done
}
move "$T" -root
move "$T-projects" -root-projects
move "$T-projects-Purrminal" -root-projects-MeowTTY
move "$T-QuickBuds" -root-projects-QuickBuds

mkdir -p "$(dirname "$OUT")"
tar -czf "$OUT" -C "$S" .
ls -la "$OUT"
