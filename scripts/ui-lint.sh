#!/bin/sh
# ui-lint: Glass screens use the shared parts. Run it from a git repo. It changes nothing. Exit 1 when it finds a problem.
# Fails when a Kotlin file outside the shared files uses ModalBottomSheet(, the Material TextButton(, OutlinedTextField, OutlinedButton,
# DropdownMenu or CircularProgressIndicator, or a literal fontSize =. Use UiDialog, UiButton, UiField, UiDropdownMenu,
# UiSpinner and the UiTokens styles.
# One shape language (docs/DESIGN.md, "The look"): RoundedCornerShape( stands only in Theme.kt (Corners), and only Modifier.glass (Ui.kt)
# draws a box: no .background(p.group/sheet/menu) and no .border(... p.edge ...) elsewhere.
repo=$(git rev-parse --show-toplevel 2>/dev/null) || { echo "ui-lint: not a git repo" >&2; exit 2; }
cd "$repo" || exit 2
src=app/src/main/kotlin/com/spizganed/mtty
kit=packages/kit/src/main/kotlin/com/spizganed/mtty
problems=0
say() { echo "ui-lint: $*"; problems=$((problems + 1)); }

# The shared files define these parts.
shared="UiKit.kt Ui.kt UiDialog.kt"
# Left on purpose: Theme.kt holds TextSize; Chat.kt and the previews of Appearance.kt scale the text of replies; Keys.kt and MainActivity.kt draw the key caps.
fontok="Theme.kt Chat.kt Keys.kt MainActivity.kt Appearance.kt"

for f in $(git ls-files "$src/*.kt" "$kit/*.kt"); do
  [ -f "$f" ] || continue
  n=$(basename "$f")
  case " $shared " in *" $n "*) continue ;; esac
  grep -n -E 'ModalBottomSheet\(|androidx\.compose\.material3\.TextButton\(|import androidx\.compose\.material3\.(OutlinedTextField|OutlinedButton|DropdownMenu|CircularProgressIndicator)\b' "$f" | while IFS= read -r l; do
    echo "ui-lint: $n:$l"
  done
  case " $fontok " in *" $n "*) continue ;; esac
  grep -n 'fontSize = ' "$f" | while IFS= read -r l; do echo "ui-lint: $n:$l (use a UiTokens style)"; done
done > /tmp/ui-lint.$$.out

# A shape that grows with its part (the page under the menu, a project icon) and the dot of the dock are no boxes.
grep -rnE 'RoundedCornerShape\(|\.background\(p\.(group|sheet|menu)\b|\.border\([^)]*p\.edge' "$src" "$kit" --include='*.kt' \
  | grep -vE '/ui/kit/(Theme|Ui)\.kt:|PAGE_CORNER \* f|size \* PROJECT_ICON_ROUND|"\$count"|at\.size\(' \
  | sed 's|^.*/\([^/]*\.kt:\)|ui-lint: \1|; s|$| (use Modifier.glass and Corners)|' >> /tmp/ui-lint.$$.out

# String literals over 60 characters in UiNote(...), footer =, or row detail/subtitle fail; the text of an info button (info =) over 260.
python3 -I - "$src" "$kit" <<'PY' >> /tmp/ui-lint.$$.out || echo "ui-lint: the check of long texts did not run" >> /tmp/ui-lint.$$.out
import os, re, subprocess, sys

LIMIT = 60
# Short allow list: (file basename, prefix of the string literal) for lines that must stay.
ALLOW = [
    ("Screens.kt", "Agents belong to their makers:"),
]

files = subprocess.check_output(["git", "ls-files", *(f"{d}/ui/*.kt" for d in sys.argv[1:])], text=True).splitlines()

# Match a Kotlin double-quoted string literal (possibly concatenated with + across lines).
STR_RE = re.compile(r'"((?:[^"\\]|\\.)*)"(?:\s*\+\s*\n?\s*"((?:[^"\\]|\\.)*)")*')

def unescape(s):
    return re.sub(r'\\(.)', r'\1', s)

def full_string(m):
    parts = re.findall(r'"((?:[^"\\]|\\.)*)"', m.group(0))
    return unescape("".join(parts))

def visible_len(s):
    # Count Kotlin string interpolations as short placeholders so code expressions do not inflate length.
    s = re.sub(r'\$\{[^}]*\}', 'xxxx', s)
    s = re.sub(r'\$[a-zA-Z_]\w*', 'xxxx', s)
    return len(s)

def allowed(fname, text):
    return any(fname == f and text.startswith(p) for f, p in ALLOW)

def line_of(text, pos):
    return text.count("\n", 0, pos) + 1

def check_arg(fname, content, start_pos, kind, limit=LIMIT):
    # Scan from start_pos up to the end of the argument (balanced parens/braces at depth 0, stopping at ',' or ')').
    depth = 0
    in_str = False
    esc = False
    i = start_pos
    n = len(content)
    while i < n:
        ch = content[i]
        if in_str:
            if esc:
                esc = False
            elif ch == "\\":
                esc = True
            elif ch == '"':
                in_str = False
        else:
            if ch == '"':
                in_str = True
            elif ch in "([{":
                depth += 1
            elif ch in ")]}":
                if depth == 0:
                    break
                depth -= 1
            elif ch == "," and depth == 0:
                break
        i += 1
    chunk = content[start_pos:i]
    for m in STR_RE.finditer(chunk):
        val = full_string(m)
        vlen = visible_len(val)
        if vlen > limit and not allowed(fname, val):
            ln = line_of(content, start_pos + m.start())
            snippet = val.replace("\n", " ")[:70]
            print(f'ui-lint: {fname}:{ln}: {kind} over {limit} chars ({vlen}): "{snippet}..."')

def second_arg_start(content, open_paren):
    depth = 0
    in_str = False
    esc = False
    i = open_paren + 1
    n = len(content)
    while i < n:
        ch = content[i]
        if in_str:
            if esc:
                esc = False
            elif ch == "\\":
                esc = True
            elif ch == '"':
                in_str = False
        else:
            if ch == '"':
                in_str = True
            elif ch in "([{":
                depth += 1
            elif ch in ")]}":
                if depth == 0:
                    return None
                depth -= 1
            elif ch == "," and depth == 0:
                j = i + 1
                while j < n and content[j] in " \t\r\n":
                    j += 1
                # Skip if named argument (e.g., icon =, trailing =).
                if re.match(r'[a-zA-Z_]\w*\s*=', content[j:j+30]):
                    return None
                return j
        i += 1
    return None

NAMED_RE = re.compile(r'\b(footer|detail|subtitle)\s*=\s*')
NOTE_RE = re.compile(r'\bUiNote\s*\(')
ROW_RE = re.compile(r'\b(?:UiRow|UiToggleRow|UiInfoRow)\s*\(')

for path in files:
    if not os.path.isfile(path):
        continue
    fname = os.path.basename(path)
    with open(path, encoding="utf-8") as fh:
        content = fh.read()
    # Strip // line comments before scanning? Keep positions exact by replacing comment chars with spaces.
    clean = re.sub(r'//[^\n]*', lambda m: ' ' * len(m.group(0)), content)
    for m in NOTE_RE.finditer(clean):
        check_arg(fname, clean, m.end(), "UiNote")
    for m in NAMED_RE.finditer(clean):
        check_arg(fname, clean, m.end(), m.group(1))
    for m in re.finditer(r'\binfo\s*=\s*', clean):
        check_arg(fname, clean, m.end(), "info", 260)
    for m in ROW_RE.finditer(clean):
        pos = second_arg_start(clean, m.end() - 1)
        if pos is not None:
            check_arg(fname, clean, pos, "row detail")
PY

cat /tmp/ui-lint.$$.out
problems=$((problems + $(wc -l < /tmp/ui-lint.$$.out)))
rm -f /tmp/ui-lint.$$.out

if [ "$problems" -gt 0 ]; then echo "ui-lint: $problems problem(s)"; exit 1; fi
echo "ui-lint: ok"
