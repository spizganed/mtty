#!/bin/sh
# Packs only the files of this Termux session that changed since the last full pack (the file meowtty-move.tar.gz), for the same
# folders as pack-for-meowtty.sh, with the same new paths. Output: ~/storage/downloads/meowtty-delta.tar.gz.
# In MeowTTY: Files, System, the folder /root: delete .claude/projects/-root/memory once (it was a copy), then Import, Unpack. Use it only while nobody edited those files inside the app:
# the import replaces files with the same name.
set -eu
REF=${REF:-$HOME/storage/downloads/meowtty-move.tar.gz}
OUT=${OUT:-$HOME/storage/downloads/meowtty-delta.tar.gz}
SINCE=$(date -r "$REF" '+%Y-%m-%d %H:%M:%S')
T=$(printf '%s' "$HOME" | tr '/.' '--')
S=$(mktemp -d)
trap 'rm -rf "$S"' EXIT
cd "$HOME"
# Sessions started in /root use the memory folder -root. It is a link to the synced QuickBuds memory, not a second copy.
mkdir -p "$S/.claude/projects/-root"
ln -s ../-root-projects-QuickBuds/memory "$S/.claude/projects/-root/memory"
# --transform renames the folders; -h follows the memory link. Build output stays out, as in the full pack.
tar -ch -f "$S/delta.tar" --newer-mtime="$SINCE" \
  --exclude='./projects/Purrminal/build' --exclude='./projects/Purrminal/app/build' --exclude='./projects/Purrminal/.gradle' --exclude='./projects/Purrminal/local.properties' \
  --exclude='./QuickBuds/local/spike-egui' --exclude='./QuickBuds/desktop/target' --exclude='./QuickBuds/desktop-egui/target' --exclude='./QuickBuds/app/build' --exclude='./QuickBuds/.gradle' \
  --transform='s,^\./projects/Purrminal,./projects/MeowTTY,' \
  --transform='s,^\./QuickBuds,./projects/QuickBuds,' \
  --transform="s,^\./.claude/projects/$T-projects-Purrminal/memory,./.claude/projects/-root-projects-MeowTTY/memory," \
  --transform="s,^\./.claude/projects/$T-QuickBuds/memory,./.claude/projects/-root-projects-QuickBuds/memory," \
  ./projects/Purrminal ./projects/whiskerADB ./projects/whiskerADB-meowtty ./QuickBuds ./claude-config ./.claude/skills \
  ./.claude/projects/$T-projects-Purrminal/memory ./.claude/projects/$T-QuickBuds/memory
tar -r -f "$S/delta.tar" -C "$S" .claude
gzip -c "$S/delta.tar" > "$OUT"
ls -la "$OUT"
