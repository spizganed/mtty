#!/bin/bash
# Build libmtty-phonon.so (the engine of Phonon by Gradium + JNI shim) for Android arm64.
# Usage: build.sh [WORKDIR]
# Output: app/src/main/jniLibs/arm64-v8a/libmtty-phonon.so
set -euo pipefail

COMMIT=17250de1522f56e047f6ea9517011ab74c2481f8 # v0.10.2, as the npm package in web/
REPO_URL=https://github.com/gradium-ai/xn-ptts.git
HERE=$(cd "$(dirname "$0")" && pwd)
REPO=$HERE/../..
W=${1:-$HOME/.cache/mtty-phonon}
API=28

export PATH="$HOME/.cargo/bin:$PATH"
NDK=${ANDROID_NDK_HOME:-${NDK:-$HOME/ndk/android-ndk-r27c}}
[ -d "$NDK" ] || { echo "Set ANDROID_NDK_HOME to Android NDK r27c." >&2; exit 1; }
T=$NDK/toolchains/llvm/prebuilt/linux-x86_64
RT=$(ls -d "$T"/lib/clang/*/lib/linux)
RD=$(ls -d "$T"/lib/clang/*)

# On a PC the clang of the NDK runs; on an arm64 phone the one of the system does its work.
CC=clang STRIP=llvm-strip AR=llvm-ar
if "$T/bin/clang" --version >/dev/null 2>&1; then CC=$T/bin/clang STRIP=$T/bin/llvm-strip AR=$T/bin/llvm-ar; fi
rustup target add aarch64-linux-android 2>/dev/null || true

mkdir -p "$W/src"
if [ "$(git -C "$W/src" rev-parse HEAD 2>/dev/null)" != "$COMMIT" ]; then
  git -C "$W/src" init -q
  git -C "$W/src" fetch -q --depth 1 "$REPO_URL" "$COMMIT"
  git -C "$W/src" checkout -q --detach FETCH_HEAD
fi

TARGET="--target=aarch64-linux-android$API --sysroot=$T/sysroot -resource-dir=$RD"
# The crates with C code in them.
export CC_aarch64_linux_android=$CC AR_aarch64_linux_android=$AR CFLAGS_aarch64_linux_android="$TARGET"
# In place of target-cpu=native of the repo: dotprod and fp16 are in about each phone since 2019, and its fast kernels need them.
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C target-cpu=generic -C target-feature=+dotprod,+fp16"
unset RUSTFLAGS CARGO_ENCODED_RUSTFLAGS
(cd "$W/src" && cargo rustc --release --locked --target aarch64-linux-android --target-dir "$W/target" -p ptts-ffi --crate-type staticlib -j "${JOBS:-3}")

DEST="$REPO/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$DEST"
# shellcheck disable=SC2086
"$CC" $TARGET -fuse-ld=lld -rtlib=compiler-rt --unwindlib=libunwind -L"$RT/aarch64" \
  -O2 -shared -fPIC -fvisibility=hidden -Wall -Wextra \
  -I"$W/src/ptts-ffi/include" "$HERE/shim.c" "$W/target/aarch64-linux-android/release/libptts_ffi.a" \
  -Wl,--gc-sections -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 \
  -lm -ldl -llog -o "$DEST/libmtty-phonon.so"
"$STRIP" --strip-unneeded "$DEST/libmtty-phonon.so" 2>/dev/null || strip --strip-unneeded "$DEST/libmtty-phonon.so"
chmod 755 "$DEST/libmtty-phonon.so"
ls -lh "$DEST/libmtty-phonon.so"
readelf -d "$DEST/libmtty-phonon.so" | grep NEEDED
