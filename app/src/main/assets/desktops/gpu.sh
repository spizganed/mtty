# The GPU of a Snapdragon phone (Adreno) for the desktop. An install.sh sources it.
# Mesa of lfdevs/mesa-for-android-container (MIT) has Turnip, the Vulkan driver for Adreno over /dev/kgsl-3d0.
# Our X screen (Xvfb) has no DRI3, so OpenGL goes through Zink on Turnip, and Vulkan copies each frame to the screen.
# screen.sh turns this on when /etc/meowtty-gpu exists. Delete that file to go back to the CPU (llvmpipe).
# Measured (Adreno 810, glmark2-es2 800x600, 6 scenes): 180 on the GPU, 59 on the CPU.
MESA_TAG=mesa-27.0.0-devel-20261025-r1
[ -r /dev/kgsl-3d0 ] || { echo "No Adreno GPU (/dev/kgsl-3d0): the desktop uses the CPU."; return 0; }
. /etc/os-release
case "$ID:${VERSION_CODENAME:-$VERSION_ID}" in
  debian:trixie) pkg=debian_trixie ;;
  ubuntu:noble|ubuntu:questing|ubuntu:resolute) pkg=ubuntu_$VERSION_CODENAME ;;
  fedora:43|fedora:44) pkg=fedora_$VERSION_ID ;;
  alpine:3.24*) pkg=alpine_3.24 ;;
  *) echo "No GPU build for $ID ${VERSION_CODENAME:-$VERSION_ID}: the desktop uses the CPU."; return 0 ;;
esac
# The distro Mesa first: it brings the libraries that the new Mesa needs. Then the new files go over it.
case "$ID" in
  debian|ubuntu) apt-get -y install --no-install-recommends libegl-mesa0 libgbm1 libgl1-mesa-dri libglx-mesa0 mesa-libgallium mesa-vulkan-drivers libvulkan1 || true ;;
  fedora) dnf -y install mesa-dri-drivers mesa-vulkan-drivers mesa-libEGL mesa-libGL mesa-libgbm vulkan-loader || true ;;
  alpine) apk add mesa-dri-gallium mesa-egl mesa-gl mesa-gbm mesa-vulkan-freedreno vulkan-loader || true ;;
esac
file=mesa-for-android-container_${MESA_TAG#mesa-}_${pkg}_arm64.tar.gz
if curl -fL --retry 3 -o "/tmp/$file" "https://github.com/lfdevs/mesa-for-android-container/releases/download/$MESA_TAG/$file" && tar xzf "/tmp/$file" -C /; then
  rm -f "/tmp/$file"
  ldconfig 2>/dev/null || true
  # An update of the distro Mesa would put the old files back.
  case "$ID" in debian|ubuntu) apt-mark hold libegl-mesa0 libgbm1 libgl1-mesa-dri libglx-mesa0 mesa-libgallium mesa-vulkan-drivers ;; esac
  echo "$MESA_TAG" > /etc/meowtty-gpu
  echo "GPU: $MESA_TAG installed."
else
  echo "GPU: the download or the unpack failed. The desktop uses the CPU."
fi
