# Step 8: build meowttyd's node_modules (node-pty is native, N-API) and load them with the node of each distro.
# Build in Debian, the oldest glibc (2.41): an Arch build needs glibc 2.42. No node-gyp: Debian's links the
# module to Debian's libnode.so, and npm 9 crashes under proot on larger installs ("Exit handler never called").
# g++ builds the one source file with the flags of node-pty's binding.gyp; node gives the napi symbols at load.
# Needs the userlands of run5.sh and run7.sh. Put meowttyd's package.json and package-lock.json next to this script.
export LD_LIBRARY_PATH=$NLD PROOT_LOADER=$NLD/libproot-loader.so PROOT_TMP_DIR=$TMPDIR
P=$NLD/libproot.so
inside() { # $1: the userland folder, $2: the command
  $P --kill-on-exit --link2symlink --sysvipc -L -0 -r $FILES/$1 -w /root \
    -b /dev -b /proc -b /sys -b /dev/urandom:/dev/random -b /proc/self/fd:/dev/fd \
    -b /proc/self/fd/0:/dev/stdin -b /proc/self/fd/1:/dev/stdout -b /proc/self/fd/2:/dev/stderr -b $FILES/shm:/dev/shm \
    /usr/bin/env -i HOME=/root TERM=xterm PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin LANG=C.UTF-8 \
    /bin/bash -c "$2"
}
A=$FILES/debian/root/meowttyd
[ -d $A ] && chmod -R u+w $A; rm -rf $A $FILES/meowttyd-modules.tar.gz
mkdir -p $A && cp $FILES/package.json $FILES/package-lock.json $A/
echo "== build in debian"
inside debian 'apt-get -qy install --no-install-recommends nodejs npm python3 make g++ binutils curl >/dev/null 2>&1; echo "apt rc $?"; V=$(node --version); echo $V
  cd /root && curl -fsSL https://nodejs.org/dist/$V/node-$V-headers.tar.gz | tar xz
  cd /root/meowttyd && npm ci --no-audit --no-fund --ignore-scripts 2>&1 | tail -2
  cd node_modules/node-pty && mkdir -p build/Release && g++ -shared -fPIC -O2 -Wall -D_FORTIFY_SOURCE=2 -fexceptions -DNAPI_CPP_EXCEPTIONS \
    -DNODE_GYP_MODULE_NAME=pty -DBUILDING_NODE_EXTENSION -I/root/node-$V/include/node -I../node-addon-api \
    src/unix/pty.cc -o build/Release/pty.node -lutil && echo "g++ ok"; cd /root/meowttyd
  # Copy only what runs, with -L: under proot the build outputs are hard links (link2symlink files).
  S=/root/stage/node_modules; rm -rf /root/stage; mkdir -p $S/node-pty/build/Release
  cp -rL node_modules/ws $S/ && cp -rL node_modules/node-pty/lib node_modules/node-pty/package.json $S/node-pty/
  cp -L node_modules/node-pty/build/Release/pty.node $S/node-pty/build/Release/
  echo "glibc: $(objdump -T $S/node-pty/build/Release/pty.node | grep -o "GLIBC_[0-9.]*" | sort -uV | tail -1)"; ldd $S/node-pty/build/Release/pty.node | grep -c "=>"
  cd /root/stage && tar czf /root/meowttyd-modules.tar.gz node_modules && ls -la /root/meowttyd-modules.tar.gz' 2>&1 | tail -12
cp $FILES/debian/root/meowttyd-modules.tar.gz $FILES/
for d in arch ubuntu debian; do
  echo "== load in $d"
  chmod -R u+w $FILES/$d/root/meowttyd 2>/dev/null; rm -rf $FILES/$d/root/meowttyd; mkdir -p $FILES/$d/root/meowttyd
  /system/bin/tar xzf $FILES/meowttyd-modules.tar.gz -C $FILES/$d/root/meowttyd
  [ $d = ubuntu ] && inside $d 'apt-get -qy install --no-install-recommends nodejs >/dev/null 2>&1; echo "apt rc $?"'
  inside $d 'node --version; cd /root/meowttyd && node -e "const p=require(\"node-pty\"); const t=p.spawn(\"/bin/echo\",[\"pty works\"],{}); t.onData(d=>process.stdout.write(d)); t.onExit(()=>process.exit(0))"' 2>&1 | tail -4
done
