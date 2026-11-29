#!/bin/sh
# Puts the mtty sync daemon (arm64 Linux) into the APK assets: app/src/main/assets/mtty-sync. The APK zip compresses it
# (aapt would unpack a .gz name anyway).
# Source: the public release of github.com/spizganed/mtty-sync (a plain download, no account), or a local build with
# MTTY_SYNC_BIN=/path/to/mtty-sync. Run it before a build, and after a new mtty sync release.
# SUM is the sha256 of the .gz of TAG (the SHA256SUMS file of the release has it). Change both together.
set -eu
TAG=v0.3.2
SUM=3abcf32f367b4e861556d6c684e4265371ecedf08027292a25a97d8177de734b
OUT=$(cd "$(dirname "$0")/.." && pwd)/app/src/main/assets/mtty-sync
if [ -n "${MTTY_SYNC_BIN:-}" ]; then
  cp "$MTTY_SYNC_BIN" "$OUT"
else
  W=$(mktemp -d)
  curl -fsSL "https://github.com/spizganed/mtty-sync/releases/download/$TAG/mtty-sync-linux-arm64.gz" -o "$W/m.gz"
  echo "$SUM  $W/m.gz" | sha256sum -c --quiet
  gunzip -c "$W/m.gz" > "$OUT"
  rm -rf "$W"
fi
chmod 755 "$OUT"
ls -l "$OUT"
