#!/bin/sh
# Builds mtty-hook (mtty-hook.c) for the CPU of this machine. Output: mttyd/prebuilt/mtty-hook.
# pack-mttyd.sh runs it on arm64 when gcc exists. The server falls back to `node hook.mjs` when the binary is missing.
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
OUT=$HERE/../../mttyd/prebuilt/mtty-hook
gcc -O2 -Wall -Wextra "$HERE/mtty-hook.c" -o "$OUT"
strip --strip-all "$OUT"
ls -l "$OUT"
