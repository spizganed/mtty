#!/bin/sh
# Makes a nightly release of mtty (docs/RELEASES.md): a GitHub pre-release `v<x.y.z>-nightly.<YYYYMMDD>` with the release APK
# and its SHA-256. x.y.z is the next stable version: VERSION when it has no release yet, else VERSION with z + 1.
# Usage: sh scripts/nightly.sh [--dry-run] [--date YYYYMMDD]
#   --dry-run: run the checks, the tests and the build, then print what it would publish. No tag, no release, no delete.
# It skips the night when main has no commit since the last nightly. It keeps the newest $KEEP nightlies and deletes the rest.
# Needs: the release key (~/.config/mtty-release/keystore.properties) and gh with write access to the repo.
set -eu
cd "$(dirname "$0")/.."
REPO=${MTTY_RELEASE_REPO:-spizganed/mtty}
KEEP=${MTTY_NIGHTLY_KEEP:-5}
DRY=
DATE=$(date -u +%Y%m%d)
while [ $# -gt 0 ]; do
  case "$1" in
    --dry-run) DRY=1 ;;
    --date) DATE=$2; shift ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
  shift
done
echo "$DATE" | grep -Eq '^[0-9]{8}$' || { echo "--date is YYYYMMDD: $DATE" >&2; exit 2; }

say() { echo "nightly: $*"; }
[ -z "$(git status --porcelain)" ] || { echo "The work tree has changes: commit them first" >&2; exit 1; }
[ "$(git rev-parse --abbrev-ref HEAD)" = main ] || { echo "Not on main" >&2; exit 1; }

V=$(tr -d ' \n' < VERSION)
echo "$V" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+$' || { echo "VERSION is not x.y.z: $V" >&2; exit 1; }
# The next stable version: a released VERSION gets z + 1.
if git rev-parse -q --verify "refs/tags/v$V" >/dev/null || gh release view "v$V" --repo "$REPO" >/dev/null 2>&1; then
  NEXT=$(echo "$V" | awk -F. '{ printf "%d.%d.%d", $1, $2, $3 + 1 }')
else
  NEXT=$V
fi
TAG="v$NEXT-nightly.$DATE"

# The nightlies on GitHub, newest first (tag names only).
# A failed gh call (network, sign-in) stops the run: an empty list would skip the checks and the clean-up.
NIGHTLIES=$(gh release list --repo "$REPO" --limit 100 --json tagName,isPrerelease \
  --jq '[.[] | select(.isPrerelease and (.tagName | test("^v[0-9]+\\.[0-9]+\\.[0-9]+-nightly\\.[0-9]{8}$")))] | sort_by(.tagName | capture("nightly\\.(?<d>[0-9]{8})").d) | reverse | .[].tagName') \
  || { echo "gh release list failed: check the network and gh auth" >&2; exit 1; }
LAST=$(echo "$NIGHTLIES" | sed -n 1p)
if echo "$NIGHTLIES" | grep -qx "$TAG"; then say "$TAG exists already: nothing to do"; exit 0; fi

if [ -z "$DRY" ]; then
  git fetch -q origin --tags
  git merge-base --is-ancestor HEAD origin/main || { echo "HEAD is not on origin/main: push it first" >&2; exit 1; }
fi
if [ -n "$LAST" ] && git rev-parse -q --verify "refs/tags/$LAST" >/dev/null; then
  COUNT=$(git rev-list --count "$LAST..HEAD")
  [ "$COUNT" -gt 0 ] || { say "no commit since $LAST: skip"; exit 0; }
  RANGE="$LAST..HEAD"
else
  RANGE="-20"
fi

say "checks and tests"
sh scripts/docs-lint.sh
(cd mttyd && node --test >/dev/null)
sh tools/fetch-mtty-sync.sh
sh tools/fetch-xvfb.sh
make -C tools/fastroot install-app
sh setup/pack-mttyd.sh
sh gradlew -q :app:testDebugUnitTest

say "build $TAG"
sh gradlew -q assembleRelease -PmttyNightly="$DATE" -PmttyVersion="$NEXT"
# The build must carry the version code that the updater reads from the tag (docs/RELEASES.md).
EXPECT=$(python3 -c 'import datetime,sys; x,y,z=map(int,sys.argv[1].split(".")); d=sys.argv[2]; print((x*10000+y*100+z)*10000+(datetime.date(int(d[:4]),int(d[4:6]),int(d[6:]))-datetime.date(2026,1,1)).days)' "$NEXT" "$DATE")
GOT=$(jq -r '.elements[0].versionCode' app/build/outputs/apk/release/output-metadata.json)
[ "$GOT" = "$EXPECT" ] || { echo "The build has version code $GOT, the tag needs $EXPECT" >&2; exit 1; }
APK="app/build/outputs/apk/release/mtty-$NEXT-nightly.$DATE.apk"
cp app/build/outputs/apk/release/mtty-release.apk "$APK"
SUM=$(sha256sum "$APK" | cut -d' ' -f1)
echo "$SUM  $(basename "$APK")" > "$APK.sha256"

# The notes: the commit subjects since the last nightly.
{
  echo "Nightly build of $(git rev-parse --short HEAD). It can break: the Stable channel gets tested releases."
  echo
  echo "Changes since ${LAST:-the last 20 commits}:"
  git log --no-merges --format='- %s' $RANGE
  echo
  echo "SHA-256: \`$SUM\`"
} > app/build/nightly-notes.md

OLD=$(echo "$NIGHTLIES" | awk -v keep="$KEEP" 'NF && NR >= keep')
if [ -n "$DRY" ]; then
  say "dry run: would publish $TAG (pre-release) with $(basename "$APK") and its .sha256"
  say "dry run: notes:"; cat app/build/nightly-notes.md
  [ -n "$OLD" ] && say "dry run: would delete the old nightlies: $(echo $OLD)"
  exit 0
fi

gh release create "$TAG" "$APK" "$APK.sha256" --repo "$REPO" --prerelease --title "mtty $NEXT nightly $DATE" \
  --notes-file app/build/nightly-notes.md --target "$(git rev-parse HEAD)"
git fetch -q origin --tags
# Keep the newest $KEEP nightlies, this one included.
for t in $OLD; do gh release delete "$t" --repo "$REPO" --cleanup-tag --yes && git tag -d "$t" 2>/dev/null || true; done
say "published $TAG"
