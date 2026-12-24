#!/bin/sh
# ui-lint: Glass screens use the shared parts. Run it from a git repo. It changes nothing. Exit 1 when it finds a problem.
# Fails when a Kotlin file outside the shared files uses ModalBottomSheet(, the Material TextButton(, OutlinedTextField, OutlinedButton,
# DropdownMenu or CircularProgressIndicator, or a literal fontSize =. Use UiSheet, UiButton, UiField, UiDropdownMenu,
# UiSpinner and the UiTokens styles.
repo=$(git rev-parse --show-toplevel 2>/dev/null) || { echo "ui-lint: not a git repo" >&2; exit 2; }
cd "$repo" || exit 2
src=app/src/main/kotlin/com/spizganed/mtty
problems=0
say() { echo "ui-lint: $*"; problems=$((problems + 1)); }

# The shared files define these parts.
shared="UiKit.kt Ui.kt UiSheet.kt"
# Left on purpose: Theme.kt holds TextSize; Chat.kt and the previews of Appearance.kt scale the text of replies; Keys.kt and MainActivity.kt draw the key caps.
fontok="Theme.kt Chat.kt Keys.kt MainActivity.kt Appearance.kt"

for f in $(git ls-files "$src/*.kt"); do
  [ -f "$f" ] || continue
  n=$(basename "$f")
  case " $shared " in *" $n "*) continue ;; esac
  grep -n -E 'ModalBottomSheet\(|androidx\.compose\.material3\.TextButton\(|import androidx\.compose\.material3\.(OutlinedTextField|OutlinedButton|DropdownMenu|CircularProgressIndicator)\b' "$f" | while IFS= read -r l; do
    echo "ui-lint: $n:$l"
  done
  case " $fontok " in *" $n "*) continue ;; esac
  grep -n 'fontSize = ' "$f" | while IFS= read -r l; do echo "ui-lint: $n:$l (use a UiTokens style)"; done
done > /tmp/ui-lint.$$.out
cat /tmp/ui-lint.$$.out
problems=$((problems + $(wc -l < /tmp/ui-lint.$$.out)))
rm -f /tmp/ui-lint.$$.out

if [ "$problems" -gt 0 ]; then echo "ui-lint: $problems problem(s)"; exit 1; fi
echo "ui-lint: ok"
