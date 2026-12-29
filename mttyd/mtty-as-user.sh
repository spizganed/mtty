#!/bin/sh
# mtty-as-user: runs a program as the normal user "user" (uid 1000), for a program that refuses root (makepkg, Homebrew,
# a browser, PostgreSQL). With no program: a login shell of the user. sudo works for the user, with no password: the whole
# Linux system is one Android app, so this opens no door. docs/ROOT-APPS.md.
#   mtty-as-user [program [args]]      MTTY_USER=<name> for another user name
U=${MTTY_USER:-user}
[ "$(id -u)" = 0 ] || exec "$@"   # a normal user already
chmod 755 / 2>/dev/null           # the root folder of the system is 0700: a user cannot enter it
F=/etc/sudoers.d/mtty-user
# This user has its rule. A whole first word, not a pattern: a dot in "a.ice" is no "any letter".
ruled() { awk -v u="$U" '$1 == u { f = 1 } END { exit !f }' $F 2>/dev/null; }
if ! ruled; then
  mkdir -p /etc/sudoers.d
  # One run at a time: two of them lost a rule. sudo reads no file with a dot in its name, as the lock and the new file.
  (
    flock 9
    id "$U" >/dev/null 2>&1 || useradd -m -s /bin/bash -u 1000 "$U" || useradd -m -s /bin/bash "$U" || exit 1
    # The unpack of the system and dpkg drop the setuid bit: give it back to sudo, and let the user use it.
    if command -v sudo >/dev/null 2>&1 && ! ruled; then
      chmod 4755 "$(readlink -f "$(command -v sudo)")" 2>/dev/null
      # One line for each user: another MTTY_USER takes no line away.
      # use_pty: sudo cannot make a terminal of its own under fastroot ("unable to allocate pty"), and it needs none here.
      { if [ -s $F ]; then cat $F; else echo 'Defaults !use_pty'; fi; echo "$U ALL=(ALL) NOPASSWD:ALL"; } > $F.new && chmod 440 $F.new && mv -f $F.new $F
    fi
    :
  ) 9>$F.lock || exit 1
fi
[ $# -eq 0 ] && exec runuser -l "$U"
# Stay in the current folder (makepkg reads its PKGBUILD there) when the user can read it.
runuser -u "$U" -- test -r . -a -x . 2>/dev/null || cd "/home/$U" 2>/dev/null
exec runuser -u "$U" -- env HOME="/home/$U" USER="$U" LOGNAME="$U" "$@"
