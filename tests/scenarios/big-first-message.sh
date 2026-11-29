# A first message larger than the pipe buffer (64 KiB) goes in full into a new chat-only run.
# Bug of 2026-11-26: a first message with screenshots did not start the chat. mttyd stopped the write after 2 s,
# before the agent read its input. The agent got a cut line and stopped.
# run.sh fails on the "send failed" line in errors.log. Claude Code has the same check with a picture: agentADB tests/claude-canary.mjs.
# covers: mttyd/(server|headless|fifo|harness|chatfeed)\.js
S=big-first; D=/root/projects/sandbox
trap 'pt kill $S >/dev/null 2>&1' EXIT
step "chat-only OpenCode, a 70 KB first message at once"
PT_HEADLESS=1 pt new $S $D opencode >/dev/null || fail "pt new $S"
MSG="Reply with one word: pear. $(head -c 70000 /dev/zero | tr '\0' 'a')"
pt send $S "$MSG" >/dev/null || fail "pt send"
for i in $(seq 1 30); do
  pt sessions | awk -F '\t' -v n=$S '$1 == n' | grep -q . || fail "the chat closed"
  sleep 3
done
alive
