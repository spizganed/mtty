#!/bin/sh
# Shows the errors and crashes of both apps that are new since the last run (docs/LOGS.md, "New errors at session start").
# The SessionStart hook in .claude/settings.json runs it. With no phone on adb, it prints only the errors of this system.
# --all: ignore the last run and show the last 24 hours.
# Sources:
#   mtty dev (debug, run-as works): files/logs/app.log (E lines), files/crashes, errors.log of its Linux system.
#   mtty (release, no run-as): the crash buffer of logcat, and ~/.config/mtty/errors.log when this shell runs in its system.
DEV=com.spizganed.mtty.dev
REL=com.spizganed.mtty
STATE="${MTTY_ERRORS_STATE:-$HOME/.cache/mtty-app-errors.since}" # run.sh of the scenarios keeps its own
now=$(date -u +%Y-%m-%dT%H:%M:%S)
if [ "$1" = "--all" ] || [ ! -f "$STATE" ]; then since=$(date -u -d '24 hours ago' +%Y-%m-%dT%H:%M:%S); else since=$(cat "$STATE"); fi
out=""
add() { [ -n "$2" ] && out="$out
== $1
$2"; }
# Lines that start with an ISO time newer than $since, each with at most 3 lines of its stack (indented lines).
newer() { awk -v s="$since" '/^[0-9]{4}-[0-9]{2}-[0-9]{2}T/ { keep = (substr($0, 1, 19) > s); n = 0; if (keep) print; next } keep && n++ < 3' | head -n 40; }

add "errors.log of this system (mttyd)" "$(newer < "$HOME/.config/mtty/errors.log" 2>/dev/null)"

if command -v adb >/dev/null 2>&1 && [ "$(timeout 5 adb get-state 2>/dev/null)" = device ]; then
  dev() { timeout 10 adb shell "run-as $DEV $*" 2>/dev/null; }
  if dev true; then
    add "mtty dev: app.log errors" "$(dev cat files/logs/app.log | awk '/^[0-9]{4}-/ { e = ($2 == "E") } e' | newer)"
    distro=$(dev cat shared_prefs/mtty.xml | sed -n 's/.*name="distro">\([a-z]*\)<.*/\1/p')
    [ -n "$distro" ] && add "mtty dev: errors.log of its system (mttyd)" "$(dev cat "files/$distro/root/.config/mtty/errors.log" | newer)"
    for f in $(dev ls files/crashes); do
      t=$(dev cat "files/crashes/$f" | sed -n 's/^Time: //p' | cut -c1-19)
      [ -n "$t" ] && [ "$t" \> "$since" ] && add "mtty dev: crash report $f" "$(dev cat "files/crashes/$f" | sed -n '2,4p;7,9p')"
    done
  fi
  # The release app has no run-as: its crashes come from the crash buffer of logcat (the Dev app has its crash reports above).
  # Each crash starts with "FATAL EXCEPTION", then "Process: <package>, PID: n". The time is local: date turns it into UTC.
  crashes=$(timeout 10 adb logcat -b crash -d -v year 2>/dev/null | awk -v s="$since" -v rel="$REL" '
    / E AndroidRuntime: FATAL EXCEPTION/ { show = 0; n = 0; next }
    / E AndroidRuntime: Process: / { if (index($0, "Process: " rel ",")) { cmd = "date -u -d \"" $1 " " $2 "\" +%Y-%m-%dT%H:%M:%S"; cmd | getline t; close(cmd); show = (t > s) } }
    show && / E AndroidRuntime: / && n++ < 4 { print }' | head -n 24)
  add "mtty (release): crashes in logcat" "$crashes"
fi

mkdir -p "$(dirname "$STATE")" && echo "$now" > "$STATE"
if [ -n "$out" ]; then
  echo "New errors and crashes of the mtty apps since $since UTC. Look at each one before other work:$out"
fi
exit 0
