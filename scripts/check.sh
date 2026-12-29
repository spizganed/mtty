#!/bin/sh
# The gate of every release (release.sh): the lint, all tests, and the binaries that git does not hold, fetched and
# built. Exit 1 at the first problem.
set -eu
cd "$(dirname "$0")/.."
# The terminal core is a build of its own (about 7 minutes): the app has no terminal without it.
VT=app/src/main/jniLibs/arm64-v8a/libmtty-vt.so
if [ ! -s "$VT" ] || [ -n "$(find tools/libghostty/shim.c -newer "$VT")" ]; then
  echo "check: $VT is missing or older than tools/libghostty/shim.c: run bash tools/libghostty/build.sh android" >&2; exit 1
fi
ASR=app/src/main/jniLibs/arm64-v8a/libmtty-tinyasr.so
if [ ! -s "$ASR" ] || [ -n "$(find packages/tinyasr -newer "$ASR")" ]; then
  echo "check: $ASR is missing or older than packages/tinyasr: run bash packages/tinyasr/build.sh" >&2; exit 1
fi
TTS=app/src/main/jniLibs/arm64-v8a/libmtty-phonon.so
if [ ! -s "$TTS" ] || [ -n "$(find packages/phonon -newer "$TTS")" ]; then
  echo "check: $TTS is missing or older than packages/phonon: run bash packages/phonon/build.sh" >&2; exit 1
fi
DOCS_LINT_NO_PATHS=1 sh scripts/docs-lint.sh
# Quiet while it works; a failure shows its whole output, with the name of the test.
quiet() { L=$(mktemp); if "$@" > "$L" 2>&1; then rm -f "$L"; else cat "$L"; rm -f "$L"; echo "check: failed: $*" >&2; exit 1; fi; }
export CGO_ENABLED=0
quiet go vet -C mttyd-go ./...
quiet go vet -C packages/agentADB ./...
quiet go test -C packages/agentADB -count=1 ./...
quiet go test -C mttyd-go -count=1 ./...
quiet node --test mttyd/desktop-audio.test.js mttyd/desktop/fbauth.test.js mttyd/shell.test.js
BIN=$(mktemp -d)
trap 'rm -rf "$BIN"' EXIT
go build -C mttyd-go -ldflags="-X main.buildVersion=$(cat VERSION)" -o "$BIN/mttyd" .
quiet env MTTYD_BIN="$BIN/mttyd" node packages/agentADB/mtty/tests/run.mjs
sh tools/fetch-xvfb.sh
sh tools/fetch-speech.sh
make -C packages/sidepod install-app
sh setup/pack-mttyd.sh
quiet npm test --prefix web
sh gradlew -q :app:testDebugUnitTest :term:testDebugUnitTest
