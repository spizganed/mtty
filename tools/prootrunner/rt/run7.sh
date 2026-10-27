# Step 7: the downloads of fetch7.txt (mirror choice, resume, signatures), then Ubuntu and Debian under proot,
# and the Arch unpack without the kernel and the firmware.
export LD_LIBRARY_PATH=$NLD PROOT_LOADER=$NLD/libproot-loader.so PROOT_TMP_DIR=$TMPDIR
P=$NLD/libproot.so
mkdir -p $FILES/shm && chmod 1777 $FILES/shm
inside() { # $1: the userland folder, $2: the command
  $P --kill-on-exit --link2symlink --sysvipc -L -0 -r $FILES/$1 -w /root \
    -b /dev -b /proc -b /sys -b /dev/urandom:/dev/random -b /proc/self/fd:/dev/fd \
    -b /proc/self/fd/0:/dev/stdin -b /proc/self/fd/1:/dev/stdout -b /proc/self/fd/2:/dev/stderr -b $FILES/shm:/dev/shm \
    /usr/bin/env -i HOME=/root TERM=xterm PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin LANG=C.UTF-8 \
    /bin/bash -c "$2"
}
unpack() { # $1: the tarball, $2: the userland folder, then tar options
  t=$1 r=$FILES/$2; shift 2
  [ -d $r ] && chmod -R u+w $r; rm -rf $r; mkdir -p $r
  t0=$(date +%s)
  $P --link2symlink /system/bin/tar -xzf $FILES/$t -C $r "$@" 2>&1 | grep -v "Cannot change ownership\|chown\|cadir" | tail -3
  echo "   unpack $t: $(( $(date +%s) - t0 )) s, $(du -sm $r | cut -f1) MB"
  chmod 1777 $r/tmp
  rm -f $r/etc/resolv.conf; printf 'nameserver 1.1.1.1\nnameserver 8.8.8.8\n' > $r/etc/resolv.conf
}
echo "== ubuntu checksum"
# Android's toybox "sha256sum -c" does not check stdin (return code 0 for a wrong hash): compare directly.
cd $FILES; want=$(grep ubuntu-base-26.04.1-base-arm64.tar.gz ubuntu.sums | cut -c1-64)
[ "$(sha256sum ubuntu.tar.gz | cut -c1-64)" = "$want" ] && echo "sha256 good" || { echo "sha256 BAD"; exit 1; }
for d in ubuntu debian; do
  echo "== $d"
  unpack $d.tar.gz $d
  inside $d 'head -1 /etc/os-release; t0=$(date +%s); apt-get -q update >/dev/null 2>&1 && apt-get -qy install --no-install-recommends git ca-certificates >/dev/null 2>&1; echo "apt rc $? in $(( $(date +%s) - t0 )) s"; git --version; git ls-remote https://github.com/termux/termux-app HEAD | cut -c1-12' 2>&1 | tail -5
done
echo "== arch without kernel and firmware"
unpack arch.tar.gz arch2 --exclude ./boot --exclude ./usr/lib/firmware --exclude ./usr/lib/modules
inside arch2 'ls /usr/lib/firmware 2>&1 | head -1; pacman -Q | wc -l' 2>&1
