#!/bin/sh
# Puts the mtty sync daemon (arm64 Linux) into the APK assets: app/src/main/assets/mtty-sync. The APK zip compresses it
# (aapt would unpack a .gz name anyway).
# Source: the public release of github.com/spizganed/mtty-sync (a plain download, no account), or a local build with
# MTTY_SYNC_BIN=/path/to/mtty-sync. Run it before a build, and after a new mtty sync release.
set -eu
TAG=v0.2.0
OUT=$(cd "$(dirname "$0")/.." && pwd)/app/src/main/assets/mtty-sync
if [ -n "${MTTY_SYNC_BIN:-}" ]; then
  cp "$MTTY_SYNC_BIN" "$OUT"
else
  curl -fsSL "https://github.com/spizganed/mtty-sync/releases/download/$TAG/mtty-sync-linux-arm64.gz" | gunzip -c > "$OUT"
fi
chmod 755 "$OUT"
ls -l "$OUT"
