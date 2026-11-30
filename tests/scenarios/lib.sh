# Helpers for the scenario tests (README.md here). run.sh sources this file before each scenario.
# A scenario is a shell script: it drives the Dev app with pp (screen) and pt (mttyd), and exits non-zero on a failure.

# fail "why": stop the scenario with a reason.
fail() { echo "FAIL: $*"; pp shot "$PP_OUT/fail-$SCENARIO.png" >/dev/null 2>&1 && echo "screenshot: $PP_OUT/fail-$SCENARIO.png"; exit 1; }
# step "what": one line of progress.
step() { echo "- $*"; }
# see "text" [secs]: the text must show.
see() { pp wait "$1" "${2:-10}" >/dev/null 2>&1 || fail "\"$1\" did not show"; }
# not_see "text": the text must not be on the screen now.
not_see() { pp texts | grep -qxF "$1" && fail "\"$1\" is on the screen"; return 0; }
# tap "label" [n]: tap; while the label is not there yet, try again for about 5 s (one screen read for each try), then fail.
tap() {
  for _ in 1 2 3 4 5 6 7 8 9 10; do pp tap "$@" >/dev/null 2>&1 && return 0; sleep 0.3; done
  fail "no \"$1\" to tap"
}
# tap_any "label" "label"...: tap the first label that shows, or fail after about 5 s.
tap_any() {
  for _ in 1 2 3 4 5 6 7 8 9 10; do for l in "$@"; do pp tap "$l" >/dev/null 2>&1 && return 0; done; sleep 0.3; done
  fail "none of \"$*\" to tap"
}
# tab "Chats|Storage|Tools|Settings": go to a top page through the menu drawer ("Open menu" on a page, "Open sessions" in a chat).
tab() { tap_any "Open menu" "Open sessions"; see "Close Sessions" 5; pp settle "$1" 5 >/dev/null 2>&1; tap "$1"; }
# top: go to the top of the list on screen (fast flings).
top() { pp fling up 3 >/dev/null 2>&1; }
# find_exact "label": scroll down until a node has exactly this text (pp find also matches a part: "pi" in "Oh My Pi").
find_exact() { for _ in 1 2 3 4 5 6 7 8 9 10; do pp texts | grep -qxF "$1" && return 0; pp scroll down >/dev/null 2>&1; done; return 1; }
# open_row "label" [n]: scroll to a row from the top and tap it (n: the n-th node with the label, for a header of the same name).
# The list can still move after the scroll: settle first, or the tap lands on the row that was there (a flaky settings-walk).
open_row() { top; find_exact "$1" || fail "no row \"$1\""; pp settle "$1" 3 >/dev/null 2>&1; tap "$1" "${2:-1}"; }
# settings: the Settings tab at the top of its list.
settings() { tab Settings; top; see "Look and Feel"; }
# alive: the app must still be in front (a crash or an exit takes it away).
alive() { pp front || fail "the app is not in front (crash or exit?)"; }
# back: the Back key. pp key refuses to act when the app is not in front (Back can leave the app), so that is a failure.
back() { pp key back >/dev/null 2>&1 || fail "the app is not in front (crash or exit?)"; }
