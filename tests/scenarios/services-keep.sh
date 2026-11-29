# The Servers page must not change services.toml by itself (2026-11-23: a failed read could write over the file).
# covers: app/src/main/kotlin/.*/(Services|ServicesScreen)\.kt|mttyd/server\.js
toml() { adb shell "run-as $PP_PKG cat files/ubuntu/root/.config/mtty/services.toml" | grep -c '^\[service\.'; }
before=$(toml)
settings
open_row Servers; see "Servers and Services"
alive
back; see Servers 8
[ "$before" = "$(toml)" ] || fail "services.toml had $before entries, now $(toml)"
