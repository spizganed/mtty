#!/bin/sh
# Packs agentd for the app: server.js, package.json and the prebuilt node_modules (node-pty for arm64 glibc,
# N-API, built in Debian by tools/build-node-pty.sh) into an uncompressed tar: the APK packer unpacks .gz assets.
# Output: app/src/main/assets/agentd.tar.
# Run it after a change to agentd/server.js, before the app build.
set -eu
cd "$(dirname "$0")/.."
W=$(mktemp -d)
cp agentd/server.js agentd/parsers.js agentd/headless.js agentd/livestate.js agentd/harness.js agentd/storage.js agentd/transcript.js agentd/usage.js agentd/system-update.js agentd/huggingface.js agentd/sessionstate.js agentd/notes.js agentd/ptyhost.mjs agentd/ptyhost-client.mjs agentd/codex-bridge.mjs agentd/opencode-bridge.mjs agentd/acp-bridge.mjs agentd/skills.mjs agentd/permission.js agentd/local-commands.js agentd/hook.mjs agentd/screen.js agentd/workspaces.js agentd/pi-bridge.ts agentd/meowtty-svc.mjs agentd/meowtty-run.mjs agentd/meowtty-api.mjs agentd/meowtty-screen.mjs agentd/package.json "$W/"
cp -r agentd/shell agentd/modules agentd/desktop "$W/"
tar -xzf agentd/prebuilt/node_modules-arm64.tar.gz -C "$W"
# The module scripts also go into the APK assets (a build copy, not tracked: agentd/modules is the one source).
mkdir -p app/src/main/assets/modules
cp agentd/modules/*.sh app/src/main/assets/modules/
tar -cf app/src/main/assets/agentd.tar -C "$W" .
rm -rf "$W"
ls -la app/src/main/assets/agentd.tar
