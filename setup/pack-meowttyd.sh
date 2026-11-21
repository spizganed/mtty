#!/bin/sh
# Packs meowttyd for the app: server.js, package.json and the prebuilt node_modules (node-pty for arm64 glibc,
# N-API, built in Debian by tools/build-node-pty.sh) into an uncompressed tar: the APK packer unpacks .gz assets.
# Output: app/src/main/assets/meowttyd.tar.
# Run it after a change to meowttyd/server.js, before the app build.
set -eu
cd "$(dirname "$0")/.."
W=$(mktemp -d)
cp meowttyd/server.js meowttyd/parsers.js meowttyd/headless.js meowttyd/livestate.js meowttyd/harness.js meowttyd/storage.js meowttyd/transcript.js meowttyd/usage.js meowttyd/planusage.js meowttyd/system-update.js meowttyd/huggingface.js meowttyd/sessionstate.js meowttyd/attachments.js meowttyd/tools.js meowttyd/agents.js meowttyd/subagent-stats.js meowttyd/agy-subagents.js meowttyd/stores.js meowttyd/search.js meowttyd/titles.js meowttyd/usagehistory.js meowttyd/schedules.js meowttyd/external.js meowttyd/notes.js meowttyd/ptyhost-client.mjs meowttyd/prebuilt/meowtty-ptyhost meowttyd/codex-bridge.mjs meowttyd/opencode-bridge.mjs meowttyd/acp-bridge.mjs meowttyd/pi-rpc-bridge.mjs meowttyd/skills.mjs meowttyd/permission.js meowttyd/local-commands.js meowttyd/hook.mjs meowttyd/screen.js meowttyd/workspaces.js meowttyd/pi-bridge.ts meowttyd/meowtty-svc.mjs meowttyd/meowtty-run.mjs meowttyd/meowtty-api.mjs meowttyd/meowtty-screen.mjs meowttyd/meowtty-browser.mjs meowttyd/meowtty-as-user.sh meowttyd/package.json "$W/"
# Every relative import of a packed file must be packed too: a missing one stops meowttyd at start.
for f in "$W"/*.js "$W"/*.mjs; do
  for m in $(grep -ho "from '\./[^']*'" "$f" | sed "s/from '\.\///; s/'//"); do
    [ -e "$W/$m" ] || { echo "pack-meowttyd: $(basename "$f") imports $m, which is not packed" >&2; exit 1; }
  done
done
cp -r meowttyd/shell meowttyd/modules meowttyd/desktop "$W/"
tar -xzf meowttyd/prebuilt/node_modules-arm64.tar.gz -C "$W"
# The module scripts also go into the APK assets (a build copy, not tracked: meowttyd/modules is the one source).
mkdir -p app/src/main/assets/modules
cp meowttyd/modules/*.sh app/src/main/assets/modules/
tar -cf app/src/main/assets/meowttyd.tar -C "$W" .
rm -rf "$W"
ls -la app/src/main/assets/meowttyd.tar
