#!/bin/sh
# The agent sweep: one chat-only turn for each agent in the Dev app, on a free model or a free tier, with a small tool call.
# It saves what the app receives (pt watch, raw) to <agent>.watch in the output folder; report.py sums them up.
#   sh tests/sweep/run.sh [out-dir] [agent ...]      (default: all agents, out-dir $TMPDIR/mtty-sweep)
#   python3 tests/sweep/report.py <out-dir>
# Free models only: the Dev system holds no paid key (the OpenRouter key spends: pick only :free models). Each turn waits up to 5 minutes.
export PATH="$HOME/projects/agentADB-mtty/bin:$HOME/Projects/agentADB-mtty/bin:$PATH" PT_HEADLESS=1
OUT=${1:-${TMPDIR:-/tmp}/mtty-sweep}; [ $# -gt 0 ] && shift
mkdir -p "$OUT"
FREE=openrouter/inclusionai/ling-3.2-flash:free
P='Run the shell command `echo sweep-ok` with your shell tool, then reply with one short sentence that says what it printed.'
agents=${*:-codex opencode pimono pi hermes antigravity cursor grok deepseek}
for h in $agents; do
  case $h in opencode) m=opencode/deepseek-v4.1-flash-free ;; pimono|pi|deepseek) m=$FREE ;; *) m= ;; esac
  # Antigravity asks before each shell command, and the sweep answers no permission card: bypass mode lets the turn end.
  case $h in antigravity|cursor) mode=bypassPermissions ;; *) mode= ;; esac
  name=$(PT_MODE=$mode timeout 60 pt new "sw-$h" /root/projects/sandbox "$h" $m 2>&1 | tail -1)
  echo "$h -> $name"
  sleep 10
  timeout 30 pt send "$name" "$P"
  PT_RAW=1 timeout 330 pt watch "$name" 300 > "$OUT/$h.watch" 2>&1
  timeout 30 pt kill "$name"
done
