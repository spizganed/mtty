#!/bin/sh
# Puts the mtty sync daemon (arm64 Linux) into the APK assets: app/src/main/assets/mtty-sync. The APK zip compresses it
# (aapt would unpack a .gz name anyway).
# Source: the release of github.com/spizganed/mtty-sync (private: needs gh with access), or a local build with
# MTTY_SYNC_BIN=/path/to/mtty-sync. Run it before a build, and after a new mtty sync release.
set -eu
TAG=v0.1.0
OUT=$(cd "$(dirname "$0")/.." && pwd)/app/src/main/assets/mtty-sync
if [ -n "${MTTY_SYNC_BIN:-}" ]; then
  cp "$MTTY_SYNC_BIN" "$OUT"
else
  T=$(mktemp -d)
  gh release download "$TAG" -R spizganed/mtty-sync -p mtty-sync-linux-arm64.gz -D "$T"
  gunzip -c "$T/mtty-sync-linux-arm64.gz" > "$OUT"
  rm -rf "$T"
fi
ls -l "$OUT"
