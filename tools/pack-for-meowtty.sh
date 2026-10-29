#!/bin/sh
# Packs the Claude Code setup and the projects of this Termux session for the Linux system inside MeowTTY.
# Output: ~/storage/downloads/meowtty-move.tar.gz. In MeowTTY open Files, System, the folder /root, tap Import and
# choose the archive, then Unpack. The paths inside the archive are relative to /root.
#
# Claude Code stores memory in ~/.claude/projects/<slug>/memory. The slug is the working folder with "/" turned
# and "." into "-", and the folders have other paths inside MeowTTY (/root/projects/<name>), so the slugs change here.
set -eu
OUT=${OUT:-$HOME/storage/downloads/meowtty-move.tar.gz}
S=$(mktemp -d)
trap 'rm -rf "$S"' EXIT
P=$HOME/.claude/projects
T=$(printf '%s' "$HOME" | tr '/.' '--')   # -data-data-com-termux-files-home: Claude Code turns "/" and "." into "-"

mkdir -p "$S/.claude/projects" "$S/projects"
cp -L "$HOME/.claude/CLAUDE.md" "$S/.claude/CLAUDE.md"
for skill in asd-ste100 audit-repo audit-ui ooga-bogga ui-ux yagni; do cp -rL "$HOME/.claude/skills/$skill" "$S/.claude/skills-tmp-$skill"; done
mkdir "$S/.claude/skills"; for d in "$S"/.claude/skills-tmp-*; do mv "$d" "$S/.claude/skills/${d##*/skills-tmp-}"; done
cp -rL "$HOME/claude-config" "$S/claude-config"; rm -rf "$S/claude-config/.stfolder" "$S/claude-config/.stignore" "$S/claude-config/.git"

# memory: Termux slug -> MeowTTY slug
mem() { [ -d "$P/$1/memory" ] && { mkdir -p "$S/.claude/projects/$2"; cp -rL "$P/$1/memory" "$S/.claude/projects/$2/memory"; }; true; }
mem "$T" -root
mem "$T-projects" -root-projects
mem "$T-projects-Purrminal" -root-projects-Purrminal
mem "$T-QuickBuds" -root-projects-QuickBuds

# projects, without build output
COPY='--exclude=./build --exclude=./app/build --exclude=./.gradle --exclude=./target --exclude=./node_modules --exclude=./local.properties'
for pair in "$HOME/projects/Purrminal:Purrminal" "$HOME/projects/litterboxADB:litterboxADB" "$HOME/QuickBuds:QuickBuds"; do
  src=${pair%%:*}; dst=${pair##*:}
  mkdir -p "$S/projects/$dst"
  # shellcheck disable=SC2086
  tar -c -C "$src" $COPY --exclude=./local/spike-egui --exclude=./desktop/target --exclude=./desktop-egui/target . | tar -x -C "$S/projects/$dst"
done

mkdir -p "$(dirname "$OUT")"
tar -czf "$OUT" -C "$S" .
ls -la "$OUT"
