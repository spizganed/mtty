# A switch between chats (the sessions drawer) leaves no copy of the last message on the screen.
# Bug of 2026-11-26: after a switch, a fading copy of the last sent bubble stayed over the chat.
# The reload gave the transcript line a new row key; the old row faded out while the list scrolled.
# Bug of 2026-11-28: the same for a reply that streamed (Claude Code chat only); ThinkingMergeTest covers the key rule.
A=ghost-a; B=ghost-b; D=/root/projects/sandbox; MSG="Reply with one word: pear."
trap 'pt kill $A >/dev/null 2>&1; pt kill $B >/dev/null 2>&1' EXIT
step "two chat-only OpenCode chats, one message in the first"
PT_HEADLESS=1 pt new $B $D opencode >/dev/null || fail "pt new $B"
PT_HEADLESS=1 pt new $A $D opencode >/dev/null || fail "pt new $A"
sleep 15
tap "$A"; sleep 3
pt send $A "$MSG" >/dev/null || fail "pt send"
see "$MSG" 30
sleep 30 # the reply and the title
title() { pt sessions | awk -F '\t' -v n="$1" '$1 == n { print $4 }' | cut -c1-24; }
for i in 1 2 3; do
  step "switch $i"
  tap "Open sessions"; sleep 1; tap "$(title $B | grep . || echo "New chat")"; sleep 2
  tap "Open sessions"; sleep 1; tap "$(title $A | grep . || echo "New chat")"; sleep 3
  n=$(pp texts | grep -cxF "$MSG")
  [ "$n" -le 1 ] || fail "the message shows $n times after switch $i"
  r=$(pp texts | grep -cixF "pear")
  [ "$r" -le 1 ] || fail "the reply shows $r times after switch $i"
done
alive
