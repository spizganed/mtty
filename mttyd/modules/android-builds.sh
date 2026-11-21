#!/bin/sh
# Module: Android builds. JDK 21, the Android command line tools, the SDK licenses and an aapt2 that runs on arm64.
# About 700 MB. Safe to run again: each step skips what exists. Needs apt (Debian, Ubuntu). It ships no Gradle:
# the gradlew of each project downloads its own Gradle, and Gradle downloads the SDK parts it needs.
set -eu
SDK="${ANDROID_HOME:-$HOME/android-sdk}"
TOOLS_ZIP=commandlinetools-linux-11076708_latest.zip
BUILD_TOOLS="${ANDROID_BUILD_TOOLS:-36.0.0}"
step() { printf '\n== %s\n' "$*"; }

command -v apt-get >/dev/null || { echo "This module needs apt (Debian or Ubuntu)."; exit 1; }
export DEBIAN_FRONTEND=noninteractive

step "1/5 JDK 21, unzip, qemu for x86 programs"
dpkg --configure -a
apt-get update >/dev/null 2>&1 || true
apt-get -y install --no-install-recommends openjdk-21-jdk-headless unzip curl ca-certificates qemu-user libc6-amd64-cross libgcc-s1-amd64-cross

step "2/5 Android command line tools in $SDK"
if [ ! -x "$SDK/cmdline-tools/latest/bin/sdkmanager" ]; then
  mkdir -p "$SDK/cmdline-tools" "$SDK/tmp"
  curl -fL --retry 3 -o "$SDK/tmp/$TOOLS_ZIP" "https://dl.google.com/android/repository/$TOOLS_ZIP"
  unzip -q -o "$SDK/tmp/$TOOLS_ZIP" -d "$SDK/tmp/ct"
  rm -rf "$SDK/cmdline-tools/latest"; mv "$SDK/tmp/ct/cmdline-tools" "$SDK/cmdline-tools/latest"
  rm -rf "$SDK/tmp"
else echo "already there"; fi

step "3/5 SDK licenses and build-tools $BUILD_TOOLS"
yes | "$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" --licenses >/dev/null 2>&1 || true
[ -e "$SDK/build-tools/$BUILD_TOOLS/aapt2" ] || "$SDK/cmdline-tools/latest/bin/sdkmanager" --sdk_root="$SDK" "build-tools;$BUILD_TOOLS"

step "4/5 aapt2 through qemu (Google ships it for x86 only)"
mkdir -p /opt/aapt2-x86
cat > /opt/aapt2-x86/aapt2 <<WRAP
#!/bin/sh
exec qemu-x86_64 -L /usr/x86_64-linux-gnu $SDK/build-tools/$BUILD_TOOLS/aapt2 "\$@"
WRAP
chmod 755 /opt/aapt2-x86/aapt2
mkdir -p "$HOME/.gradle"
grep -q '^android.aapt2FromMavenOverride=' "$HOME/.gradle/gradle.properties" 2>/dev/null ||
  echo 'android.aapt2FromMavenOverride=/opt/aapt2-x86/aapt2' >> "$HOME/.gradle/gradle.properties"

step "5/5 ANDROID_HOME for new shells"
grep -q ANDROID_HOME "$HOME/.bashrc" 2>/dev/null || echo "export ANDROID_HOME=$SDK" >> "$HOME/.bashrc"
mkdir -p "$HOME/.config/fish/conf.d"
echo "set -gx ANDROID_HOME $SDK" > "$HOME/.config/fish/conf.d/android.fish"

# The check must pass: a wrapper that cannot start aapt2 would fail every build later.
/opt/aapt2-x86/aapt2 version || { echo "aapt2 does not run through qemu. See the lines above."; exit 1; }
echo; echo "Done. In a project: sh gradlew assembleDebug. The first build downloads Gradle and SDK parts."
