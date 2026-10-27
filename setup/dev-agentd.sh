#!/data/data/com.termux/files/usr/bin/bash
# Dev only: start agentd in Termux and put its token on the clipboard for the app.
# "restart" stops a running agentd first. The userland under proot replaces this script.
set -euo pipefail
cd "$(dirname "$0")/../agentd"
[ -d node_modules ] || npm install
# The Claude Code launcher lives in ~/.local/bin; without it no claude window starts.
export PATH="$HOME/.local/bin:$PATH"
if [ "${1:-}" = restart ]; then pkill -f '^node server.js' || true; sleep 1; fi
if pgrep -f '^node server.js' >/dev/null; then echo "agentd runs already"; else
  setsid nohup node server.js >"${TMPDIR:-/tmp}/agentd.log" 2>&1 < /dev/null &
  sleep 1
  echo "agentd started, log in ${TMPDIR:-/tmp}/agentd.log"
fi
termux-clipboard-set < ~/.config/purrminal/token 2>/dev/null && echo "token is on the clipboard" || true
