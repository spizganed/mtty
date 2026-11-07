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
# Policies for Firefox. No Android phone has video decode for it (no MediaCodec), so the CPU decodes. We hide the AV1 and VP9
# codecs: YouTube then sends H.264, and ffmpeg decodes H.264 with the least CPU. We hide the sandbox bar (the sandbox cannot
# run here) and install uBlock Origin (less to load, no ads).
for d in /usr/lib/firefox-esr /usr/lib/firefox /usr/lib64/firefox; do
  [ -d "$d" ] || continue
  install -d "$d/distribution"
  cat > "$d/distribution/policies.json" <<'JSON'
{"policies":{
  "DisableTelemetry":true,
  "OverrideFirstRunPage":"",
  "ExtensionSettings":{"uBlock0@raymondhill.net":{"installation_mode":"force_installed","install_url":"https://addons.mozilla.org/firefox/downloads/latest/ublock-origin/latest.xpi"},
    "jid1-TSgSxBhncsPBWQ@jetpack":{"installation_mode":"force_installed","install_url":"https://addons.mozilla.org/firefox/downloads/latest/h264ify/latest.xpi"}},
  "Preferences":{
    "media.av1.enabled":{"Value":false,"Status":"default"},
    "media.mediasource.vp9.enabled":{"Value":false,"Status":"default"},
    "media.hardware-video-decoding.enabled":{"Value":false,"Status":"default"},
    "browser.tabs.unloadOnLowMemory":{"Value":true,"Status":"default"},
    "browser.sessionstore.interval":{"Value":120000,"Status":"default"}
  }}}
JSON
  # The bar "The security sandbox is disabled" has no pref (MOZ_DISABLE_CONTENT_SANDBOX makes it). An autoconfig file hides it with a user style sheet.
  if [ -d "$d/defaults/pref" ]; then
    printf 'pref("general.config.filename", "meowtty.cfg");\npref("general.config.obscure_value", 0);\npref("security.sandbox.warn_unprivileged_namespaces", false);\n' > "$d/defaults/pref/meowtty.js"
    cat > "$d/meowtty.cfg" <<'CFG'
// MeowTTY autoconfig
try {
  var sss = Components.classes["@mozilla.org/content/style-sheet-service;1"].getService(Components.interfaces.nsIStyleSheetService);
  var ios = Components.classes["@mozilla.org/network/io-service;1"].getService(Components.interfaces.nsIIOService);
  sss.loadAndRegisterSheet(ios.newURI("data:text/css,notification-message[value='sandbox-content-disabled']{display:none!important}"), sss.USER_SHEET);
} catch (e) {}
// X has no real vsync here: Firefox runs a software timer at 59 Hz. A 60 fps video then beats against it and drops frames in bursts.
defaultPref("layout.frame_rate", 120);
// A fractional scale: GDK_SCALE is whole, so Firefox takes the fraction from QT_SCREEN_SCALE_FACTORS.
try {
  var env = Components.classes["@mozilla.org/process/environment;1"].getService(Components.interfaces.nsIEnvironment);
  var sc = parseFloat(env.get("QT_SCREEN_SCALE_FACTORS"));
  if (sc > 0 && sc != Math.round(sc)) defaultPref("layout.css.devPixelsPerPx", String(sc));
} catch (e) {}
// With the GPU module, Firefox draws on the Adreno GPU (WebRender through EGL) instead of on the CPU.
try {
  var f = Components.classes["@mozilla.org/file/local;1"].createInstance(Components.interfaces.nsIFile);
  f.initWithPath("/etc/meowtty-gpu");
  if (f.exists()) { defaultPref("gfx.webrender.all", true); defaultPref("gfx.x11-egl.force-enabled", true); }
} catch (e) {}
CFG
  fi
done
# With the GPU module Firefox sees the driver as "software" (no device information) and blocks hardware WebRender. MOZ_WEBRENDER=1
# overrides the block. The wrapper sets it only when /etc/meowtty-gpu exists.
for b in firefox-esr firefox; do
  [ -x "/usr/bin/$b" ] || continue
  cat > "/usr/local/bin/$b" <<WRAP
#!/bin/sh
[ -e /etc/meowtty-gpu ] && export MOZ_WEBRENDER=1 MOZ_X11_EGL=1
exec /usr/bin/$b "\$@"
WRAP
  chmod 755 "/usr/local/bin/$b"
done
