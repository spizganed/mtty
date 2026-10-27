# Step 2: check, unpack Arch Linux ARM, run a first command inside it.
# fetch.txt: http://os.archlinuxarm.org/os/ArchLinuxARM-aarch64-latest.tar.gz arch.tar.gz
export LD_LIBRARY_PATH=$NLD PROOT_LOADER=$NLD/libproot-loader.so PROOT_TMP_DIR=$TMPDIR
P=$NLD/libproot.so
R=$FILES/arch
echo "md5 $(md5sum $FILES/arch.tar.gz | cut -c1-32)"
if [ ! -x $R/usr/bin/bash ]; then
  rm -rf $R; mkdir -p $R
  t0=$(date +%s)
  # Android forbids hard links in app data: link2symlink turns them into symlinks.
  $P --link2symlink /system/bin/tar -xzf $FILES/arch.tar.gz -C $R 2>&1 | grep -v "Cannot change ownership\|chown" | tail -5
  echo "unpacked in $(( $(date +%s) - t0 )) s, $(du -sm $R | cut -f1) MB"
fi
# resolv.conf is a link to systemd's resolver, which does not run under proot.
rm -f $R/etc/resolv.conf; printf 'nameserver 1.1.1.1\nnameserver 8.8.8.8\n' > $R/etc/resolv.conf
echo "127.0.0.1 localhost" > $R/etc/hosts
# Run inside: root view (-0), the distro as / (-r), the kernel files bound in.
$P --link2symlink -0 -r $R -b /dev -b /proc -b /sys -w /root /usr/bin/env -i HOME=/root TERM=xterm PATH=/usr/local/sbin:/usr/local/bin:/usr/bin LANG=C.UTF-8 \
  /bin/bash -c 'cat /etc/os-release | head -2; uname -m; ls /usr/bin | wc -l; bash --version | head -1'
