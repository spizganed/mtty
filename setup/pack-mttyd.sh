#!/bin/sh
# Packs mttyd for the app: server.js, package.json and the prebuilt node_modules (node-pty for arm64 glibc,
# N-API, built in Debian by tools/build-node-pty.sh) into an uncompressed tar: the APK packer unpacks .gz assets.
# Output: app/src/main/assets/mttyd.tar.
# Run it after a change to mttyd/server.js, before the app build.
set -eu
cd "$(dirname "$0")/.."
W=$(mktemp -d)
cp mttyd/server.js mttyd/installed.js mttyd/openpath.js mttyd/git.js mttyd/grepfiles.js mttyd/fifo.js mttyd/atomic.js mttyd/opensessions.js mttyd/chatfeed.js mttyd/parsers.js mttyd/headless.js mttyd/livestate.js mttyd/harness.js mttyd/storage.js mttyd/storageinfo.js mttyd/tmpclean.js mttyd/procs.js mttyd/metrics.js mttyd/profile-top.mjs mttyd/mtty-metrics.mjs mttyd/transcript.js mttyd/usage.js mttyd/planusage.js mttyd/system-update.js mttyd/huggingface.js mttyd/sessionstate.js mttyd/attachments.js mttyd/tools.js mttyd/agents.js mttyd/subagent-stats.js mttyd/agy-subagents.js mttyd/delegates.js mttyd/mtty-delegate.mjs mttyd/stores.js mttyd/search.js mttyd/titles.js mttyd/chatsize.js mttyd/usagehistory.js mttyd/schedules.js mttyd/voice.js mttyd/fastnode.js mttyd/projecticon.js mttyd/external.js mttyd/notes.js mttyd/ptyhost-client.mjs mttyd/prebuilt/mtty-ptyhost mttyd/codex-bridge.mjs mttyd/opencode-bridge.mjs mttyd/acp-bridge.mjs mttyd/pi-rpc-bridge.mjs mttyd/skills.mjs mttyd/mcp.mjs mttyd/agent-config.mjs mttyd/permission.js mttyd/local-commands.js mttyd/hook.mjs mttyd/screen.js mttyd/workspaces.js mttyd/pi-bridge.ts mttyd/mtty-svc.mjs mttyd/mtty-systemctl.mjs mttyd/mtty-run.mjs mttyd/mtty-api.mjs mttyd/mcp-phone.mjs mttyd/mtty-screen.mjs mttyd/mtty-browser.mjs mttyd/mtty-help.mjs mttyd/mtty-as-user.sh mttyd/package.json "$W/"
# Every relative import of a packed file must be packed too: a missing one stops mttyd at start.
for f in "$W"/*.js "$W"/*.mjs; do
  for m in $(grep -ho "from '\./[^']*'" "$f" | sed "s/from '\.\///; s/'//"); do
    [ -e "$W/$m" ] || { echo "pack-mttyd: $(basename "$f") imports $m, which is not packed" >&2; exit 1; }
  done
done
# mtty-hook: the C version of hook.mjs. Build it on arm64 when gcc exists; without it, the server uses hook.mjs.
if [ "$(uname -m)" = aarch64 ] && command -v gcc >/dev/null && [ tools/mtty-hook/mtty-hook.c -nt mttyd/prebuilt/mtty-hook ]; then sh tools/mtty-hook/build.sh; fi
[ -x mttyd/prebuilt/mtty-hook ] && cp mttyd/prebuilt/mtty-hook "$W/"
cp -r mttyd/shell mttyd/modules mttyd/desktop mttyd/help "$W/"
tar -xzf mttyd/prebuilt/node_modules-arm64.tar.gz -C "$W"
# The module scripts also go into the APK assets (a build copy, not tracked: mttyd/modules is the one source).
mkdir -p app/src/main/assets/modules
cp mttyd/modules/*.sh app/src/main/assets/modules/
tar -cf app/src/main/assets/mttyd.tar -C "$W" .
rm -rf "$W"
ls -la app/src/main/assets/mttyd.tar
