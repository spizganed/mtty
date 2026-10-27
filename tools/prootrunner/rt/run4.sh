# Step 4: install Claude Code with its official script inside Arch, run it, then the speed test.
export LD_LIBRARY_PATH=$NLD PROOT_LOADER=$NLD/libproot-loader.so PROOT_TMP_DIR=$TMPDIR
P=$NLD/libproot.so
R=$FILES/arch
inside() {
  $P --kill-on-exit --link2symlink -0 -r $R -b /dev -b /proc -b /sys -w /root /usr/bin/env -i HOME=/root TERM=xterm \
    PATH=/root/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/bin LANG=C.UTF-8 /bin/bash -c "$1"
}
echo "== state after the stuck update"
inside 'node --version; npm --version; git --version; curl --version | head -1' 2>&1
echo "== claude install"; t0=$(date +%s)
inside 'curl -fsSL https://claude.ai/install.sh | bash' 2>&1 | tail -4
echo "   ($(( $(date +%s) - t0 )) s)"
inside 'claude --version; ldd $(readlink -f $(command -v claude)) | head -3' 2>&1
cp $FILES/bench-tasks.sh $R/root/bench-tasks.sh
echo "== bench proot"
inside 'bash /root/bench-tasks.sh' 2>&1
