#!/bin/bash
# Build libmtty-tinyasr.so (tinyasr + tinylid + JNI shim) for Android arm64.
# Usage: build.sh [WORKDIR]
# Output: app/src/main/jniLibs/arm64-v8a/libmtty-tinyasr.so
set -euo pipefail

COMMIT=8bdecc4d2bdd3eb53f3c7961372f8b102ea86dd0
REPO_URL=https://github.com/dkaraush/tinyasr.git
HERE=$(cd "$(dirname "$0")" && pwd)
REPO=$HERE/../..
W=${1:-$HOME/.cache/mtty-tinyasr}
API=28

export PATH="$HOME/.cargo/bin:$PATH"
NDK=${ANDROID_NDK_HOME:-${NDK:-$HOME/ndk/android-ndk-r27c}}
[ -d "$NDK" ] || { echo "Set ANDROID_NDK_HOME to Android NDK r27c." >&2; exit 1; }
T=$NDK/toolchains/llvm/prebuilt/linux-x86_64
RT=$(ls -d "$T"/lib/clang/*/lib/linux)
RD=$(ls -d "$T"/lib/clang/*)

# On a PC the clang of the NDK runs; on an arm64 phone the one of the system does its work.
CC=clang STRIP=llvm-strip
if "$T/bin/clang" --version >/dev/null 2>&1; then CC=$T/bin/clang STRIP=$T/bin/llvm-strip; fi
rustup target add aarch64-linux-android 2>/dev/null || true

mkdir -p "$W"
if [ ! -d "$W/src/.git" ]; then
  git clone --depth 1 --filter=blob:none --sparse "$REPO_URL" "$W/src"
  git -C "$W/src" sparse-checkout set --no-cone '/*' '!/models' '!/web' '!/benchmark.html' '!/benchmark.svg'
fi
if [ "$(git -C "$W/src" rev-parse HEAD)" != "$COMMIT" ]; then
  git -C "$W/src" fetch --depth 1 origin "$COMMIT"
  git -C "$W/src" checkout --detach "$COMMIT"
fi

(cd "$W/src" && cargo build --release --target aarch64-linux-android --target-dir "$W/target" --features c-api -j 2)

LIBA="$W/target/aarch64-linux-android/release/libtinyasr.a"
DEST="$REPO/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$DEST"

"$CC" --target=aarch64-linux-android$API \
  --sysroot="$T/sysroot" \
  -resource-dir="$RD" \
  -fuse-ld=lld -rtlib=compiler-rt --unwindlib=libunwind \
  -L"$RT/aarch64" \
  -O2 -shared -fPIC -fvisibility=hidden -Wall -Wextra \
  -I"$W/src/include" \
  "$HERE/shim.c" "$LIBA" \
  -Wl,--gc-sections -Wl,-z,max-page-size=16384 \
  -lm -ldl \
  -o "$DEST/libmtty-tinyasr.so"

"$STRIP" --strip-unneeded "$DEST/libmtty-tinyasr.so" 2>/dev/null || strip --strip-unneeded "$DEST/libmtty-tinyasr.so"
chmod 755 "$DEST/libmtty-tinyasr.so"
ls -lh "$DEST/libmtty-tinyasr.so"
readelf -d "$DEST/libmtty-tinyasr.so" | grep NEEDED
