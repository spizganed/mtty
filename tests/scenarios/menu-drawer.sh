# The menu drawer is the one navigation (2026-11-28: the home had a tab bar and the chat a drawer with the same pages).
# It lists the four top pages; History is part of the Chats page, with its search field.
# covers: app/src/main/kotlin/.*/(Screens|MainActivity|Glass|GlassKit|GlassHistory|GlassTools|GlassStorage|History|Unread)\.kt
see Chats
not_see History
tap "Open menu"; see "Close Sessions" 5
for t in Chats Storage Tools Settings; do pp texts | grep -qxF "$t" || fail "no page \"$t\" in the menu"; done
not_see History
back
step "Chats has the History search"
see "Search chats and messages"
step "each page opens from the menu"
tab Tools; see "Modules"
tab Settings; see "Look and Feel"
tab Storage; see "Space"
step "Back goes to Chats"
back; see "Search chats and messages"
step "the drawer actions sit at its foot; the earlier chats are in it, by project (2026-11-28)"
tap "Open menu"; see "Close Sessions" 5
see "New Chat"; see "New Shell"
back
