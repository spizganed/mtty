#!/bin/sh
# Makes a stable release of mtty from HEAD of `main` (docs/RELEASES.md): builds the release APK and creates the GitHub
# release that the in-app updater reads. The tag marks the stable state.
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
[ "$(git rev-parse --abbrev-ref HEAD)" = main ] || { echo "Not on main" >&2; exit 1; }
# gh makes the tag on GitHub at this commit: GitHub must have it.
git fetch -q origin
git merge-base --is-ancestor HEAD origin/main || { echo "HEAD is not on origin/main: push it first" >&2; exit 1; }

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
mkdir -p local/r8 && gzip -c app/build/outputs/mapping/release/mapping.txt > "local/r8/mapping-$V.txt.gz"
cp app/build/outputs/apk/release/mtty-release.apk "$APK"
DMS=$(sh scripts/dex-metadata.sh "${APK%.apk}")

printf '%s\n' "$NOTES" > app/build/release-notes.md
# shellcheck disable=SC2086 # DMS holds one path a line, with no spaces
gh release create "$TAG" "$APK" $DMS --repo "$REPO" --title "mtty $V" --notes-file app/build/release-notes.md --target "$(git rev-parse HEAD)" $DRAFT
# sidepod and agentADB live in this repo; their own repos are read-only mirrors of the folders. Pushed after the release, so a mirror problem cannot stop it.
if [ -z "$DRAFT" ]; then
  export GIT_TERMINAL_PROMPT=0 # GitHub asks for a password when a repo does not exist
  for m in packages/agentADB:agentADB packages/sidepod:sidepod; do
    url="https://github.com/spizganed/${m#*:}.git"
    git fetch -q "$url" main || { echo "Release $TAG is made, but the mirror ${m#*:} is not pushed: cannot read $url. Does the repo exist? (sidepod is the repo fastroot with a new name: docs/RELEASES.md, Mirrors)" >&2; exit 1; }
    sha=$(git subtree split -q --prefix="${m%%:*}" HEAD) && [ -n "$sha" ] || { echo "subtree split of ${m%%:*} failed: mirror ${m#*:} not pushed" >&2; exit 1; }
    # The split of a folder that was renamed starts at the rename and does not follow the mirror: then one commit with the new files goes on top.
    git merge-base --is-ancestor FETCH_HEAD "$sha" || sha=$(git commit-tree "$sha^{tree}" -p FETCH_HEAD -m "mtty $V")
    git push -q "$url" "$sha:refs/heads/main"
  done
fi
echo "Release $TAG made${DRAFT:+ as a draft}. Raise VERSION and add a CHANGELOG.md section for the next one."
