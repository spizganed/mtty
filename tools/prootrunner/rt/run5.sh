# Step 5: a fresh Arch Linux ARM with signatures on: unpack, keyring, update, install nodejs, npm and git.
# The proot options are those of proot-distro. --kill-on-exit is the one that matters: without it proot
# waits for gpg-agent, which pacman-key starts as a daemon, and so never exits.
export LD_LIBRARY_PATH=$NLD PROOT_LOADER=$NLD/libproot-loader.so PROOT_TMP_DIR=$TMPDIR
P=$NLD/libproot.so
R=$FILES/arch
inside() {
  $P --kill-on-exit --link2symlink --sysvipc -L -0 -r $R -w /root \
    -b /dev -b /proc -b /sys -b /dev/urandom:/dev/random -b /proc/self/fd:/dev/fd \
    -b /proc/self/fd/0:/dev/stdin -b /proc/self/fd/1:/dev/stdout -b /proc/self/fd/2:/dev/stderr -b $FILES/shm:/dev/shm \
    /usr/bin/env -i HOME=/root TERM=xterm PATH=/root/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/bin LANG=C.UTF-8 \
    /bin/bash -c "$1"
}
step() { echo "== $1"; t0=$(date +%s); inside "$2" 2>&1 | tail -${3:-6}; echo "   ($(( $(date +%s) - t0 )) s)"; }
echo "== unpack"; t0=$(date +%s)
# The tarball has read-only folders: make them writable before rm.
[ -d $R ] && chmod -R u+w $R; rm -rf $R; mkdir -p $R
$P --link2symlink /system/bin/tar -xzf $FILES/arch.tar.gz -C $R 2>&1 | grep -v "Cannot change ownership\|chown" | tail -5
echo "   ($(( $(date +%s) - t0 )) s, $(du -sm $R | cut -f1) MB)"
[ -x $R/usr/bin/bash ] || { echo "unpack failed"; exit 1; }
mkdir -p $FILES/shm && chmod 1777 $FILES/shm $R/tmp
# resolv.conf is a link to systemd's resolver, which does not run under proot.
rm -f $R/etc/resolv.conf; printf 'nameserver 1.1.1.1\nnameserver 8.8.8.8\n' > $R/etc/resolv.conf
echo "127.0.0.1 localhost" > $R/etc/hosts
# pacman: no download sandbox (it changes user and uses Landlock), no space check (no mount table).
sed -i 's/^#\?DisableSandbox.*/DisableSandbox/; s/^DownloadUser/#DownloadUser/; s/^CheckSpace/#CheckSpace/' $R/etc/pacman.conf
grep -q '^DisableSandbox' $R/etc/pacman.conf || sed -i '/^\[options\]/a DisableSandbox' $R/etc/pacman.conf
grep '^SigLevel' $R/etc/pacman.conf
step "keyring" 'timeout 300 pacman-key --init >/dev/null 2>&1 && timeout 300 pacman-key --populate archlinuxarm; echo "rc $?"' 3
step "drop kernel and firmware" 'pacman -Rdd --noconfirm linux-aarch64 linux-firmware >/dev/null 2>&1; pacman -Q | wc -l'
step "update + nodejs npm git" 'timeout 2400 pacman -Syu --noconfirm --needed nodejs npm git; echo "rc $?"' 8
step "versions" 'node --version; npm --version; git --version; pacman -Q archlinuxarm-keyring; df -h / | tail -1'
step "gpg-agent left" 'pgrep -a gpg-agent || echo none'
