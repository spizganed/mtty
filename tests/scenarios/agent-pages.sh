# Opens the page of every installed agent in Settings, Agents (GlassAgents), then goes Back.
# covers: app/src/main/kotlin/.*/(Agents|AgentSetupClient|Screens|Glass|GlassKit)\.kt|mttyd/agents\.js
settings
open_row Agents; see "Claude Code"
agents=$(pt call '{"t":"agents"}' agents | jq -r '.list[] | select(.installed) | .name')
[ -n "$agents" ] || fail "mttyd lists no installed agent"
# adb reads stdin: the loop reads the names on fd 3, so a pp call cannot eat them.
while IFS= read -r a <&3; do
  step "$a"
  # The page can write a name in another case than mttyd ("Pi" for "pi"): take the label from the screen.
  top; label=""
  for _ in 1 2 3 4 5 6; do label=$(pp texts | grep -ixF "$a" | head -1); [ -n "$label" ] && break; pp scroll down >/dev/null 2>&1; done
  [ -n "$label" ] || fail "no row \"$a\" on the Agents page"
  tap "$label"; sleep 1; alive
  back; see "$label" 8
done 3<<EOF2
$agents
EOF2
back; see Agents 8
