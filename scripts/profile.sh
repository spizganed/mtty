#!/bin/sh
# On-demand profile of the mtty app. It replaces the in-app Metrics page.
# Usage: sh scripts/profile.sh gfx|mem|io|trace [seconds]
# PKG selects the app (default: the Dev app). For frame and start-up numbers, use a build with -PmttyProfile:
# that build is not debuggable, so ART runs it at about release speed.
set -eu
PKG=${PKG:-com.spizganed.mtty.dev}
OUT=${OUT:-/sdcard/Download/ADB}
cmd=${1:-}
secs=${2:-10}

case "$cmd" in
gfx)
  # Reset the frame counters, wait, then print the frame percentiles and the jank share.
  adb shell dumpsys gfxinfo "$PKG" reset >/dev/null
  echo "Use the app for $secs s..."
  sleep "$secs"
  adb shell dumpsys gfxinfo "$PKG" | grep -E 'Total frames rendered|Janky frames|50th percentile|90th percentile|95th percentile|99th percentile' \
    || echo "No frames. Keep $PKG in front while the timer runs."
  ;;
mem)
  adb shell dumpsys meminfo "$PKG" | sed -n '/App Summary/,/TOTAL SWAP/p'
  ;;
io)
  # Disk reads and writes, and resident memory, of each process in this Linux system over the interval.
  snap() {
    for d in /proc/[0-9]*; do
      [ -r "$d/io" ] || continue
      r=$(sed -n 's/^read_bytes: //p' "$d/io" 2>/dev/null) || continue
      w=$(sed -n 's/^write_bytes: //p' "$d/io" 2>/dev/null) || continue
      rss=$(cut -d' ' -f2 "$d/statm" 2>/dev/null) || continue
      echo "${d#/proc/} ${r:-0} ${w:-0} ${rss:-0} $(tr '\0' ' ' < "$d/cmdline" 2>/dev/null | cut -c1-60)"
    done
  }
  a=$(mktemp); b=$(mktemp)
  snap > "$a"; sleep "$secs"; snap > "$b"
  page=$(getconf PAGESIZE)
  echo "pid read_KB write_KB rss_delta_KB command  (over $secs s)"
  awk -v page="$page" 'NR==FNR { r[$1]=$2; w[$1]=$3; m[$1]=$4; next }
    ($1 in r) { dr=($2-r[$1])/1024; dw=($3-w[$1])/1024; dm=($4-m[$1])*page/1024
      if (dr>0 || dw>0 || dm!=0) { c=""; for (i=5;i<=NF;i++) c=c" "$i; printf "%s %d %d %d%s\n", $1, dr, dw, dm, c } }' "$a" "$b" | sort -k3 -n -r | head -20
  rm -f "$a" "$b"
  ;;
trace)
  # A Perfetto system trace with the app's frames, scheduling and binder calls. Open the file in ui.perfetto.dev.
  f="mtty-$(date +%Y%m%d-%H%M%S).perfetto-trace"
  adb shell perfetto -o "/data/misc/perfetto-traces/$f" -t "${secs}s" --app "$PKG" sched freq idle am wm gfx view binder_driver hal dalvik
  adb shell mkdir -p "$OUT"
  adb shell cp "/data/misc/perfetto-traces/$f" "$OUT/$f"
  echo "$OUT/$f"
  ;;
*)
  echo "Usage: sh scripts/profile.sh gfx|mem|io|trace [seconds]" >&2
  exit 2
  ;;
esac
