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
# Whole folders with their dot files: Syncthing needs .stfolder and .stignore in each folder it syncs.
cp -rL "$HOME/.claude/skills" "$S/.claude/skills"
cp -rL "$HOME/claude-config" "$S/claude-config"

# memory: Termux slug -> MeowTTY slug
mem() { [ -d "$P/$1/memory" ] && { mkdir -p "$S/.claude/projects/$2"; cp -rL "$P/$1/memory" "$S/.claude/projects/$2/memory"; }; true; }
mem "$T" -root
mem "$T-projects" -root-projects
mem "$T-projects-Purrminal" -root-projects-MeowTTY
mem "$T-QuickBuds" -root-projects-QuickBuds

# projects, without build output
COPY='--exclude=./build --exclude=./app/build --exclude=./.gradle --exclude=./target --exclude=./local.properties'
for pair in "$HOME/projects/Purrminal:MeowTTY" "$HOME/projects/whiskerADB:whiskerADB" "$HOME/projects/whiskerADB-meowtty:whiskerADB-meowtty" "$HOME/QuickBuds:QuickBuds"; do
  src=${pair%%:*}; dst=${pair##*:}
  mkdir -p "$S/projects/$dst"
  # shellcheck disable=SC2086
  tar -c -C "$src" $COPY --exclude=./local/spike-egui --exclude=./desktop/target --exclude=./desktop-egui/target . | tar -x -C "$S/projects/$dst"
done

# QuickBuds/local has a 650 MB spike folder that is not packed. Ignore it here, or Syncthing downloads it again.
[ -f "$S/projects/QuickBuds/local/.stignore" ] && echo "/spike-egui" >> "$S/projects/QuickBuds/local/.stignore"

# WITH_SYNCTHING=1: the identity, config and index of Syncthing in Termux, with the folder paths of MeowTTY.
# Stop Syncthing in Termux first (sv down syncthing). The folder ids stay: the other machines know them.
if [ "${WITH_SYNCTHING:-0}" = 1 ]; then
  ST=$HOME/.local/state/syncthing
  mkdir -p "$S/.config/syncthing"
  cp "$ST/cert.pem" "$ST/key.pem" "$ST/https-cert.pem" "$ST/https-key.pem" "$S/.config/syncthing/"
  cp -r "$ST/index-v2" "$S/.config/syncthing/index-v2"
  python3 - "$ST/config.xml" "$S/.config/syncthing/config.xml" <<'PY'
import re, sys
paths = {
    "claude-config": "/root/claude-config",
    "claude-skills": "/root/.claude/skills",
    "meowtty-memory": "/root/.claude/projects/-root-projects-MeowTTY/memory",
    "purrminal-repo": "/root/projects/MeowTTY",
    "qb-local": "/root/projects/QuickBuds/local",
    "qb-memory": "/root/.claude/projects/-root-projects-QuickBuds/memory",
    "qb-repo": "/root/projects/QuickBuds",
}
xml = open(sys.argv[1]).read()
def fix(m):
    tag = m.group(0)
    fid = re.search(r'\bid="([^"]*)"', tag).group(1)
    return re.sub(r'\bpath="[^"]*"', 'path="%s"' % paths[fid], tag, 1) if fid in paths else tag
open(sys.argv[2], "w").write(re.sub(r"<folder [^>]*>", fix, xml))
PY
fi

mkdir -p "$(dirname "$OUT")"
tar -czf "$OUT" -C "$S" .
ls -la "$OUT"
