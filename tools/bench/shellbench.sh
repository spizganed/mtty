#!/bin/sh
# usage: shellbench.sh <tree dir>. Prints seconds for each test.
T=${1:-/tree}
TRUE=$(for p in /usr/bin/true $PREFIX/bin/true /system/bin/true; do [ -x $p ] && echo $p && break; done)
now() { date +%s.%N; }
t() { st=$(now); "$@" >/dev/null 2>&1; e=$(now); echo "$e $st" | awk -v n="$LABEL" '{printf "%-28s %.2f s\n", n, $1-$2}'; }
spawn() { sh_=$1; $sh_ -c "i=0; while [ \$i -lt 300 ]; do $TRUE; i=\$((i+1)); done"; }
start() { sh_=$1; i=0; while [ $i -lt 100 ]; do $sh_ -c :; i=$((i+1)); done; }
gitst() { i=0; while [ $i -lt 5 ]; do git -C "$T" status; i=$((i+1)); done; }
findst() { i=0; while [ $i -lt 5 ]; do find "$T" -type f | wc -l; i=$((i+1)); done; }
tm() { i=0; while [ $i -lt 10 ]; do tmux -L bench new-session -d -s b 'true'; tmux -L bench kill-server 2>/dev/null; i=$((i+1)); done; }
for s in bash dash; do command -v $s >/dev/null || continue; LABEL="$s: 300 forks of true"; t spawn $s; LABEL="$s: 100 starts"; t start $s; done
LABEL="git status x5 (5000 files)"; t gitst
LABEL="find x5 (5000 files)"; t findst
LABEL="tmux new+kill x10"; t tm
