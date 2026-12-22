#!/bin/sh
# Module: Sound. Programs in the terminal and your agents play sound on this phone (PulseAudio as the service "sound").
# Safe to run again. The app plays the pipe /tmp/mtty-sound while the service runs. The desktop has its own sound.
set -eu
if command -v apt-get >/dev/null; then
  export DEBIAN_FRONTEND=noninteractive
  apt-get update >/dev/null 2>&1 || true
  apt-get -y install --no-install-recommends pulseaudio pulseaudio-utils
elif command -v pacman >/dev/null; then pacman -S --noconfirm --needed pulseaudio
else dnf -y install pulseaudio pulseaudio-utils; fi

# The socket needs no login: only programs of this Linux system can reach it.
mkdir -p /etc/pulse/client.conf.d "$HOME/.config/mtty"
cat > /etc/pulse/client.conf.d/mtty.conf <<'E'
default-server = unix:/tmp/mtty-pulse
autospawn = no
E
f="$HOME/.config/mtty/services.toml"
grep -q '^\[service\.sound\]' "$f" 2>/dev/null || cat >> "$f" <<'E'

[service.sound]
label = "Sound"
command = "exec pulseaudio --daemonize=no --exit-idle-time=-1 -n -F /etc/pulse/mtty.pa --use-pid-file=no"
autostart = true
restart = true
E
# Last: this file marks the module as installed. An idle sink stops, so silence costs no battery.
cat > /etc/pulse/mtty.pa <<'E'
load-module module-native-protocol-unix socket=/tmp/mtty-pulse auth-anonymous=1
load-module module-pipe-sink file=/tmp/mtty-sound sink_name=phone format=s16le rate=48000 channels=2
load-module module-suspend-on-idle timeout=1
E
echo "Sound is ready"
