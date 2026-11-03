# Installs Firefox. An install.sh sources it. Debian has Firefox ESR. Ubuntu's firefox package is a snap, and snaps do
# not run under proot: Mozilla's own apt repository has the real package (arm64 too). Other distros: their own package.
. /etc/os-release
case "$ID" in
  debian) apt-get -y install --no-install-recommends firefox-esr ;;
  ubuntu)
    install -d -m 0755 /etc/apt/keyrings
    curl -fsSL https://packages.mozilla.org/apt/repo-signing-key.gpg -o /etc/apt/keyrings/packages.mozilla.org.asc
    echo "deb [signed-by=/etc/apt/keyrings/packages.mozilla.org.asc] https://packages.mozilla.org/apt mozilla main" > /etc/apt/sources.list.d/mozilla.list
    printf 'Package: *\nPin: origin packages.mozilla.org\nPin-Priority: 1000\n' > /etc/apt/preferences.d/mozilla
    apt-get update
    # firefox-esr: Firefox 157 crashes its content processes under proot ("Shared memory PlatformHandle is not safe to map"). ESR 153 runs.
    apt-get -y install --no-install-recommends firefox-esr ;;
  fedora) dnf -y install firefox ;;
  alpine) apk add firefox ;;
  arch) pacman -S --noconfirm --needed firefox ;;
esac
