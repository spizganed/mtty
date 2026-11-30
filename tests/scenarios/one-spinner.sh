# The chat shows one spinner while the agent works: the spinner of a running tool call, or "Thinking" below the last row.
# Bug of 2026-11-30: a running tool call and the working row below it both showed a spinner.
# covers: app/src/main/kotlin/com/spizganed/mtty/GlassChat\.kt
S=one-spinner; D=/root/projects/sandbox
trap 'pt kill $S >/dev/null 2>&1' EXIT
step "OpenCode runs sleep 20 in a tool call"
PT_HEADLESS=1 pt new $S $D opencode >/dev/null || fail "pt new $S"
pt send $S "Run the bash command: sleep 20. Then reply with the word ok." >/dev/null || fail "pt send"
tab Chats
tap "$S"
step "while the call runs: its spinner, no Thinking row"
# The call shows alone ("sleep 20") or in a run of steps ("2 steps").
call() { pp texts | grep -qE '^(sleep 20|[0-9]+ steps)$'; }
for i in $(seq 1 40); do call && break; sleep 1; done
call || fail "the tool call did not show"
sleep 2
pp texts | grep -qxF "ok" && fail "the call ended before the check (agent too fast)"
not_see "Thinking"
# Each spinner is a "Working" node: one for the call. The old working row added its own.
n=$(pp texts | grep -cxF "Working"); [ "$n" -le 1 ] || fail "$n spinners on the screen"
alive
