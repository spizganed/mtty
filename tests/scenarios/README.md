# Scenario tests

Each bug that the user finds gets a scenario here: a shell script that drives the Dev app and fails when the bug comes back.
`run.sh` runs all of them on a hidden display, then fails on each new error or crash that `scripts/app-errors.sh` finds.

```sh
sh tests/scenarios/run.sh                    # all scenarios
sh tests/scenarios/run.sh menu-drawer        # only the named ones
sh tests/scenarios/run.sh --since v1.0.10    # only the scenarios that cover a file changed since that ref
sh tests/scenarios/run.sh --list --since v1.0.10   # print that choice, run nothing
sh tests/scenarios/run.sh --failed           # only the scenarios that failed in the last run
```

## Rules

- After a fix, run only the failed scenario (`--failed` or its name). Run the full set once, at the end.
- Run all of them before each stable release, and `--since <last release>` before a beta. A red scenario stops the release.
- A new scenario starts with a comment: what it checks, and the date and bug that made it. Then a line `# covers: <regex>`: the repo paths (grep -E) whose change makes `--since` pick it.
- `lib.sh` has the helpers: `see`, `not_see`, `tap`, `tap_any`, `tab`, `top`, `settings`, `open_row`, `find_exact`, `back`, `alive`, `fail`. `tap` tries again for about 5 s, so it needs no `see` or `sleep` before it.
- Wait for a state with `see` or a poll loop, not a fixed `sleep`. Keep a `sleep` only where the check needs time to pass (a fade, a crash on open).
- `run.sh` starts the app once. Before each scenario it goes back to the Chats page through the menu; after a failure it starts the app again.
- Use only the hidden display of the run. Do not run `pp` by hand while a run goes on: a second display ends the display of the run.
- Use `pp texts` and `pt` for checks, not screenshots. A failure saves a screenshot to `$PP_OUT/fail-<name>.png`.
- A scenario must not change the data of the user: it opens pages and reads, or it removes what it adds.
