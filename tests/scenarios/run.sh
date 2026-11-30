#!/bin/sh
# Runs the scenario tests on the Dev app, on a hidden display, and fails on a new error or crash.
#   sh tests/scenarios/run.sh                 all scenarios
#   sh tests/scenarios/run.sh menu-drawer     only the named ones
#   sh tests/scenarios/run.sh --list ...      print the scenarios that the other arguments pick, and run none
#   sh tests/scenarios/run.sh --since <ref>   only the scenarios whose "# covers:" pattern matches a file changed since <ref>
#                                             (all when a shared file changed: lib.sh, run.sh, a Gradle file, the manifest)
#   sh tests/scenarios/run.sh --failed        only the scenarios that failed in the last run
# Needs: the Dev app installed (sh gradlew assembleDebug, adb install -r), pp and pt (agentADB).
cd "$(dirname "$0")" || exit 2
REPO=$(cd ../.. && pwd)
export MTTY_ERRORS_STATE="${TMPDIR:-/tmp}/mtty-scenarios.since" # the session-start marker stays as it is
export PATH="$HOME/projects/agentADB/bin:$HOME/projects/agentADB/mtty/bin:$HOME/Projects/agentADB/bin:$HOME/Projects/agentADB/mtty/bin:$PATH"
export PP_PKG=com.spizganed.mtty.dev
export PP_OUT="${PP_OUT:-${TMPDIR:-/tmp}/mtty-scenarios}"
mkdir -p "$PP_OUT"
LIST=; [ "${1:-}" = --list ] && { LIST=1; shift; }
all=$(echo $(ls ./*.sh | sed 's|^\./||; s|\.sh$||' | grep -vxE 'lib|run'))
if [ "${1:-}" = --since ]; then
  [ -n "${2:-}" ] || { echo "run.sh --since <git ref>"; exit 2; }
  changed=$(git -C "$REPO" diff --name-only "$2"...HEAD) || exit 2
  if printf '%s\n' "$changed" | grep -qE '^tests/scenarios/(lib|run)\.sh$|build\.gradle|gradle/|AndroidManifest\.xml'; then
    names=$all
  else
    names=""
    for n in $all; do
      pat=$(sed -n 's/^# covers: //p' "$n.sh")
      if printf '%s\n' "$changed" | grep -qxF "tests/scenarios/$n.sh" || { [ -n "$pat" ] && printf '%s\n' "$changed" | grep -qE "$pat"; }; then
        names="$names $n"
      fi
    done
  fi
  [ -n "$names" ] || { echo "no scenario covers the changes since $2"; exit 0; }
  echo "scenarios for the changes since $2:$names"
elif [ "${1:-}" = --failed ]; then
  names=$(cat "$PP_OUT/failed" 2>/dev/null)
  [ -n "$names" ] || { echo "no failed scenario in the last run"; exit 0; }
else
  names="$*"
  [ -n "$names" ] || names=$all
fi
[ -z "$LIST" ] || { echo $names; exit 0; }
# The errors before the run do not count: read them once, so app-errors.sh shows only the new ones at the end.
sh "$REPO/scripts/app-errors.sh" >/dev/null
pp display hidden >/dev/null 2>&1 || { echo "no hidden display"; exit 2; }
# One cold start for the run. Between scenarios, the menu goes back to Chats; only after a failure does the app start again.
# restart: a cold start; it waits for the Chats page and for mttyd (pt) to answer, at most 30 s each.
restart() {
  adb shell am force-stop "$PP_PKG"; pp open >/dev/null 2>&1; pp wait Chats 30 >/dev/null 2>&1
  for _ in $(seq 1 30); do pt sessions >/dev/null 2>&1 && break; sleep 1; done
}
home() {
  pp front >/dev/null 2>&1 || return 1
  pp wait "Search, or codex: text" 1 >/dev/null 2>&1 && return 0
  { pp tap "Open menu" >/dev/null 2>&1 || pp tap "Open sessions" >/dev/null 2>&1; } || return 1
  pp wait "Close Sessions" 5 >/dev/null 2>&1 && pp settle Chats 5 >/dev/null 2>&1 && pp tap Chats >/dev/null 2>&1 && pp wait "Search, or codex: text" 5 >/dev/null 2>&1
}
restart
pass=0; failed=""; fresh=1
for n in $names; do
  echo "== $n"
  # Each scenario starts on the Chats page: a failed one must not leave the next on the wrong screen.
  [ "$fresh" = 1 ] || home || restart
  fresh=0
  t0=$(date +%s)
  if SCENARIO=$n timeout 600 sh -c ". ./lib.sh; . ./$n.sh"; then pass=$((pass + 1)); echo "ok ($(($(date +%s) - t0)) s)"
  else failed="$failed $n"; echo "failed ($(($(date +%s) - t0)) s)"; restart; fresh=1; fi
done
errors=$(sh "$REPO/scripts/app-errors.sh")
pp display off >/dev/null 2>&1
[ -n "$errors" ] && { echo "$errors"; failed="$failed (new-errors)"; }
echo "passed: $pass${failed:+, failed:$failed}"
# --failed runs these again. A scenario that passes now leaves the list.
echo "$failed" | sed 's/ (new-errors)//' > "$PP_OUT/failed"
[ -z "$failed" ]
