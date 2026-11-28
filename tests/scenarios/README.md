# Scenario tests

Each bug that the user finds gets a scenario here: a shell script that drives the Dev app and fails when the bug comes back.
`run.sh` runs all of them on a hidden display, then fails on each new error or crash that `scripts/app-errors.sh` finds.

```sh
sh tests/scenarios/run.sh              # all scenarios (about 10 minutes)
sh tests/scenarios/run.sh menu-drawer      # only the named ones
```

## Rules

- Run them before each release APK. A red scenario stops the release.
- A new scenario starts with a comment: what it checks, and the date and bug that made it.
- `lib.sh` has the helpers: `see`, `not_see`, `tap`, `tab`, `settings`, `open_row`, `find_exact`, `back`, `alive`, `fail`.
- `run.sh` starts the app again before each scenario, so each one starts on the Chats tab.
- Use only the hidden display of the run. Do not run `pp` by hand while a run goes on: a second display ends the display of the run.
- Use `pp texts` and `pt` for checks, not screenshots. A failure saves a screenshot to `$PP_OUT/fail-<name>.png`.
- A scenario must not change the data of the user: it opens pages and reads, or it removes what it adds.
