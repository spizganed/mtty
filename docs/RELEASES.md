# Releases

mtty has two release channels in one app (package `com.spizganed.mtty`). The in-app updater reads both from the GitHub releases of `spizganed/mtty`.

- **Stable**: tested releases. Tag `v<x.y.z>`, a normal GitHub release, on `main`. `.github/workflows/release.yml` builds and publishes it on GitHub Actions (`gh workflow run release.yml --ref beta`); `scripts/release.sh` is the local fallback.
- **Beta**: the newest work, built by hand. Tag `v<x.y.z>-beta.<N>`, a GitHub pre-release, on `beta`. `scripts/beta.sh` makes it. x.y.z is the next stable version: `VERSION` when it has no release yet, else `VERSION` with z + 1. N counts up from 1 for each version.

No build runs on a schedule. Each release, stable or beta, starts by hand. While the app has almost no users, each batch ships as a stable release and no beta is made.

The version is `major.minor.patch`. Patch (the last number): small changes and bug fixes. Minor (the middle number): an iteration, a batch of features. Major (the first number): a major redesign or rework, a very large set of changes.

## Branches

The repo has two branches, never more:

- `beta`: all work. Commit and push here. It is always up to date; a beta build of it is made only by hand.
- `main`: stable releases only. Nobody commits on it. `.github/workflows/release.yml` (or `scripts/release.sh --publish`) moves it forward to the released commit of `beta`.

## Version codes

Android installs only a higher version code. The code of every build is:

`(x * 10000 + y * 100 + z) * 10000 + n`

- n = 9999 for a stable build.
- n = N (1 to 9998) for a beta build.

So each beta is above the stable release before it and under the stable release of its own version. Two betas of one version rise by N.

Examples: 1.0.10 = 100,109,999. 1.0.11-beta.1 = 100,110,001. 1.0.11 = 100,119,999.

- The highest code that Android takes is 2,100,000,000: versions up to 20.99.99 fit, with y and z under 100.
- `app/build.gradle.kts` computes the code of the build (`-PmttyBeta=N`). `AppUpdate.versionCode` computes the same number from a tag. `AppUpdateTest` checks the order.

## The updater

- Settings, Updates has "Update Channel: Stable / Beta". Stable is the default. A saved value "nightly" counts as Beta.
- Each release has the APK and its dex metadata: `mtty-<v>.dm` (Android 12 and newer) and `mtty-<v>-api28.dm` (Android 9 to 11). `scripts/dex-metadata.sh` copies them from the build (`output-metadata.json`, `baselineProfiles`). The updater installs in an install session (`AppUpdate.installSession`): base.apk and the matching base.dm, so Android compiles the app with its baseline profile at the install. A sideloaded APK alone runs interpreted until the phone compiles it while idle and charging; its cold start frames were 2 to 4 times longer. With no `.dm`, or when the session fails, the updater installs the APK alone (the Android installer).
- Test of the install session on the phone (Dev build): build with `-PmttyProfile` (a debuggable build is never compiled ahead of time and gets no `.dm`), push an APK and its `.dm` to `/sdcard/Android/data/com.spizganed.mtty.dev/files/`, then `adb shell am broadcast -n com.spizganed.mtty.dev/com.spizganed.mtty.DebugInstall --es apk <name> --es dm <name>`, confirm, and check `dumpsys package dexopt` for `status=speed-profile`.
- Stable offers the newest stable release. Beta offers the newest of both channels, by version code: a new stable release wins over an older beta.
- The updater compares version codes, not names. A phone on a beta that moves back to Stable gets no offer of an older stable release: Android refuses a downgrade. Check Now says so, and the next stable release comes as a normal update.
- About shows "Beta build of commit <hash>" in a beta build (`BuildConfig.CHANNEL`).
- The notes of a beta are the commit subjects since the release before it, and the SHA-256 of the APK.

## GitHub Actions release (`.github/workflows/release.yml`)

`gh workflow run release.yml --ref beta -f publish=true` (or Actions -> `release` -> Run workflow).

Runs only on `beta`, and only when `check.yml` passed for the commit. Builds static `mttyd` (Go, linux arm64) and `libmtty-vt.so` (cached) on `ubuntu-24.04-arm`. Then on `ubuntu-latest` it fetches `xvfb` and the speech engine, builds `fastroot`, signs `assembleRelease` with the repository Actions secrets (`MTTY_KEYSTORE_B64`, `MTTY_STORE_PASSWORD`, `MTTY_KEY_ALIAS`, `MTTY_KEY_PASSWORD`), fast-forwards `main` (when `publish=true`), and publishes `v<VERSION>` with the APK and `.dm` files.

The Actions token cannot push a commit that changes a file in `.github/workflows`: GitHub refuses it without the `workflows` permission. When the release moves `main` over such a change, the publish step fails. Run `sh scripts/release.sh --publish` locally then; the `gh` login has the `workflow` scope.

## scripts/release.sh

`sh scripts/release.sh [--publish]`

Local fallback on `beta`. Takes the version from `VERSION` and the notes from its section in `CHANGELOG.md`. Refuses a dirty work tree, a version that has a release, a HEAD that is not on `origin/beta`, and a `main` that is not behind HEAD. Runs `scripts/check.sh` first: the lint, all tests, and the binaries that git does not hold (it stops when `libmtty-vt.so` is missing or older than its source). Then lints for calls that Android 9 does not have (`lintDebug -PmttyNewApi`). Builds the release APK, pushes HEAD to `main` (with `--publish`), pushes the mirrors, and creates the release at HEAD (a draft without `--publish`).

## Mirrors

`packages/fastroot/` and `packages/agentADB/` live in this repo. The repos `spizganed/fastroot` and `spizganed/agentADB` are read-only mirrors. With `--publish`, `scripts/release.sh` runs `git subtree split --prefix=<folder> HEAD` for each folder and pushes the result to `main` of its mirror. Only the local script does this: the Actions release pushes no mirrors, so run the script after an Actions release to update them. `packages/term/` has no mirror: `spizganed/mtty-term` is archived. `packages/xvfb/` has none either: its releases still come from `spizganed/mtty-xvfb`, which `tools/fetch-xvfb.sh` downloads.

## scripts/beta.sh

`sh scripts/beta.sh [--dry-run]`

1. Refuses a dirty work tree and a branch other than `beta`. For a real run, HEAD must be on `origin/beta` (GitHub makes the tag at that commit).
2. Stops when there is no commit since the newest release.
3. Runs `scripts/check.sh`, then builds the release APK with `-PmttyBeta=<N>` and checks its version code.
4. Publishes the pre-release with the APK, `<apk>.sha256` and the `.dm` files, then deletes the betas after the newest 5 (`MTTY_BETA_KEEP`), with their tags.

`--dry-run` does steps 1 to 3 and prints the tag, the notes and the betas it would delete. It makes no release.

`scripts/release.sh` and `scripts/beta.sh` build locally with `~/.config/mtty-release/keystore.properties`; `.github/workflows/release.yml` uses the same key stored in GitHub Actions secrets.

## Smoke test before a release

A debug build does not run R8, so it cannot show a crash of the release build. `scripts/release.sh` runs `scripts/smoke.sh` first: it builds the release as `com.spizganed.mtty.smoke` (`-PmttySmoke`), installs it beside the real app, loads the native libraries (`SelfTest`), opens it on a hidden screen and removes it. A failure stops the release. `sh scripts/smoke.sh --keep` leaves it installed for a longer test (install the Linux system, a chat, voice with `DebugVoice`); then `adb uninstall com.spizganed.mtty.smoke`.

## Agents before a release

Settings, Agents shows two groups (`FULL_AGENTS` in `Agents.kt`). "Fully supported" says that each of these agents was tried on the release code: Claude Code, Codex, OpenCode, Antigravity, Oh My Pi and pi. For each one, on mtty dev: start a chat, let it run one command, stop a turn, close the chat and open it again. An agent that is not signed in on the phone or fails goes into the release notes. "Extra" agents get no test.

## Changelog rules

- `CHANGELOG.md` has one section for each stable version, newest first. `scripts/release.sh` takes the section of `VERSION` as the notes.
- Collect the lines of the coming release under "## Next". At the release, rename that heading to the version.
- A beta has no section: its notes are the commit subjects. Write each commit subject as a line that a user can read.
- After a stable release, raise `VERSION` before the next beta, or let `beta.sh` take z + 1.

## Licences

`app/src/main/assets/licenses.txt` holds the licence text of each part that the APK ships. After a change of a Go module, a Gradle library, libghostty-vt or the X server, run `python3 -I tools/licenses.py`.
