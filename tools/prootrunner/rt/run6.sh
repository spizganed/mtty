# Step 6: HTTPS inside Arch, then the speed test with and without -L and with seccomp on and off.
# Needs the userland of run5.sh.
export LD_LIBRARY_PATH=$NLD PROOT_LOADER=$NLD/libproot-loader.so PROOT_TMP_DIR=$TMPDIR
P=$NLD/libproot.so
R=$FILES/arch
inside() {
  $P --kill-on-exit --link2symlink --sysvipc $OPT -0 -r $R -w /root \
    -b /dev -b /proc -b /sys -b /dev/urandom:/dev/random -b /proc/self/fd:/dev/fd \
    -b /proc/self/fd/0:/dev/stdin -b /proc/self/fd/1:/dev/stdout -b /proc/self/fd/2:/dev/stderr -b $FILES/shm:/dev/shm \
    /usr/bin/env -i HOME=/root TERM=xterm PATH=/root/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/bin LANG=C.UTF-8 \
    /bin/bash -c "$1"
}
OPT=-L
echo "== https"
inside 'ls /etc/ca-certificates/extracted/cadir | wc -l; curl -sS -o /dev/null -w "curl %{http_code}\n" https://github.com; git ls-remote https://github.com/termux/termux-app HEAD | cut -c1-12' 2>&1
echo "== claude install"
inside 'command -v claude >/dev/null || timeout 300 bash -c "curl -fsSL https://claude.ai/install.sh | bash" >/dev/null 2>&1; claude --version' 2>&1
cp $FILES/bench-tasks.sh $R/root/bench-tasks.sh
inside 'timeout 300 bash /root/bench-tasks.sh >/dev/null 2>&1' # Clones termux-app and warms the caches.
for round in 1 2; do
  for v in "L seccomp:-L:" "noL seccomp::" "L noseccomp:-L:1" "noL noseccomp::1"; do
    name=${v%%:*}; rest=${v#*:}; OPT=${rest%%:*}; ns=${rest#*:}
    echo "== bench $name ($round)"
    if [ -n "$ns" ]; then export PROOT_NO_SECCOMP=1; else unset PROOT_NO_SECCOMP; fi
    inside 'timeout 300 bash /root/bench-tasks.sh' 2>&1
  done
done
