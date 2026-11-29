# After Android ends the whole app, an open chat comes back and a closed chat stays closed.
# Bug of 2026-11-26: a chat closed less than 1.5 s before the kill was still in open-sessions.json and came back.
# covers: app/src/main/kotlin/.*/(Mttyd|Session|MainActivity)\.kt|mttyd/(server|opensessions|sessionstate)\.js
O=reopen-open; C=reopen-closed; D=/root/projects/sandbox
trap 'pt kill $O >/dev/null 2>&1; pt kill $C >/dev/null 2>&1' EXIT
has() { pt sessions 2>/dev/null | cut -f1 | grep -qx "$1"; }
step "two shells, then close one and kill the app at once"
pt new $O $D shell >/dev/null || fail "pt new $O"
pt new $C $D shell >/dev/null || fail "pt new $C"
sleep 4 # the open-sessions file names both
pt kill $C >/dev/null
adb shell am force-stop "$PP_PKG"
pp open >/dev/null 2>&1
see Chats 30
for i in $(seq 1 30); do has $O && break; sleep 1; done
has $O || fail "the open chat did not come back"
has $C && fail "the closed chat came back"
alive
