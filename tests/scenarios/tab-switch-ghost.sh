# A switch between chats (the sessions drawer) leaves no copy of the last message on the screen.
# Bug of 2026-11-26: after a switch, a fading copy of the last sent bubble stayed over the chat.
# The reload gave the transcript line a new row key; the old row faded out while the list scrolled.
# Bug of 2026-11-28: the same for a reply that streamed (Claude Code chat only); ThinkingMergeTest covers the key rule.
# covers: app/src/main/kotlin/.*/(Chat|GlassChat|SessionScreen|Session|Mttyd)\.kt|mttyd/(server|chatfeed|transcript)\.js
A=ghost-a; B=ghost-b; D=/root/projects/sandbox; MSG="Reply with one word: pear."
trap 'pt kill $A >/dev/null 2>&1; pt kill $B >/dev/null 2>&1' EXIT
step "two chat-only OpenCode chats, one message in the first"
PT_HEADLESS=1 pt new $B $D opencode >/dev/null || fail "pt new $B"
PT_HEADLESS=1 pt new $A $D opencode >/dev/null || fail "pt new $A"
# Many open chats push the new row under the screen: the search finds it by its name.
see "Search, or codex: text" 30; tap "Search, or codex: text"; pp type "$A" >/dev/null; see "sandbox · OpenCode" 30; tap "sandbox · OpenCode" # the row, not the text in the field
pt send $A "$MSG" >/dev/null || fail "pt send"
see "$MSG" 30
title() { pt sessions | awk -F '\t' -v n="$1" '$1 == n { print $4 }' | cut -c1-24; }
# The reply and the title of the first chat, at most 60 s.
for _ in $(seq 1 30); do pp texts | grep -qixF "pear" && [ -n "$(title $A)" ] && break; sleep 2; done
# pick "title": tap a chat in the sessions drawer. Project groups start closed (2026-11-29): open Sandbox when the row is not shown.
pick() {
  tap "Open sessions"; see "Close Sessions" 5
  pp texts | grep -qxF "$1" || tap Sandbox
  tap "$1"
}
for i in 1 2 3; do
  step "switch $i"
  pick "$(title $B | grep . || echo "New chat")"; sleep 2
  pick "$(title $A | grep . || echo "New chat")"; sleep 3
  n=$(pp texts | grep -cxF "$MSG")
  [ "$n" -le 1 ] || fail "the message shows $n times after switch $i"
  # The chat title can be "Pear" too: do not count it.
  r=$(pp texts | grep -cixF "pear"); title $A | grep -qixF "pear" && r=$((r - 1))
  [ "$r" -le 1 ] || fail "the reply shows $r times after switch $i"
done
alive
