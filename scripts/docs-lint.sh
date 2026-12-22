#!/bin/sh
# docs-lint: paths that do not exist, history sections. Run it from a git repo. It changes nothing. Exit 1 when it finds a problem.
# No size limit: a doc is as long as its facts need.
repo=$(git rev-parse --show-toplevel 2>/dev/null) || { echo "docs-lint: not a git repo" >&2; exit 2; }
cd "$repo" || exit 2
problems=0
say() { echo "docs-lint: $*"; problems=$((problems + 1)); }

files=$(git ls-files '*.md' | grep -v -E '(^|/)(node_modules|vendor|build)/|^tools/.*/(bench|data)/|^backup/')
tracked=$(git ls-files)
# The private notes (local/, git-ignored) are checked too.
files="$files $(ls local/*.md 2>/dev/null)"

# Paths in backticks. Only a path that starts in a top-level folder or file of this repo counts (`docs/OLD.md`, `app/src/Main.kt`):
# a runtime path, another repo or a URL is not checked. A bare name counts only when it ends in .md.
tops=$(printf '%s\n' "$tracked" | cut -d/ -f1 | sort -u)
# DOCS_LINT_NO_PATHS=1 (CI): no built files are there, so the path check would fail on real paths.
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
    # packages/<name>/ are projects with their own docs: their paths start at their own folder.
    case "$f" in packages/*/*) proj=$(echo "$f" | cut -d/ -f1-2) ;; *) proj=. ;; esac
    if [ -e "$p" ] || [ -e "$dir/$p" ] || [ -e "$proj/$p" ]; then continue; fi
    case "$p" in */*) ;; *) printf '%s\n' "$tracked" | grep -q -E "(^|/)$(printf '%s' "$p" | sed 's/[.[\*^$/]/\\&/g')$" && continue ;; esac
    echo "docs-lint: $f: the path \`$t\` does not exist"
  done
done > /tmp/docs-lint.$$.paths
cat /tmp/docs-lint.$$.paths
problems=$((problems + $(wc -l < /tmp/docs-lint.$$.paths)))
rm -f /tmp/docs-lint.$$.paths

for h in local/HANDOFF.md docs/HANDOFF.md; do
  if [ -f "$h" ] && grep -n -i -E '^#+ .*(older|history|old plan)' "$h" >/dev/null; then
    say "$h has a history section: delete it (git log has the history)"
  fi
done

# A released version with commits after it, but nothing in "Next": the release notes would miss them.
v=$(cat VERSION 2>/dev/null)
if [ -f CHANGELOG.md ] && git rev-parse -q --verify "refs/tags/v$v" >/dev/null && [ -n "$(git rev-list -n1 "v$v..HEAD" -- app mttyd-rs mttyd packages)" ] &&
  ! awk '/^## /{n=($0=="## Next")} n&&/^- /{f=1} END{exit !f}' CHANGELOG.md; then
  say "CHANGELOG.md: \"Next\" is empty, but there are commits after v$v"
fi

# The Glass UI parts: see scripts/ui-lint.sh.
sh "$repo/scripts/ui-lint.sh" || problems=$((problems + 1))

if [ "$problems" -gt 0 ]; then echo "docs-lint: $problems problem(s)"; exit 1; fi
echo "docs-lint: ok"
