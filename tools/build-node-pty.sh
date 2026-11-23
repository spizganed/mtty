#!/bin/bash
# Builds mttyd's node_modules (ws and node-pty; node-pty is native, N-API) into mttyd/prebuilt/node_modules-arm64.tar.gz.
# Run it in the Debian system of the app (Settings, Linux systems): Debian has the oldest glibc (2.41), and an Arch or
# Ubuntu build needs a newer one. No node-gyp: g++ builds the one source file with the flags of node-pty's binding.gyp;
# node gives the napi symbols at load. After the build, test mttyd in each system with the app.
set -eu
R=$(cd "$(dirname "$0")/.." && pwd)
W=$(mktemp -d)
apt-get -qy install --no-install-recommends nodejs npm python3 make g++ binutils curl >/dev/null
V=$(node --version)
cp "$R/mttyd/package.json" "$R/mttyd/package-lock.json" "$W/"
cd "$W"
curl -fsSL "https://nodejs.org/dist/$V/node-$V-headers.tar.gz" | tar xz
npm ci --no-audit --no-fund --ignore-scripts 2>&1 | tail -2
cd node_modules/node-pty
mkdir -p build/Release
g++ -shared -fPIC -O2 -Wall -D_FORTIFY_SOURCE=2 -fexceptions -DNAPI_CPP_EXCEPTIONS -DNODE_GYP_MODULE_NAME=pty -DBUILDING_NODE_EXTENSION \
  -I"$W/node-$V/include/node" -I../node-addon-api src/unix/pty.cc -o build/Release/pty.node -lutil
cd "$W"
# Copy only what runs.
S=$W/stage/node_modules
mkdir -p "$S/node-pty/build/Release"
cp -rL node_modules/ws "$S/"
cp -rL node_modules/node-pty/lib node_modules/node-pty/package.json "$S/node-pty/"
cp -L node_modules/node-pty/build/Release/pty.node "$S/node-pty/build/Release/"
echo "glibc: $(objdump -T "$S/node-pty/build/Release/pty.node" | grep -o 'GLIBC_[0-9.]*' | sort -uV | tail -1)"
(cd "$W/stage/node_modules" && node -e 'const p=require("./node-pty"); const t=p.spawn("/bin/echo",["pty works"],{}); t.onData(d=>process.stdout.write(d)); t.onExit(()=>process.exit(0))')
tar czf "$R/mttyd/prebuilt/node_modules-arm64.tar.gz" -C "$W/stage" node_modules
rm -rf "$W"
ls -la "$R/mttyd/prebuilt/node_modules-arm64.tar.gz"
