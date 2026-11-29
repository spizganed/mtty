# The app comes back after a force stop: the Chats tab loads, and mttyd answers again.
# covers: app/src/main/kotlin/.*/(App|MainActivity|Mttyd|LinkService|Setup|Userland|Migration)\.kt|mttyd/server\.js|tools/fastroot|setup/
alive
adb shell am force-stop "$PP_PKG"
pp open >/dev/null 2>&1
see Chats 30
pt sessions >/dev/null 2>&1 || { sleep 10; pt sessions >/dev/null 2>&1; } || fail "mttyd does not answer after the restart"
