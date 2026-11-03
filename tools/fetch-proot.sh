#!/bin/sh
# Fetches proot and its loader from a release of our proot fork, and libtalloc and libandroid-shmem from the official
# Termux repository. Puts them into app/src/main/jniLibs/arm64-v8a of the app, or of the app folder in $1, with lib*.so
# names, because Android packs only those into an APK. Needs curl, bsdtar, patchelf and sha256sum.
# proot is GPL-2. The fork adds the netlink fix of https://github.com/termux/proot/pull/426 to Termux proot. Its workflow
# "MeowTTY build" builds proot as the Termux package does (NDK, bionic) and names the source commit in each release.
# When upstream merges the fix, take proot from Termux again (the loop below) and remove PROOT_RELEASE.
set -eu
T=$(realpath "${1:-$(dirname "$0")/../app}")
cd "$(dirname "$0")"
REPO=https://packages-cf.termux.dev/apt/termux-main
PROOT_RELEASE=https://github.com/spizganed/proot/releases/download/meowtty-20261103-e27b755d
J=$T/src/main/jniLibs/arm64-v8a
W=$(mktemp -d)
curl -s $REPO/dists/stable/main/binary-aarch64/Packages.gz | gunzip > "$W/Packages"
for p in libtalloc libandroid-shmem; do
  f=$(awk -v p="$p" '$0 == "Package: " p {x=1} x && /^Filename:/ {print $2; exit}' "$W/Packages")
  curl -s "$REPO/$f" -o "$W/$p.deb"
  mkdir -p "$W/x" && bsdtar -xOf "$W/$p.deb" 'data.tar.*' | bsdtar -xf - -C "$W/x"
done
U=$W/x/data/data/com.termux/files/usr
mkdir -p $J
for f in libproot.so libproot-loader.so SHA256SUMS; do curl -fsSL "$PROOT_RELEASE/$f" -o "$W/$f"; done
(cd "$W" && sha256sum -c --quiet SHA256SUMS)
cp $W/libproot.so $W/libproot-loader.so $J/
chmod 755 $J/libproot.so $J/libproot-loader.so
cp $U/lib/libtalloc.so.2.* $J/libtalloc.so
cp $U/lib/libandroid-shmem.so $J/libandroid-shmem.so
patchelf --replace-needed libtalloc.so.2 libtalloc.so $J/libproot.so
patchelf --set-soname libtalloc.so $J/libtalloc.so
patchelf --remove-rpath $J/libproot.so
rm -rf "$W"
ls -la $J
