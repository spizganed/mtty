#!/bin/sh
# Makes a beta release of mtty (docs/RELEASES.md): a GitHub pre-release `v<x.y.z>-beta.<N>` with the release APK and its
# SHA-256, built from HEAD of the branch `beta` (all work lands there; `main` holds only stable releases).
# x.y.z is the next stable version: VERSION when it has no release yet, else VERSION with z + 1. N counts up from 1 per version.
# Usage: sh scripts/beta.sh [--dry-run]
#   --dry-run: run the checks, the tests and the build, then print what it would publish. No tag, no release, no delete.
# It keeps the newest $KEEP betas and deletes the rest.
# Needs: the release key (~/.config/mtty-release/keystore.properties) and gh with write access to the repo.
set -eu
cd "$(dirname "$0")/.."
REPO=${MTTY_RELEASE_REPO:-spizganed/mtty}
KEEP=${MTTY_BETA_KEEP:-5}
DRY=
while [ $# -gt 0 ]; do
  case "$1" in
    --dry-run) DRY=1 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
  shift
done

say() { echo "beta: $*"; }
[ -z "$(git status --porcelain)" ] || { echo "The work tree has changes: commit them first" >&2; exit 1; }
[ "$(git rev-parse --abbrev-ref HEAD)" = beta ] || { echo "Not on beta" >&2; exit 1; }

V=$(tr -d ' \n' < VERSION)
echo "$V" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+$' || { echo "VERSION is not x.y.z: $V" >&2; exit 1; }
# The next stable version: a released VERSION gets z + 1.
if git rev-parse -q --verify "refs/tags/v$V" >/dev/null || gh release view "v$V" --repo "$REPO" >/dev/null 2>&1; then
  NEXT=$(echo "$V" | awk -F. '{ printf "%d.%d.%d", $1, $2, $3 + 1 }')
else
  NEXT=$V
fi

# The betas on GitHub, newest first (tag names only). A failed gh call (network, sign-in) stops the run.
BETAS=$(gh release list --repo "$REPO" --limit 100 --json tagName,isPrerelease,createdAt \
  --jq '[.[] | select(.isPrerelease and (.tagName | test("^v[0-9]+\\.[0-9]+\\.[0-9]+-beta\\.[0-9]+$")))] | sort_by(.createdAt) | reverse | .[].tagName') \
  || { echo "gh release list failed: check the network and gh auth" >&2; exit 1; }
N=$(echo "$BETAS" | sed -n "s/^v$(echo "$NEXT" | sed 's/\./\\./g')-beta\.\([0-9]*\)$/\1/p" | sort -n | tail -1)
N=$(( ${N:-0} + 1 ))
TAG="v$NEXT-beta.$N"

git fetch -q origin --tags
if [ -z "$DRY" ]; then
  git merge-base --is-ancestor HEAD origin/beta || { echo "HEAD is not on origin/beta: push it first" >&2; exit 1; }
fi
# The notes cover the commits since the newest beta or stable release, whichever is later in git.
LAST=$(git describe --tags --abbrev=0 --match 'v[0-9]*.[0-9]*.[0-9]*' --exclude '*-nightly.*' HEAD 2>/dev/null || true)
if [ -n "$LAST" ]; then
  [ "$(git rev-list --count "$LAST..HEAD")" -gt 0 ] || { say "no commit since $LAST: nothing to build"; exit 0; }
  RANGE="$LAST..HEAD"
else
  RANGE="-20"
fi

say "checks and tests"
sh scripts/docs-lint.sh
cargo test -q --manifest-path mttyd-rs/Cargo.toml >/dev/null
node --test mttyd/pi-rpc-bridge.test.js mttyd/desktop-audio.test.js mttyd/desktop/fbauth.test.js >/dev/null
sh tools/fetch-mtty-sync.sh
sh tools/fetch-xvfb.sh
make -C packages/fastroot install-app
sh setup/pack-mttyd.sh
sh gradlew -q :app:testDebugUnitTest

say "build $TAG"
sh gradlew -q assembleRelease -PmttyBeta="$N" -PmttyVersion="$NEXT"
# The build must carry the version code that the updater reads from the tag (docs/RELEASES.md).
EXPECT=$(echo "$NEXT" | awk -F. -v n="$N" '{ printf "%d", ($1 * 10000 + $2 * 100 + $3) * 10000 + n }')
GOT=$(jq -r '.elements[0].versionCode' app/build/outputs/apk/release/output-metadata.json)
[ "$GOT" = "$EXPECT" ] || { echo "The build has version code $GOT, the tag needs $EXPECT" >&2; exit 1; }
APK="app/build/outputs/apk/release/mtty-$NEXT-beta.$N.apk"
cp app/build/outputs/apk/release/mtty-release.apk "$APK"
DMS=$(sh scripts/dex-metadata.sh "${APK%.apk}")
SUM=$(sha256sum "$APK" | cut -d' ' -f1)
echo "$SUM  $(basename "$APK")" > "$APK.sha256"

{
  echo "Beta build of $(git rev-parse --short HEAD). It can break: the Stable channel gets tested releases."
  echo
  echo "Changes since ${LAST:-the last 20 commits}:"
  git log --no-merges --format='- %s' $RANGE
  echo
  echo "SHA-256: \`$SUM\`"
} > app/build/beta-notes.md

OLD=$(echo "$BETAS" | awk -v keep="$KEEP" 'NF && NR >= keep')
if [ -n "$DRY" ]; then
  say "dry run: would publish $TAG (pre-release) with $(basename "$APK") and its .sha256"
  say "dry run: notes:"; cat app/build/beta-notes.md
  [ -n "$OLD" ] && say "dry run: would delete the old betas: $(echo $OLD)"
  exit 0
fi

# shellcheck disable=SC2086 # DMS holds one path a line, with no spaces
gh release create "$TAG" "$APK" "$APK.sha256" $DMS --repo "$REPO" --prerelease --title "mtty $NEXT beta $N" \
  --notes-file app/build/beta-notes.md --target "$(git rev-parse HEAD)"
git fetch -q origin --tags
# Keep the newest $KEEP betas, this one included.
for t in $OLD; do gh release delete "$t" --repo "$REPO" --cleanup-tag --yes && git tag -d "$t" 2>/dev/null || true; done
say "published $TAG"
