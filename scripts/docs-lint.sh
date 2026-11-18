#!/bin/sh
# docs-lint: size limits, paths that do not exist, history sections. Run it from a git repo. It changes nothing.
# Limits: defaults below; docs/.docs-limits can set "path bytes" for a file. Exit 1 when it finds a problem.
repo=$(git rev-parse --show-toplevel 2>/dev/null) || { echo "docs-lint: not a git repo" >&2; exit 2; }
cd "$repo" || exit 2
problems=0
say() { echo "docs-lint: $*"; problems=$((problems + 1)); }

limit_of() { # path -> bytes
  if [ -f docs/.docs-limits ]; then
    l=$(awk -v p="$1" '$1 == p { print $2 }' docs/.docs-limits)
    [ -n "$l" ] && { echo "$l"; return; }
  fi
  case "$1" in
    docs/HANDOFF.md) echo 12288 ;;
    docs/STATUS.md) echo 6144 ;;
    README.md) echo 12288 ;;
    *) echo 16384 ;;
  esac
}

files=$(git ls-files '*.md' | grep -v -E '(^|/)(node_modules|vendor|build)/|^tools/.*/(bench|data)/|^backup/')
tracked=$(git ls-files)

for f in $files; do
  size=$(wc -c < "$f")
  max=$(limit_of "$f")
  [ "$size" -gt "$max" ] && say "$f is $size bytes, the limit is $max: cut text"
done

# Paths in backticks. Only a path that starts in a top-level folder or file of this repo counts (`docs/OLD.md`, `app/src/Main.kt`):
# a runtime path, another repo or a URL is not checked. A bare name counts only when it ends in .md.
tops=$(printf '%s\n' "$tracked" | cut -d/ -f1 | sort -u)
# DOCS_LINT_NO_PATHS=1 (CI): no submodules and no built files are there, so the path check would fail on real paths.
for f in $([ -n "$DOCS_LINT_NO_PATHS" ] || echo $files); do
  grep -o '`[^`]*`' "$f" | tr -d '`' | sort -u | while IFS= read -r t; do
    case "$t" in
      ''|*' '*|*'<'*|*'*'*|*'{'*|*'$'*|*'='*|*'('*|*'|'*|*';'*|*'#'*|~*|/*|.*|-*|http*|*://*|*'...'*|@*) continue ;;
    esac
    p=${t%%:*}; p=${p%/} # "file.kt:12" and "folder/"
    [ -z "$p" ] && continue
    case "$p" in
      */*) first=${p%%/*}
           printf '%s\n' "$tops" | grep -qx -F "$first" || continue ;;
      *.md) ;;
      *) continue ;;
    esac
    dir=$(dirname "$f")
    if [ -e "$p" ] || [ -e "$dir/$p" ]; then continue; fi
    case "$p" in */*) ;; *) printf '%s\n' "$tracked" | grep -q -E "(^|/)$(printf '%s' "$p" | sed 's/[.[\*^$/]/\\&/g')$" && continue ;; esac
    echo "docs-lint: $f: the path \`$t\` does not exist"
  done
done > /tmp/docs-lint.$$.paths
cat /tmp/docs-lint.$$.paths
problems=$((problems + $(wc -l < /tmp/docs-lint.$$.paths)))
rm -f /tmp/docs-lint.$$.paths

if [ -f docs/HANDOFF.md ] && grep -n -i -E '^#+ .*(older|history|old plan)' docs/HANDOFF.md >/dev/null; then
  say "docs/HANDOFF.md has a history section: delete it (git log has the history)"
fi

if [ "$problems" -gt 0 ]; then echo "docs-lint: $problems problem(s)"; exit 1; fi
echo "docs-lint: ok"
