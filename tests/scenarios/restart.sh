# The app comes back after a force stop: the Chats tab loads, and mttyd answers again.
alive
adb shell am force-stop "$PP_PKG"
sleep 2
pp open >/dev/null 2>&1
see Chats 30
pt sessions >/dev/null 2>&1 || { sleep 10; pt sessions >/dev/null 2>&1; } || fail "mttyd does not answer after the restart"
