#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
REMOTE="${MTTY_DRIVE_REMOTE:-gdrive:mtty-sync}"
REMOTE_NAME="${REMOTE%%:*}:"

if ! command -v rclone >/dev/null 2>&1; then
  echo "rclone not installed. Install with: apt install -y rclone"
  exit 0
fi

if ! rclone listremotes 2>/dev/null | grep -Fxq "$REMOTE_NAME"; then
  echo "No rclone remote '${REMOTE_NAME}' configured."
  echo "Run once: rclone config create ${REMOTE_NAME%:} drive"
  exit 0
fi

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT
CTX_DIR="$TMP_DIR/_context"
mkdir -p "$CTX_DIR"

python3 - "$REPO_ROOT" "$CTX_DIR" <<'PY'
import os, sys

repo_root, ctx_dir = sys.argv[1], sys.argv[2]

def is_text_file(path):
    try:
        with open(path, "rb") as f:
            chunk = f.read(4096)
        return b"\x00" not in chunk
    except OSError:
        return False

def write_bundle(out_name, rel_paths):
    out_path = os.path.join(ctx_dir, out_name)
    with open(out_path, "w", encoding="utf-8", errors="replace") as out:
        for rel in sorted(rel_paths):
            full = os.path.join(repo_root, rel)
            if not os.path.isfile(full) or not is_text_file(full):
                continue
            out.write(f"=== {rel} ===\n")
            with open(full, "r", encoding="utf-8", errors="replace") as src:
                content = src.read()
            out.write(content)
            if content and not content.endswith("\n"):
                out.write("\n")
            out.write("\n")

def walk_ext(sub_dir, exts, exact_names=()):
    base = os.path.join(repo_root, sub_dir)
    found = []
    if not os.path.isdir(base):
        return found
    for root, dirs, files in os.walk(base):
        dirs[:] = [d for d in dirs if d not in (".git", "build", "target", "node_modules")]
        for f in files:
            if f in exact_names or any(f.endswith(e) for e in exts):
                found.append(os.path.relpath(os.path.join(root, f), repo_root))
    return found

# 1. android.txt
write_bundle("android.txt", walk_ext("app/src/main", (".kt",)))

# 2. rust.txt
write_bundle("rust.txt", walk_ext("mttyd-rs", (".rs",), exact_names=("Cargo.toml",)))

# 3. build-docs.txt
build_docs = []
for fixed in ("build.gradle.kts", "app/build.gradle.kts", "settings.gradle.kts", "README.md"):
    if os.path.isfile(os.path.join(repo_root, fixed)):
        build_docs.append(fixed)
docs_dir = os.path.join(repo_root, "docs")
if os.path.isdir(docs_dir):
    for f in sorted(os.listdir(docs_dir)):
        if f.endswith(".md"):
            build_docs.append(os.path.join("docs", f))
write_bundle("build-docs.txt", build_docs)

# 4. local.txt
local_files = walk_ext("local", (".md", ".txt", ".json", ".toml", ".yaml", ".yml"))
write_bundle("local.txt", local_files)
PY

rclone sync "$REPO_ROOT" "$REMOTE/repo" \
  --fast-list \
  --exclude ".git/**" \
  --exclude "build/**" \
  --exclude "app/build/**" \
  --exclude ".gradle/**" \
  --exclude "mttyd-rs/target/**" \
  --exclude "node_modules/**" \
  --exclude "*.apk" \
  --exclude "*.aab"

rclone copy "$CTX_DIR" "$REMOTE/_context" --fast-list
echo "Synced repo and _context/*.txt to $REMOTE"
