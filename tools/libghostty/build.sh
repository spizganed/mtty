#!/bin/bash
# Build libghostty-vt and the JNI shim. Usage: build.sh android|host [WORKDIR]
#   android: libmtty-vt.so for arm64 Android, into app/src/main/jniLibs/arm64-v8a (the app loads it).
#   Zig crashes in a Linux of fastroot before 0.3.0 ("Segmentation fault at address 0x9c"): build in one with a newer engine.
#   host:    libmtty-vt-host.so for arm64 glibc, into packages/term/build/native (the JVM unit tests load it).
# Runs on the phone (arm64 Linux). Needs curl, tar, unzip, python3, strip. About 700 MB download, 7 min for each target.
set -euo pipefail
WHAT=${1:?android|host}
W=${2:-$HOME/.cache/mtty-libghostty}
V=1.0.0; ZV=0.17.0; NDKV=r27c
HERE=$(cd "$(dirname "$0")" && pwd); REPO=$HERE/../..
mkdir -p "$W"; cd "$W"
# get URL FILE SUM: SUM is a sha256, or a sha1 (Google gives only that for the NDK). A cut download never gets the final name.
get() {
  [ -s "$2" ] || { curl -sfLo "$2.part" "$1"; mv "$2.part" "$2"; }
  if [ ${#3} = 40 ]; then echo "$3  $2" | sha1sum -c --quiet; else echo "$3  $2" | sha256sum -c --quiet; fi || { rm -f "$2"; echo "bad checksum: $1" >&2; exit 1; }
}

# 1. Zig. The phone kernel shows SVE but the CPU traps it, and Zig builds its tools with SVE.
#    The patch turns two CPU register reads (MIDR_EL1, ID_AA64PFR0_EL1) into "mov x, 0": Zig then picks a generic CPU.
if [ ! -x zig/zigp ]; then
  get https://ziglang.org/download/$ZV/zig-aarch64-linux-$ZV.tar.xz zig.tar.xz 9e8d11661d4ae3bd57702a3832781e23ad151dde5798e16a5ccd503f65234ff8
  mkdir -p zig; tar -xf zig.tar.xz -C zig --strip-components=1
  python3 - <<'P'
import struct
d=bytearray(open('zig/zig','rb').read()); n=0
for off in range(0,len(d)-3,4):
    w=struct.unpack_from('<I',d,off)[0]
    if (w & 0xFFFFFFE0) in (0xd5380000,0xd5380400):
        struct.pack_into('<I',d,off,0xd2800000|(w&31)); n+=1
assert n==2, n
open('zig/zigp','wb').write(d)
P
  chmod +x zig/zigp
fi
ZIG=$W/zig/zigp

# 2. Source and dependencies of the release. The hashes are those of the versions above: change them together.
B=https://release.files.ghostty.org/libghostty-vt/$V
get $B/libghostty-vt-$V.tar.gz src.tar.gz 4a6ef758be721923e1969e7b81b443dcc92d8dd3fb5a39600c03a8817a753676
get $B/libghostty-vt-$V-deps.tar.gz deps.tar.gz 4d5ea5e448e4c7ea8fb55ccbaa8668f2a97d44f438cee831e2b7ecd162d85c29
[ -d src ] || { mkdir -p src deps; tar -xzf src.tar.gz -C src --strip-components=1; tar -xzf deps.tar.gz -C deps --strip-components=1; }

# 3. Library. The Zig cache must be new and empty.
if [ "$WHAT" = android ]; then
  TARGET=aarch64-linux-android.26; OUT=out-android
  if [ ! -d ndk/android-ndk-$NDKV ]; then   # only the sysroot (headers and libc) is needed
    get https://dl.google.com/android/repository/android-ndk-$NDKV-linux.zip ndk.zip 090e8083a715fdb1a3e402d0763c388abb03fb4e
    mkdir -p ndk; unzip -q ndk.zip "android-ndk-$NDKV/toolchains/llvm/prebuilt/linux-x86_64/sysroot/*" -d ndk; rm -f ndk.zip
  fi
  export ANDROID_NDK_HOME=$W/ndk/android-ndk-$NDKV
else
  TARGET=aarch64-linux-gnu; OUT=out-host
fi
if [ ! -f $OUT/lib/libghostty-vt.a ]; then
  export ZIG_GLOBAL_CACHE_DIR=$(mktemp -d "$W/zcache.XXXXXX")
  (cd src && "$ZIG" build -Dtarget=$TARGET -Doptimize=ReleaseFast --system ../deps --prefix ../$OUT -j2)
  rm -rf "$ZIG_GLOBAL_CACHE_DIR"
fi

# 4. Shim, linked with the static library: one .so, no SONAME problem in the APK.
export ZIG_GLOBAL_CACHE_DIR=$(mktemp -d "$W/zcache.XXXXXX")
if [ "$WHAT" = android ]; then
  NDK=$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/sysroot; T=aarch64-linux-android
  printf 'include_dir=%s\nsys_include_dir=%s\ncc_dir=%s\ncrt_dir=%s\nmsvc_lib_dir=\nkernel32_lib_dir=\ndarwin_sdk_dir=\n' \
    "$NDK/usr/include" "$NDK/usr/include/$T" "$NDK/usr/lib/$T/26" "$NDK/usr/lib/$T/26" > libc.txt
  export ZIG_LIBC=$W/libc.txt
  JNI=$(find /usr/lib/jvm -name jni.h | head -1); JNID=$(dirname "$JNI")
  DEST=$REPO/app/src/main/jniLibs/arm64-v8a; NAME=libmtty-vt.so
  EXTRA="-Wl,-z,max-page-size=16384"
else
  JNI=$(find /usr/lib/jvm -name jni.h | head -1); JNID=$(dirname "$JNI")
  DEST=$REPO/packages/term/build/native; NAME=libmtty-vt-host.so; EXTRA=
fi
mkdir -p "$DEST"
"$ZIG" cc -target $TARGET -O2 -shared -fPIC -fvisibility=hidden -Wall -I $OUT/include -I "$JNID" -I "$JNID/linux" \
  $HERE/shim.c $OUT/lib/libghostty-vt.a -Wl,--gc-sections $EXTRA -o "$DEST/$NAME"
rm -rf "$ZIG_GLOBAL_CACHE_DIR"
[ "$WHAT" = android ] && strip --strip-all "$DEST/$NAME"
ls -l "$DEST/$NAME"
