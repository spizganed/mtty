# Back goes where the user came from (GlassNav), and Back on Chats needs a second press to close the app.
# 2026-11-30, user: "when using the back button I land nowhere I should or stuff I opened is closed; the app should only close
# on double close". A chat that opened Tools from its drawer was closed by Back, and one Back on Chats left the app.
# covers: app/src/main/kotlin/.*/(GlassNav|Glass|MainActivity|Files|Screens)\.kt
step "Back from a top page goes to Chats"
tab Tools; see "Processes"
settings # the list keeps its scroll from an earlier visit: settings goes to its top
back; see "Search, or codex: text"
step "one Back on Chats keeps the app"
back; sleep 1; alive; see "Search, or codex: text"
sleep 2 # the second-press window ends: the next Back is a first press again
step "a chat that opened Tools from its drawer is there again after Back"
# An open agent chat (pt sessions: name, agent, folder, title, tab separated). Its row on Chats opens it.
title=$(pt sessions 2>/dev/null | awk -F'\t' '$2 != "shell" && $4 != "" {print $4; exit}')
if [ -z "$title" ]; then step "no open agent chat: skip the chat part"; exit 0; fi
tap "$title" 1
see "Open sessions"
tab Tools; see "Processes"
back; see "Open sessions"
back; see "Search, or codex: text"
