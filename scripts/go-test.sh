#!/bin/sh
# All tests of mttyd-go (one package). Most of their time is waiting, so they run in 3 parts at once, each with a
# temp folder of its own. Exit 1 when one fails: only the output of that part shows.
set -eu
cd "$(dirname "$0")/../mttyd-go"
export CGO_ENABLED=0
W=$(mktemp -d /tmp/gXXXX) # short: the sockets of the tests are in it, and a socket path has 108 characters at the most
trap 'rm -rf "$W"' EXIT
go test -c -o "$W/t" .
"$W/t" -test.list . | grep -E '^(Test|Fuzz|Example)' > "$W/list"
[ "$(wc -l < "$W/list")" -gt 400 ] || { echo "go-test: only $(wc -l < "$W/list") tests found" >&2; exit 1; }
for n in 0 1 2; do
  mkdir "$W/$n"
  awk -v n=$n 'NR % 3 == n' "$W/list" | paste -sd'|' - > "$W/$n.run"
  ( if env -u PP_PKG TMPDIR="$W/$n" "$W/t" -test.timeout 10m -test.run "^($(cat "$W/$n.run"))\$" > "$W/$n.out" 2>&1; then : > "$W/$n.ok"; fi ) &
done
wait
for n in 0 1 2; do [ -e "$W/$n.ok" ] || { cat "$W/$n.out"; : > "$W/bad"; }; done
[ ! -e "$W/bad" ] || exit 1
echo "go-test: $(wc -l < "$W/list") tests ok"
