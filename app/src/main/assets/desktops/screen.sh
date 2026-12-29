# The shared start of each desktop: the X screen and the environment. A start.sh sources it.
# MTTY_W and MTTY_H: the size of the phone screen in landscape (the app sets them).
# The app sets MTTY_DISPLAY and the ports: the release and the Dev app share the network, so each has its own.
DN=${MTTY_DISPLAY:-2}; export MTTY_FB_PORT=${MTTY_FB_PORT:-5903}
export DISPLAY=:$DN XDG_RUNTIME_DIR=/tmp/xdg
# OpenGL on the Adreno GPU when gpu.sh installed its Mesa. With our Xvfb (DRI3, spizganed/mtty-xvfb) the
# Adreno driver runs directly; with the distro Xvfb it goes through Zink. Else OpenGL runs on the CPU.
# MTTY_NATIVE_X=1: the app runs the native X server on :2 already (docs/DESKTOP.md, "A native X server"). It has DRI3.
XVFB=Xvfb
# The native server has GLX with direct rendering (v5), but SDL and Qt keep EGL: it is the path that the benchmark measured.
[ -n "${MTTY_NATIVE_X:-}" ] && export SDL_VIDEO_X11_FORCE_EGL=1 QT_XCB_GL_INTEGRATION=xcb_egl
if [ -e /etc/mtty-gpu ] && [ -n "${MTTY_NATIVE_X:-}" ]; then
  export MESA_LOADER_DRIVER_OVERRIDE=kgsl
elif [ -e /etc/mtty-gpu ] && [ -x /usr/local/bin/Xvfb-mtty ]; then
  XVFB=/usr/local/bin/Xvfb-mtty
  export MESA_LOADER_DRIVER_OVERRIDE=kgsl
elif [ -e /etc/mtty-gpu ]; then
  export MESA_LOADER_DRIVER_OVERRIDE=zink LIBGL_KOPPER_DRI2=1 MESA_VK_WSI_DEBUG=sw
else
  export LIBGL_ALWAYS_SOFTWARE=1
fi
mkdir -p "$XDG_RUNTIME_DIR"; chmod 700 "$XDG_RUNTIME_DIR"
# The scale of the desktop: 2 (200 %) by default; the phone screen has small pixels. Put another number (1, 1.5) in
# /root/.config/mtty/desktop-scale to change it. Qt and Plasma read QT_SCREEN_SCALE_FACTORS; startplasma-x11 sets it
# from kdeglobals. GTK (Firefox, XFCE) takes only whole numbers in GDK_SCALE.
# With a smaller X screen (desktop-width) the default scale shrinks in step: 2 at 2400 px, 1.33 at 1600 px. Firefox takes the
# fraction through layout.css.devPixelsPerPx (firefox.sh, mtty.cfg); GDK_SCALE stays whole.
SCALE=$(cat /root/.config/mtty/desktop-scale 2>/dev/null || awk -v w="${MTTY_W:-2400}" 'BEGIN{s=int(2*w/2400*100+0.5)/100; print (s>2?2:s)}')
export QT_SCREEN_SCALE_FACTORS="$SCALE" GDK_SCALE="${SCALE%%.*}"
[ "${GDK_SCALE:-0}" -lt 1 ] && export GDK_SCALE=1
command -v kwriteconfig6 >/dev/null && kwriteconfig6 --file kdeglobals --group KScreen --key ScaleFactor "$SCALE"
# Keep the desktop off the slowest cores (video drops frames in bursts when a thread lands on one). The programs inherit the pin.
FAST=$(for f in /sys/devices/system/cpu/cpu[0-9]*/cpufreq/cpuinfo_max_freq; do c=${f%/cpufreq*}; echo "${c##*cpu} $(cat "$f" 2>/dev/null)"; done | sort -k2 -n | awk '{c[NR]=$1; f[NR]=$2} END{for(i=1;i<=NR;i++) if(f[i]>f[1]) printf "%s%s",(n++?",":""),c[i]}')
[ -n "$FAST" ] && command -v taskset >/dev/null && taskset -cp "$FAST" $$ >/dev/null 2>&1
# A higher priority for the programs that play video (Firefox, VLC) and for the X server. A thread starts at the priority of its
# process, so a loop raises the new threads, all with one renice.
( seen=' '; while kill -0 $$ 2>/dev/null && sleep 4; do now=' '; new=''
    for p in $(pgrep -x 'firefox-bin|vlc') $(pgrep -f 'Xvfb|libmtty-xvfb'); do for t in /proc/$p/task/*; do
      t=${t##*/}; [ "$t" = '*' ] && continue # the program is gone
      now="$now$t "; case $seen in *" $t "*) ;; *) new="$new $t";; esac; done; done
    [ -n "$new" ] && renice -n -8 -p $new >/dev/null 2>&1; seen=$now; done ) &
W=${MTTY_W:-2400}; H=${MTTY_H:-1080}
# The terminal of the desktop gives the same setup as a mtty window: PATH, IS_SANDBOX and the shell (mttyd writes mtty-shell).
export PATH="/usr/games:$HOME/.opencode/bin:$HOME/.local/bin:$PATH" IS_SANDBOX=1
[ -x /usr/local/bin/mtty-shell ] && export SHELL=/usr/local/bin/mtty-shell
# VLC: in mtty it does not find its plugins by itself, and it stops when it runs as root (the desktop runs as root).
for d in /usr/lib/*/vlc/plugins; do [ -d "$d" ] && export VLC_PLUGIN_PATH="$d"; done
# VLC video output. "xcb_x11" drops no frames (measured 2026-11-06), but it needs SysV shared memory. Where shmget fails
# ("Function not implemented"), it makes no picture at all: use "gl" there. We set only the values we wrote ourselves.
mkdir -p /root/.config/vlc
if python3 -c 'import ctypes,sys;c=ctypes.CDLL(None);i=c.shmget(0,4096,0o1600);i>=0 and c.shmctl(i,0,None);sys.exit(i<0)' 2>/dev/null; then VOUT=xcb_x11; else VOUT=gl; fi
if grep -q -E '^vout=(xcb_x11|gl)$' /root/.config/vlc/vlcrc 2>/dev/null; then sed -i "s|^vout=.*|vout=$VOUT|" /root/.config/vlc/vlcrc
elif grep -q '^vout=' /root/.config/vlc/vlcrc 2>/dev/null; then :
elif grep -q '^#vout=' /root/.config/vlc/vlcrc 2>/dev/null; then sed -i "s|^#vout=.*|vout=$VOUT|" /root/.config/vlc/vlcrc
else printf '[core]\nvout=%s\n' "$VOUT" >> /root/.config/vlc/vlcrc; fi
grep -q geteuid /usr/bin/vlc 2>/dev/null && LC_ALL=C sed -i 's/geteuid/getppid/' /usr/bin/vlc
# Firefox: its sandbox needs user namespaces, which an app does not have.
export MOZ_SHM_NO_SEALS=1 MOZ_FAKE_NO_SANDBOX=1 MOZ_DISABLE_CONTENT_SANDBOX=1 MOZ_DISABLE_GMP_SANDBOX=1 MOZ_DISABLE_RDD_SANDBOX=1 MOZ_DISABLE_SOCKET_PROCESS_SANDBOX=1
# MTTY_VNC=1 forces Xvnc (for a comparison of the two paths).
# The sound: PulseAudio with a pipe sink. It writes raw PCM (16 bit, 48 kHz, stereo) into /tmp/mtty-audio, and the
# app plays that FIFO. Programs reach PulseAudio on its TCP port (PULSE_SERVER). -n: no default.pa, only these modules.
# Every Android app can reach 127.0.0.1, so the port needs the PulseAudio cookie (~/.config/pulse/cookie, made at the first
# start): programs of this Linux system read it, other apps cannot. No auth-anonymous: it let any app record and load modules.
if command -v pulseaudio >/dev/null; then
  pkill -f 'file=/tmp/mtty-audio' 2>/dev/null; rm -f /tmp/mtty-audio
  # Every app shares the network of the phone: take a free port, not a fixed one.
  PAPORT=$(python3 -c 'import socket;s=socket.socket();s.bind(("127.0.0.1",0));print(s.getsockname()[1])' 2>/dev/null || echo 4713)
  pulseaudio --daemonize=no --exit-idle-time=-1 --disallow-exit -n --use-pid-file=no \
    --load="module-native-protocol-tcp listen=127.0.0.1 port=$PAPORT auth-cookie-enabled=1" \
    --load="module-pipe-sink file=/tmp/mtty-audio format=s16le rate=48000 channels=2 sink_name=mtty" >/tmp/pulse.log 2>&1 &
  echo $PAPORT > /tmp/mtty-pulse-port; export PULSE_SERVER=tcp:127.0.0.1:$PAPORT
  # Programs that run as "user" (mtty-as-user: a browser) need the cookie in their own home.
  for i in 1 2 3 4 5 6 7 8 9 10; do [ -s /root/.config/pulse/cookie ] && break; sleep 0.3; done
  id user >/dev/null 2>&1 && install -D -m 600 -o user -g user /root/.config/pulse/cookie /home/user/.config/pulse/cookie 2>/dev/null
fi
if [ -n "${MTTY_NATIVE_X:-}" ] && python3 -c 'import Xlib' 2>/dev/null; then
  python3 /opt/mtty/mttyd/desktop/fb.py >/tmp/mtty-fb.log 2>&1 &
elif [ -z "$MTTY_VNC" ] && command -v Xvfb >/dev/null && python3 -c 'import Xlib' 2>/dev/null; then
  rm -rf /tmp/mtty-fb; mkdir -p /tmp/mtty-fb
  "$XVFB" ":$DN" -screen 0 "${W}x${H}x24" -fbdir /tmp/mtty-fb -dpi 144 -nolisten tcp +extension DAMAGE +extension XFIXES +extension XTEST >/tmp/xvfb.log 2>&1 &
  for i in 1 2 3 4 5 6 7 8 9 10; do [ -e /tmp/.X11-unix/X$DN ] && break; sleep 0.5; done
  python3 /opt/mtty/mttyd/desktop/fb.py >/tmp/mtty-fb.log 2>&1 &
else
  # The password is the first 8 characters of the secret that the app wrote (VNC authentication uses 8).
  head -c 8 /root/.config/mtty/desktop-token | vncpasswd -f > /tmp/mtty-vncpass; chmod 600 /tmp/mtty-vncpass
  Xvnc ":$DN" -geometry "${W}x${H}" -depth 24 -SecurityTypes VncAuth -PasswordFile /tmp/mtty-vncpass -localhost yes -rfbport "${MTTY_VNC_PORT:-5902}" -dpi 144 -AlwaysShared >/tmp/xvnc.log 2>&1 &
  sleep 3
fi
