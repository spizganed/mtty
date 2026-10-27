#!/data/data/com.termux/files/usr/bin/bash
# Dev only: start agentd in Termux and put its token on the clipboard for the app.
# The bundled core replaces this script.
set -euo pipefail
cd "$(dirname "$0")/../agentd"
[ -d node_modules ] || npm install
if pgrep -f 'node server.js' >/dev/null; then echo "agentd runs already"; else
  setsid nohup node server.js >"${TMPDIR:-/tmp}/agentd.log" 2>&1 &
  sleep 1
fi
termux-clipboard-set < ~/.config/purrminal/token && echo "token is on the clipboard"
