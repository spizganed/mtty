#!/bin/bash
# Builds mtty-ptyhost (host.c with libghostty-vt) for arm64 glibc 2.28 or newer, so it runs in every Linux system of the app
# (Debian, Ubuntu, Fedora, Arch). Output: mttyd/prebuilt/mtty-ptyhost; pack-mttyd.sh puts it into the APK.
# Needs the static library of `tools/libghostty/build.sh host` (its Zig and out-host folder). Runs on the phone (arm64 Linux).
set -euo pipefail
W=${1:-$HOME/.cache/mtty-libghostty}
HERE=$(cd "$(dirname "$0")" && pwd); REPO=$HERE/../..
[ -f "$W/out-host/lib/libghostty-vt.a" ] || bash "$REPO/tools/libghostty/build.sh" host "$W"
export ZIG_GLOBAL_CACHE_DIR=$(mktemp -d "$W/zcache.XXXXXX")
trap 'rm -rf "$ZIG_GLOBAL_CACHE_DIR"' EXIT
OUT=$REPO/mttyd/prebuilt/mtty-ptyhost
"$W/zig/zigp" cc -target aarch64-linux-gnu.2.28 -O2 -Wall -Wextra -Wno-unused-parameter -I "$W/out-host/include" \
  "$HERE/host.c" "$W/out-host/lib/libghostty-vt.a" -Wl,--gc-sections -o "$OUT"
strip --strip-all "$OUT"
# pack-mttyd.sh compares it with host.c: a binary that is older than its source does not go into the APK.
(cd "$HERE" && sha256sum host.c) > "$OUT.src.sha256"
ls -l "$OUT"
