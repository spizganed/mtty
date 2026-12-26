#!/bin/sh
# Module: Sound. Programs in the terminal and your agents play sound on this phone (PulseAudio, run by mttyd).
# Safe to run again. This script only installs packages: mttyd starts PulseAudio and writes its settings.
set -eu
# An older mtty ran PulseAudio as the service "sound". That block leaves the file, and every other line stays.
# This step comes first: it needs no network.
f="$HOME/.config/mtty/services.toml"
if grep -q '^[[:space:]]*\[service\.sound\]' "$f" 2>/dev/null; then
  new=$(awk '
    /^[[:space:]]*\[/ { skip = /^[[:space:]]*\[service\.sound[].]/; if (!skip) printf "%s", held; held = "" }
    !skip { print; next }
    /^[[:space:]]*(#|$)/ { held = held $0 "\n"; next }
    { held = "" }
    END { printf "%s", held }
  ' "$f")
  printf '%s\n' "$new" > "$f"
fi
if command -v apt-get >/dev/null; then
  export DEBIAN_FRONTEND=noninteractive
  apt-get update >/dev/null 2>&1 || true
  apt-get -y install --no-install-recommends pulseaudio pulseaudio-utils libasound2-plugins
  # Programs that use ALSA only play through PulseAudio too. A file of the user stays.
  [ -e /etc/asound.conf ] || printf 'pcm.!default {\n  type pulse\n}\nctl.!default {\n  type pulse\n}\n' > /etc/asound.conf
elif command -v pacman >/dev/null; then pacman -S --noconfirm --needed pulseaudio
else dnf -y install pulseaudio pulseaudio-utils; fi
echo "Sound is ready"
