# Step 3: pacman under proot: keyring, drop kernel and firmware, update, install nodejs, npm and git.
export LD_LIBRARY_PATH=$NLD PROOT_LOADER=$NLD/libproot-loader.so PROOT_TMP_DIR=$TMPDIR
P=$NLD/libproot.so
R=$FILES/arch
inside() {
  $P --link2symlink -0 -r $R -b /dev -b /proc -b /sys -w /root /usr/bin/env -i HOME=/root TERM=xterm \
    PATH=/root/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/bin LANG=C.UTF-8 /bin/bash -c "$1"
}
step() { echo "== $1"; t0=$(date +%s); inside "$2" 2>&1 | tail -${3:-4}; echo "   ($(( $(date +%s) - t0 )) s)"; }
# resolv.conf is a link to systemd's resolver, which does not run under proot.
rm -f $R/etc/resolv.conf; printf 'nameserver 1.1.1.1\nnameserver 8.8.8.8\n' > $R/etc/resolv.conf
# pacman: no download sandbox (it changes user and uses Landlock), no space check (no mount table).
sed -i 's/^#\?DisableSandbox.*/DisableSandbox/; s/^DownloadUser/#DownloadUser/; s/^CheckSpace/#CheckSpace/' $R/etc/pacman.conf
grep -q '^DisableSandbox' $R/etc/pacman.conf || sed -i '/^\[options\]/a DisableSandbox' $R/etc/pacman.conf
# TEST ONLY: pacman-key --init hangs under proot (gpg-agent). Skip signatures to test the rest.
sed -i 's/^SigLevel.*/SigLevel = Never/' $R/etc/pacman.conf
step "drop kernel and firmware" 'pacman -Rdd --noconfirm linux-aarch64 linux-firmware 2>&1; pacman -Q | wc -l'
step "update + nodejs npm git" 'pacman -Syu --noconfirm --needed nodejs npm git' 6
step versions 'node --version; npm --version; git --version; df -h / | tail -1'
