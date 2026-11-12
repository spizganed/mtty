#!/bin/sh
# Module: whiskerADB (the command pp). Lets your agents tap, read the screen and test Android apps on this phone, on a second hidden screen.
# Safe to run again: it updates an old copy. Needs git. adb comes with the base tools.
set -eu
URL=https://github.com/spizganed/whiskerADB
dir="$HOME/.local/share/whiskerADB"
mkdir -p "$HOME/.local/share"
if [ -d "$dir/.git" ]; then (cd "$dir" && git pull -q --ff-only) || true
else git clone -q --depth 1 "$URL" "$dir"; fi
ln -sf "$dir/bin/pp" /usr/local/bin/pp
ln -sf "$dir/bin/adb-ready" /usr/local/bin/adb-ready
echo "pp is ready"
