# The tab bar has five tabs and no Search item (2026-11-23: Search only repeated the History tab).
tab Chats; see Chats
for t in Chats History Storage Tools Settings; do pp texts | grep -qxF "$t" || fail "no tab \"$t\""; done
not_see Search
step "History has its own search field"
tab History; see "Search chats and messages"
