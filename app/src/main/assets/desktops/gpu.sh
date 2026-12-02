# The GPU of a Snapdragon phone (Adreno) for the desktop. An install.sh sources it.
# Mesa of lfdevs/mesa-for-android-container (MIT) has Turnip, the Vulkan driver for Adreno over /dev/kgsl-3d0.
# The Adreno OpenGL driver needs DRI3 in the X server. spizganed/mtty-xvfb has an Xvfb with a small DRI3 for
# Debian 13 and Ubuntu 26.04: with it OpenGL runs in the Adreno driver. Other systems use the distro Xvfb, and OpenGL
# goes through Zink on Turnip. screen.sh turns this on when /etc/mtty-gpu exists. Delete that file to go back to the CPU.
# Measured (Adreno 810, glmark2-es2 800x600, 6 scenes): 291 with our Xvfb, 180 through Zink, 59 on the CPU.
MESA_TAG=mesa-27.0.0-devel-20261025-r1
XVFB_TAG=v6
[ -r /dev/kgsl-3d0 ] || { echo "No Adreno GPU (/dev/kgsl-3d0): the desktop uses the CPU."; return 0; }
. /etc/os-release
case "$ID:${VERSION_CODENAME:-$VERSION_ID}" in
  debian:trixie) pkg=debian_trixie ;;
  ubuntu:noble|ubuntu:questing|ubuntu:resolute) pkg=ubuntu_$VERSION_CODENAME ;;
  fedora:43|fedora:44) pkg=fedora_$VERSION_ID ;;
  *) echo "No GPU build for $ID ${VERSION_CODENAME:-$VERSION_ID}: the desktop uses the CPU."; return 0 ;;
esac
# The distro Mesa first: it brings the libraries that the new Mesa needs. Then the new files go over it.
case "$ID" in
  debian|ubuntu) apt-get -y install --no-install-recommends libegl-mesa0 libgbm1 libgl1-mesa-dri libglx-mesa0 mesa-libgallium mesa-vulkan-drivers libvulkan1 || true ;;
  fedora) dnf -y install mesa-dri-drivers mesa-vulkan-drivers mesa-libEGL mesa-libGL mesa-libgbm vulkan-loader || true ;;
esac
# SHA-256 of each tarball of $MESA_TAG. Change them with the tag.
case "$pkg" in
  debian_trixie) sha=41414e990483010bddd088c3ee6d13bbd50b62c9de06f21896539ba2c3e8383b ;;
  ubuntu_noble) sha=17e594d4b0a1b7a484a548054977992342b604195798080b95a36fbafa009f69 ;;
  ubuntu_questing) sha=49532999f3ae0491e808b3a1a703cf472e398f8f85391391796dccc11e2884f9 ;;
  ubuntu_resolute) sha=bf3eafc3dc4399f91b7a57dfe231586d9c61c4023a3d2d8f7b58244f3f07a5f8 ;;
  fedora_43) sha=25824487e5e0cf065e1cc0f54c328da07df50a035c330ab1bf14a9b0e333fd30 ;;
  fedora_44) sha=c2d0ad17be799e2f09f2c61ab93846c4cdb0a3ee7193febb73fac461b4078ba1 ;;
esac
file=mesa-for-android-container_${MESA_TAG#mesa-}_${pkg}_arm64.tar.gz
if curl -fL --retry 3 -o "/tmp/$file" "https://github.com/lfdevs/mesa-for-android-container/releases/download/$MESA_TAG/$file" \
  && echo "$sha  /tmp/$file" | sha256sum -c --quiet - && tar xzf "/tmp/$file" -C /; then
  rm -f "/tmp/$file"
  ldconfig 2>/dev/null || true
  # An update of the distro Mesa would put the old files back.
  case "$ID" in debian|ubuntu) apt-mark hold libegl-mesa0 libgbm1 libgl1-mesa-dri libglx-mesa0 mesa-libgallium mesa-vulkan-drivers ;; esac
  echo "$MESA_TAG" > /etc/mtty-gpu
  echo "GPU: $MESA_TAG installed."
  case "$ID:${VERSION_CODENAME:-}" in
    debian:trixie) xvfb=Xvfb-mtty-debian-13-arm64 ;;
    ubuntu:resolute) xvfb=Xvfb-mtty-ubuntu-26.04-arm64 ;;
    *) xvfb= ;;
  esac
  u=https://github.com/spizganed/mtty-xvfb/releases/download/$XVFB_TAG
  if [ -n "$xvfb" ] && curl -fL --retry 3 -o "/tmp/$xvfb" "$u/$xvfb" && curl -fsL -o /tmp/mtty-xvfb.sums "$u/SHA256SUMS" \
    && (cd /tmp && grep " $xvfb\$" mtty-xvfb.sums | sha256sum -c --quiet); then
    install -m 0755 "/tmp/$xvfb" /usr/local/bin/Xvfb-mtty
    echo "GPU: Xvfb with DRI3 ($XVFB_TAG) installed."
  elif [ -n "$xvfb" ]; then
    echo "GPU: the Xvfb with DRI3 did not download. OpenGL goes through Zink."
  fi
  rm -f "/tmp/$xvfb" /tmp/mtty-xvfb.sums
else
  echo "GPU: the download or the unpack failed. The desktop uses the CPU."
fi
