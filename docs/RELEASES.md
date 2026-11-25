# Releases

mtty has two release channels in one app (package `com.spizganed.mtty`). The in-app updater reads both from the GitHub releases of `spizganed/mtty`.

- **Stable**: tested releases. Tag `v<x.y.z>`, a normal GitHub release. `scripts/release.sh` makes it.
- **Nightly**: a build of each night with new commits on `main`. Tag `v<x.y.z>-nightly.<YYYYMMDD>`, a GitHub pre-release. `scripts/nightly.sh` makes it. x.y.z is the next stable version: `VERSION` when it has no release yet, else `VERSION` with z + 1.

## Version codes

Android installs only a higher version code. The code of every build is:

`(x * 10000 + y * 100 + z) * 10000 + n`

- n = 9999 for a stable build.
- n = the days from 2026-01-01 to the nightly date (0 to 9998) for a nightly build.

So each nightly is above the stable release before it and under the stable release of its own version. Two nightlies of one version rise by date. The next version's nightlies are above the stable release before them.

Examples: 1.0.1 = 100,019,999. 1.0.2-nightly.20261126 = 100,020,329. 1.0.2 = 100,029,999.

- The releases before the channels (1.0.0 and 1.0.1) had x * 10000 + y * 100 + z (1.0.1 was 10001). Every new code is higher, so they update normally. Their updater reads stable releases only.
- The highest code that Android takes is 2,100,000,000: versions up to 20.99.99 fit, with y and z under 100.
- `app/build.gradle.kts` computes the code of the build. `AppUpdate.versionCode` computes the same number from a tag. `AppUpdateTest` checks the order.

## The updater

- About has "Update Channel: Stable / Nightly". Stable is the default.
- Stable offers the newest stable release. Nightly offers the newest of both channels, by version code: a new stable release wins over an older nightly.
- The updater compares version codes, not names. A phone on a nightly that moves back to Stable gets no offer of an older stable release: Android refuses a downgrade. Check Now says so, and the next stable release comes as a normal update.
- About shows "Nightly build of commit <hash>" in a nightly build (`BuildConfig.CHANNEL`).
- The notes of a nightly are the commit subjects since the nightly before it, and the SHA-256 of the APK.

## scripts/nightly.sh

`sh scripts/nightly.sh [--dry-run] [--date YYYYMMDD]`

1. Refuses a dirty work tree and a branch other than `main`. For a real run, HEAD must be on `origin/main` (GitHub makes the tag at that commit).
2. Skips the night when `main` has no commit since the last nightly, and when the tag of tonight exists.
3. Runs the docs lint, the mttyd tests and the app unit tests, then builds the release APK with `-PmttyNightly=<date>`.
4. Publishes the pre-release with the APK and `<apk>.sha256`. Then it deletes the nightlies after the newest 5 (`MTTY_NIGHTLY_KEEP`), with their tags.

`--dry-run` does steps 1 to 3 and prints the tag, the notes and the nightlies it would delete. It makes no tag and no release.

## Where the nightly runs

**On the phone (the choice of mtty).** A scheduled chat with the `shell` agent runs the script each night in the release app. The release key stays on the phone. Turn it on with one message to mttyd (run it in the release app's Linux system):

```sh
PT_PORT=8767 PT_TOKEN=$(cat ~/.config/mtty/token) node ~/projects/agentADB/mtty/bin/pt call '{"t":"schedule-save","schedule":{"id":"mtty-nightly","name":"mtty nightly","cwd":"/root/projects/mtty","harness":"shell","prompt":"bash -lc '\''cd /root/projects/mtty && git pull -q --ff-only && sh scripts/nightly.sh > ~/.cache/mtty/nightly.log 2>&1; s=$?; [ $s -eq 0 ] || mtty-api notify \"mtty nightly failed\" \"code $s, see ~/.cache/mtty/nightly.log\"'\''; exit","repeat":"daily","at":"03:30"}}' schedules
```

The shell window runs fish, so the command runs in `bash -lc`. The log goes to `~/.cache/mtty/nightly.log`; an alert comes only when the run fails. `exit` closes the window.

A nightly needs the commits on GitHub: the work of the day must be pushed before the night. Settings, Scheduled chats shows the schedule and can turn it off.

**GitHub Actions (the other option).** A workflow on a cron builds on GitHub with the release key in the repo secrets (the keystore as base64, the passwords). It needs no phone and runs when the phone is off. The build must run on an arm64 runner (`ubuntu-24.04-arm`): the terminal core builds with an arm64 Zig only (`docs/BUILD.md`). The cost: the key that signs every release lives in GitHub. The user decides.

## Changelog rules

- `CHANGELOG.md` has one section for each stable version, newest first. `scripts/release.sh` takes the section of `VERSION` as the notes.
- Collect the lines of the coming release under "## Next". At the release, rename that heading to the version.
- A nightly has no section: its notes are the commit subjects. Write each commit subject as a line that a user can read.
- After a stable release, raise `VERSION` before the next nightly is wanted, or let `nightly.sh` take z + 1.
