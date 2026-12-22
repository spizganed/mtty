#!/bin/sh
# Packs mttyd for the app into an uncompressed tar (the APK packer unpacks .gz assets): app/src/main/assets/mttyd.tar.
# Contents: the static Rust binary (mttyd-rs), the PTY host and the C hook (mttyd/prebuilt),
# mtty-as-user.sh, and the folders shell, modules, desktop and help.
# MTTYD_BIN=<file> packs a binary built elsewhere (the CI build); else this script builds it for aarch64 musl.
# Run it after a change to mttyd-rs or mttyd/, before the app build.
set -eu
cd "$(dirname "$0")/.."
BIN=${MTTYD_BIN:-}
if [ -z "$BIN" ]; then
  CARGO=$(command -v ~/.cargo/bin/cargo || command -v cargo)
  CC_aarch64_unknown_linux_musl=musl-gcc "$CARGO" build -q --release --target aarch64-unknown-linux-musl --manifest-path mttyd-rs/Cargo.toml
  BIN=mttyd-rs/target/aarch64-unknown-linux-musl/release/mttyd
fi
# A dynamic binary would need the glibc of one distro: the app installs several.
if file "$BIN" | grep -q dynamically; then echo "pack-mttyd: $BIN is not static" >&2; exit 1; fi
# The PTY host is a prebuilt binary (tools/ptyhost/build.sh): refuse one that was built from another host.c.
if ! (cd tools/ptyhost && sha256sum -c --status ../../mttyd/prebuilt/mtty-ptyhost.src.sha256); then
  echo "pack-mttyd: host.c changed after mttyd/prebuilt/mtty-ptyhost was built: run tools/ptyhost/build.sh" >&2; exit 1
fi
W=$(mktemp -d)
cp "$BIN" "$W/mttyd"
cp mttyd/prebuilt/mtty-ptyhost mttyd/mtty-as-user.sh "$W/"
cp -r mttyd/shell mttyd/modules mttyd/desktop mttyd/help "$W/"
# The module scripts also go into the APK assets (a build copy, not tracked: mttyd/modules is the one source).
mkdir -p app/src/main/assets/modules
cp mttyd/modules/*.sh app/src/main/assets/modules/
tar -cf app/src/main/assets/mttyd.tar -C "$W" .
rm -rf "$W"
ls -la app/src/main/assets/mttyd.tar
