#!/bin/sh
# Desktop benchmark (docs/DESKTOP.md, "Benchmark"). Run it on the phone host, while the desktop of the Dev app shows.
# It plays 2 videos in VLC (720p60 and 1080p60, about 30 s each) and runs the game Neverball for 20 s at full screen.
# Results: the video frames that VLC shows per second, the game frames per second (Mesa GALLIUM_HUD), and the
# frames per second that reach the app (the "fb" lines of the debug log). The first run installs VLC, ffmpeg and
# Neverball and downloads Big Buck Bunny (CC BY 3.0, Blender Foundation, about 350 MB) into ~/bench of the guest.
# GUEST: the ssh name of the Dev Linux system (docs: dev-app-ssh).
set -e
GUEST=${GUEST:-mtty-dev}
G() { ssh "$GUEST" "$@"; }
G 'pgrep -f "Xvfb.* :2 " >/dev/null' || { echo "The desktop does not run. Open it in the Dev app first."; exit 1; }

# The setup: the programs, the 2 clips (30 s from minute 1), and the Neverball settings (full screen, no vsync).
G 'set -e
command -v vlc ffmpeg >/dev/null && [ -x /usr/games/neverball ] || DEBIAN_FRONTEND=noninteractive apt-get install -y -q --no-install-recommends vlc ffmpeg neverball >/dev/null
# VLC stops when it runs as root. The desktop runs as root.
grep -q geteuid /usr/bin/vlc && sed -i "s/geteuid/getppid/" /usr/bin/vlc
mkdir -p ~/bench ~/.neverball && cd ~/bench
if [ ! -e bbb-720p60.mp4 ]; then
  curl -sSfL -o bbb.zip https://download.blender.org/demo/movies/BBB/bbb_sunflower_1080p_60fps_normal.mp4.zip
  python3 -m zipfile -e bbb.zip . && rm bbb.zip
  ffmpeg -v error -y -ss 60 -t 30 -i bbb_sunflower_1080p_60fps_normal.mp4 -c copy -an bbb-1080p60.mp4
  ffmpeg -v error -y -i bbb-1080p60.mp4 -vf scale=1280:720 -c:v libx264 -preset veryfast -crf 20 bbb-720p60.mp4
  rm bbb_sunflower_1080p_60fps_normal.mp4
fi
printf "fullscreen 1\nwidth 2400\nheight 1080\nvsync 0\nfps 1\naudio 0\n" > ~/.neverball/neverballrc'

# The environment of the desktop. screen.sh starts Xvfb again: do not source it, copy its GPU choice.
# VLC does not find its plugins in mtty without VLC_PLUGIN_PATH.
ENV='export DISPLAY=:2 XDG_RUNTIME_DIR=/tmp/xdg PULSE_SERVER=tcp:127.0.0.1:$(cat /tmp/mtty-pulse-port) VLC_PLUGIN_PATH=$(ls -d /usr/lib/*/vlc/plugins) SDL_VIDEO_X11_FORCE_EGL=1
if [ -e /etc/mtty-gpu ] && [ -x /usr/local/bin/Xvfb-mtty ]; then export MESA_LOADER_DRIVER_OVERRIDE=kgsl
elif [ -e /etc/mtty-gpu ]; then export MESA_LOADER_DRIVER_OVERRIDE=zink LIBGL_KOPPER_DRI2=1 MESA_VK_WSI_DEBUG=sw
else export LIBGL_ALWAYS_SOFTWARE=1; fi'

# The "fb N frames/s" lines of the app while a test runs. The log buffer of the phone is small: record it as it comes.
LOG=$(mktemp)
trap 'rm -f "$LOG"' EXIT
mark() { adb logcat -T 1 -s Desktop >"$LOG" 2>/dev/null & echo $!; }
# The median of the lines, with the lowest and the highest.
appfps() { kill "$1" 2>/dev/null; sed -n 's/.*fb \([0-9.]*\) frames.*/\1/p' "$LOG" | sort -n |
  awk '{a[NR]=$1} END{if (NR) printf "app %s frames/s (%s to %s)", a[int((NR+1)/2)], a[1], a[NR]; else printf "app: no log (not the Dev app?)"}'; }

video() {
  m=$(mark)
  r=$(G "$ENV"'
    # The frames that play: the length times the frame rate. The packet count is higher: the cut starts at a keyframe.
    sec=$(ffprobe -v error -show_entries format=duration -of csv=p=0 ~/bench/'"$1"' | cut -d. -f1)
    n=$(( sec * $(ffprobe -v error -select_streams v -show_entries stream=avg_frame_rate -of csv=p=0 ~/bench/'"$1"' | cut -d/ -f1) ))
    timeout 45 vlc -vv -I dummy --fullscreen --play-and-exit --no-video-title-show ~/bench/'"$1"' >/tmp/bench-vlc.log 2>&1 || true
    lost=$(grep -cE "picture is too late|dropping frame" /tmp/bench-vlc.log || true)
    vout=$(sed -n "s/.*using vout display module \"\(.*\)\"/\1/p" /tmp/bench-vlc.log | head -1)
    echo "$n $sec $lost $vout"')
  set -- "$1" $r
  echo "$1: VLC shows $(( ($2 - $4) / $3 )) of $(( $2 / $3 )) frames/s ($4 of $2 lost, vout $5); $(appfps "$m")"
}

game() {
  m=$(mark)
  r=$(G "$ENV"'
    rm -rf /tmp/bench-hud; mkdir -p /tmp/bench-hud
    GALLIUM_HUD=fps GALLIUM_HUD_DUMP_DIR=/tmp/bench-hud /usr/games/neverball -l map-medium/drops.sol >/tmp/bench-nb.log 2>&1 &
    sleep 20; kill -9 $! 2>/dev/null
    # The first 3 s are the level start: leave them out.
    tail -n +4 /tmp/bench-hud/fps 2>/dev/null | sort -n | awk "{a[NR]=\$1} END{if (NR) printf \"%.0f fps (%.0f to %.0f)\", a[int((NR+1)/2)], a[1], a[NR]; else printf \"no fps (not a Gallium driver?)\"}"
    printf ", %s" "$(sed -n "s/GL renderer: //p" /tmp/bench-nb.log)"')
  echo "Neverball 2400x1080: $r; $(appfps "$m")"
}

video bbb-720p60.mp4
video bbb-1080p60.mp4
game
