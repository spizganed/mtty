#!/bin/sh
# The gate of every release (release.sh, beta.sh): the lint, all tests, and the binaries that git does not hold, fetched and
# built. Exit 1 at the first problem.
set -eu
cd "$(dirname "$0")/.."
# The terminal core is a build of its own (about 7 minutes): the app has no terminal without it.
VT=app/src/main/jniLibs/arm64-v8a/libmtty-vt.so
if [ ! -s "$VT" ] || [ -n "$(find tools/libghostty/shim.c -newer "$VT")" ]; then
  echo "check: $VT is missing or older than tools/libghostty/shim.c: run bash tools/libghostty/build.sh android" >&2; exit 1
fi
DOCS_LINT_NO_PATHS=1 sh scripts/docs-lint.sh
cargo test -q --manifest-path mttyd-rs/Cargo.toml >/dev/null
node --test mttyd/desktop-audio.test.js mttyd/desktop/fbauth.test.js >/dev/null
cargo build -q --manifest-path mttyd-rs/Cargo.toml
MTTYD_BIN=$PWD/mttyd-rs/target/debug/mttyd node packages/agentADB/mtty/tests/run.mjs >/dev/null
sh tools/fetch-mtty-sync.sh
sh tools/fetch-xvfb.sh
make -C packages/fastroot install-app
sh setup/pack-mttyd.sh
sh gradlew -q :app:testDebugUnitTest :term:testDebugUnitTest
