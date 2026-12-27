#!/bin/sh
# Makes a stable release of mtty from HEAD of the branch `beta` (docs/RELEASES.md): moves `main` forward to that commit,
# builds the release APK and creates the GitHub release that the in-app updater reads.
# Usage: sh scripts/release.sh [--publish]
#   The version comes from VERSION; the notes come from its section in CHANGELOG.md.
#   Without --publish the release is a draft: the updater does not see it until you publish it on GitHub.
# Needs: the release key (~/.config/mtty-release/keystore.properties) and gh with write access to the repo.
set -eu
cd "$(dirname "$0")/.."
REPO=${MTTY_RELEASE_REPO:-spizganed/mtty}
V=$(tr -d ' \n' < VERSION)
TAG="v$V"
DRAFT=--draft
[ "${1:-}" = "--publish" ] && DRAFT=

echo "$V" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+$' || { echo "VERSION is not x.y.z: $V" >&2; exit 1; }
# The notes: the lines under "## <version>" up to the next "## ".
NOTES=$(awk -v v="## $V" '$0 == v { on = 1; next } /^## / { on = 0 } on' CHANGELOG.md | sed '/./,$!d')
[ -n "$NOTES" ] || { echo "CHANGELOG.md has no section \"## $V\"" >&2; exit 1; }
if gh release view "$TAG" --repo "$REPO" >/dev/null 2>&1; then echo "$REPO has $TAG already: raise VERSION" >&2; exit 1; fi
[ -z "$(git status --porcelain)" ] || { echo "The work tree has changes: commit them first" >&2; exit 1; }
[ "$(git rev-parse --abbrev-ref HEAD)" = beta ] || { echo "Not on beta" >&2; exit 1; }
# gh makes the tag on GitHub at this commit: GitHub must have it.
git fetch -q origin
git merge-base --is-ancestor HEAD origin/beta || { echo "HEAD is not on origin/beta: push it first" >&2; exit 1; }
git merge-base --is-ancestor origin/main HEAD || { echo "origin/main has commits that beta has not: main takes only fast-forwards from beta" >&2; exit 1; }

# The lint, the tests, and the binaries that git does not hold.
sh scripts/check.sh
# A call that the oldest Android of the app does not have crashes only on that phone.
sh gradlew -q :app:lintDebug -PmttyNewApi
# The same code with R8, started on this phone. In the CI there is no phone.
[ "${CI:-}" ] || sh scripts/smoke.sh
sh gradlew assembleRelease
# Files that git ignores can get into the APK: an unused voice model of 82 MB was in 3.5.2 to 3.6.0.
[ "$(wc -c < app/build/outputs/apk/release/mtty-release.apk)" -lt 40000000 ] || { echo "The APK is over 40 MB: look for a file in it that does not belong there" >&2; exit 1; }
APK="app/build/outputs/apk/release/mtty-$V.apk"
# The name map of R8 makes the crash report of a user readable. local/ is not in git.
mkdir -p local/r8 && cp app/build/outputs/mapping/release/mapping.txt "local/r8/mapping-$V.txt"
cp app/build/outputs/apk/release/mtty-release.apk "$APK"
DMS=$(sh scripts/dex-metadata.sh "${APK%.apk}")

printf '%s\n' "$NOTES" > app/build/release-notes.md
# main is the stable branch: it moves to the released commit, only forward.
if [ -z "$DRAFT" ]; then git push -q origin HEAD:refs/heads/main && git branch -f main HEAD; fi
# shellcheck disable=SC2086 # DMS holds one path a line, with no spaces
gh release create "$TAG" "$APK" $DMS --repo "$REPO" --title "mtty $V" --notes-file app/build/release-notes.md --target "$(git rev-parse HEAD)" $DRAFT
# fastroot and agentADB live in this repo; their own repos are read-only mirrors of the folders. Pushed after the release, so a mirror problem cannot stop it.
if [ -z "$DRAFT" ]; then
  for m in packages/fastroot:fastroot packages/agentADB:agentADB; do
    sha=$(git subtree split -q --prefix="${m%%:*}" HEAD) && [ -n "$sha" ] || { echo "subtree split of ${m%%:*} failed: mirror ${m#*:} not pushed" >&2; exit 1; }
    git push -q "https://github.com/spizganed/${m#*:}.git" "$sha:refs/heads/main"
  done
fi
echo "Release $TAG made${DRAFT:+ as a draft}. Raise VERSION and add a CHANGELOG.md section for the next one."
