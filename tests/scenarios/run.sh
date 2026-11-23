#!/bin/sh
# Runs the scenario tests on the Dev app, on a hidden display, and fails on a new error or crash.
#   sh tests/scenarios/run.sh            all scenarios
#   sh tests/scenarios/run.sh tab-bar    only the named ones
# Needs: the Dev app installed (sh gradlew assembleDebug, adb install -r), pp and pt (agentADB, agentADB-mtty).
cd "$(dirname "$0")" || exit 2
REPO=$(cd ../.. && pwd)
export MTTY_ERRORS_STATE="${TMPDIR:-/tmp}/mtty-scenarios.since" # the session-start marker stays as it is
export PATH="$HOME/projects/agentADB/bin:$HOME/projects/agentADB-mtty/bin:$HOME/Projects/agentADB/bin:$HOME/Projects/agentADB-mtty/bin:$PATH"
export PP_PKG=com.spizganed.mtty.dev
export PP_OUT="${PP_OUT:-${TMPDIR:-/tmp}/mtty-scenarios}"
mkdir -p "$PP_OUT"
names="$*"
[ -n "$names" ] || names=$(ls ./*.sh | sed 's|^\./||; s|\.sh$||' | grep -vxE 'lib|run')
# The errors before the run do not count: read them once, so app-errors.sh shows only the new ones at the end.
sh "$REPO/scripts/app-errors.sh" >/dev/null
pp display hidden >/dev/null 2>&1 || { echo "no hidden display"; exit 2; }
pp open >/dev/null 2>&1
pass=0; failed=""
for n in $names; do
  echo "== $n"
  # Each scenario starts on a fresh app at the Chats tab: a failed one must not leave the next on the wrong screen.
  adb shell am force-stop "$PP_PKG"; pp open >/dev/null 2>&1; pp wait Chats 30 >/dev/null 2>&1
  if SCENARIO=$n timeout 600 sh -c ". ./lib.sh; . ./$n.sh"; then pass=$((pass + 1)); echo "ok"
  else failed="$failed $n"; fi
done
errors=$(sh "$REPO/scripts/app-errors.sh")
pp display off >/dev/null 2>&1
[ -n "$errors" ] && { echo "$errors"; failed="$failed (new-errors)"; }
echo "passed: $pass${failed:+, failed:$failed}"
[ -z "$failed" ]
