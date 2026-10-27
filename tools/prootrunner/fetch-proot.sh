#!/bin/sh
# Fetches proot, libtalloc and libandroid-shmem from the official Termux repository and puts them into
# app/src/main/jniLibs/arm64-v8a of the test app, or of the app folder in $1, with lib*.so names, because Android packs only those into an APK.
# proot is GPL-2 (source: https://github.com/termux/proot). Needs curl, bsdtar and patchelf.
set -eu
T=$(realpath "${1:-$(dirname "$0")/app}")
cd "$(dirname "$0")"
REPO=https://packages-cf.termux.dev/apt/termux-main
J=$T/src/main/jniLibs/arm64-v8a
W=$(mktemp -d)
curl -s $REPO/dists/stable/main/binary-aarch64/Packages.gz | gunzip > "$W/Packages"
for p in proot libtalloc libandroid-shmem; do
  f=$(awk -v p="$p" '$0 == "Package: " p {x=1} x && /^Filename:/ {print $2; exit}' "$W/Packages")
  curl -s "$REPO/$f" -o "$W/$p.deb"
  mkdir -p "$W/x" && bsdtar -xOf "$W/$p.deb" 'data.tar.*' | bsdtar -xf - -C "$W/x"
done
U=$W/x/data/data/com.termux/files/usr
mkdir -p $J
cp $U/bin/proot $J/libproot.so
cp $U/libexec/proot/loader $J/libproot-loader.so
cp $U/lib/libtalloc.so.2.* $J/libtalloc.so
cp $U/lib/libandroid-shmem.so $J/libandroid-shmem.so
patchelf --replace-needed libtalloc.so.2 libtalloc.so $J/libproot.so
patchelf --set-soname libtalloc.so $J/libtalloc.so
patchelf --remove-rpath $J/libproot.so
rm -rf "$W"
ls -la $J
