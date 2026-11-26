# A tap on a tab, then at once a touch on the page (a scroll), must still end on the tapped tab.
# Was: the touch stopped the move of the pages, and the pager stopped on Tools between Chats and Settings.
xy=$(pp xy Settings) || fail "no Settings tab"
pp tapxy $xy >/dev/null & sleep 0.2; pp scroll up >/dev/null 2>&1; wait
sleep 2
see "Look and Feel" 5
tab Chats; see "Chats"
