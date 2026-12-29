#!/bin/sh
# Packs mttyd for the app into an uncompressed tar (the APK packer unpacks .gz assets): app/src/main/assets/mttyd.tar.
# Contents: the static Go binary (mttyd-go), the PTY host and the C hook (mttyd/prebuilt),
# mtty-as-user.sh, the folders shell, modules, desktop and help, and the page for the browser of a PC (web/).
# MTTYD_BIN=<file> packs a binary built elsewhere (the CI build); else this script builds it for linux arm64.
# Run it after a change to mttyd-go, mttyd/, web/ or the look of the app (web/gen.mjs reads ui/kit and packages/kit), before the app build.
set -eu
cd "$(dirname "$0")/.."
BIN=${MTTYD_BIN:-}
TAR=app/src/main/assets/mttyd.tar
if [ -z "$BIN" ] && [ -z "${MTTYD_FORCE:-}" ] && [ -s "$TAR" ]; then
  if [ -z "$(find mttyd-go packages/agentADB/pp VERSION mttyd web/src web/gen.mjs web/package-lock.json app/src/main/kotlin/com/spizganed/mtty/ui/kit app/src/main/kotlin/com/spizganed/mtty/ui/settings/Appearance.kt app/src/main/kotlin/com/spizganed/mtty/daemon/Mttyd.kt app/src/main/kotlin/com/spizganed/mtty/platform/TinyAsr.kt app/src/main/assets/doosha packages/kit/src app/src/main/assets/brands.json packages/term/src/main/kotlin/com/spizganed/mtty/term/Style.kt packages/term/src/main/kotlin/com/spizganed/mtty/term/Glide.kt -newer "$TAR" 2>/dev/null | head -n 1)" ]; then
    echo "pack-mttyd: up to date ($TAR)"
    exit 0
  fi
fi
W=$(mktemp -d)
trap 'rm -rf "$W"' EXIT
if [ -z "$BIN" ]; then
  CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -C mttyd-go -ldflags="-s -w -X main.buildVersion=$(cat VERSION)" -o "$W/mttyd" .
  BIN=$W/mttyd
fi
# A dynamic binary would need the glibc of one distro: a phone can have an older system.
if file "$BIN" | grep -q dynamically; then echo "pack-mttyd: $BIN is not static" >&2; exit 1; fi
# The PTY host is a prebuilt binary (tools/ptyhost/build.sh): refuse one that was built from another host.c.
if ! (cd tools/ptyhost && sha256sum -c --status ../../mttyd/prebuilt/mtty-ptyhost.src.sha256); then
  echo "pack-mttyd: host.c changed after mttyd/prebuilt/mtty-ptyhost was built: run tools/ptyhost/build.sh" >&2; exit 1
fi
# npm ci only when the lock file changed: node_modules has a copy of the lock it was made from.
cmp -s web/package-lock.json web/node_modules/.mtty-lock || { npm ci --prefix web --no-audit --no-fund >&2; cp web/package-lock.json web/node_modules/.mtty-lock; }
node web/gen.mjs >&2
npm run -s build --prefix web >&2
[ "$BIN" = "$W/mttyd" ] || cp "$BIN" "$W/mttyd"
cp mttyd/prebuilt/mtty-ptyhost mttyd/mtty-as-user.sh "$W/"
cp -r mttyd/shell mttyd/modules mttyd/desktop mttyd/help "$W/"
cp -r web/dist "$W/web"
# The module scripts also go into the APK assets (a build copy, not tracked: mttyd/modules is the one source).
rm -rf app/src/main/assets/modules; mkdir -p app/src/main/assets/modules
cp mttyd/modules/*.sh app/src/main/assets/modules/
tar -cf app/src/main/assets/mttyd.tar -C "$W" .
ls -la app/src/main/assets/mttyd.tar
