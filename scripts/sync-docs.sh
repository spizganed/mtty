#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$REPO_ROOT"

MARKER="local/.last-doc-sync"
mkdir -p local

if [ -f "$MARKER" ] && git rev-parse --verify "$(cat "$MARKER")^{commit}" >/dev/null 2>&1; then
  BASE_REF="$(cat "$MARKER")"
else
  BASE_REF="$(git rev-parse HEAD~10 2>/dev/null || git rev-list --max-parents=0 HEAD | head -n1)"
fi

DIFF_STAT="$(git diff --stat "$BASE_REF"..HEAD; git diff --stat)"
COMMITS="$(git log --oneline "$BASE_REF"..HEAD)"

if [ -z "$DIFF_STAT" ] && [ -z "$COMMITS" ]; then
  echo "No changes since $BASE_REF; running Drive sync only."
  ./scripts/sync-drive.sh
  exit 0
fi

PROMPT="$(cat <<EOF
Update docs for repo $REPO_ROOT based ONLY on the changes below.

Recent commits since $BASE_REF:
$COMMITS

Diff stat:
$DIFF_STAT

Tasks:
1. Completely rewrite local/HANDOFF.md from scratch (NEVER append). Verify against git log and remove all completed, merged, or stale items. Sections: Active Work, Known Bugs, Next Steps only.
2. Update ONLY the specific docs/*.md files mapped to paths touched in the diff:
   - ui/ -> docs/DESIGN.md
   - mttyd-rs/src/settings/ -> docs/PROTOCOL-SETTINGS.md
   - mttyd-rs/src/chat/ -> docs/PROTOCOL-CHAT.md
   - mttyd-rs/ -> docs/PROTOCOL.md
   - sync/ -> docs/SYNC.md
   - desktop/ -> docs/DESKTOP.md
   - services/ -> docs/SERVICES.md
   Do not touch unrelated docs. Do not create local/CHECKED or run a full-repo doc audit.
3. Reply with a short list of updated files.
EOF
)"

if command -v agy >/dev/null 2>&1; then
  # The agent writes the file from scratch, and git does not hold local/: keep the old text.
  [ ! -f local/HANDOFF.md ] || cp local/HANDOFF.md "local/HANDOFF.$(date +%Y%m%d-%H%M%S).bak.md"
  agy \
    --model "Gemini 4 Hydrogen (Low)" \
    --dangerously-skip-permissions \
    --disable-slash-commands \
    --print "$PROMPT"
else
  # The marker stays: these commits still need their docs.
  echo "agy CLI not found: no doc update." >&2; exit 1
fi

git rev-parse HEAD > "$MARKER"
./scripts/sync-drive.sh
