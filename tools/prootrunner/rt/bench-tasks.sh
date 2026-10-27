# The speed test tasks. Same file inside Arch (under proot) and in native Termux. Prints "name ms".
t() { local s=$(date +%s%N); bash -c "$2" >/dev/null 2>&1; echo "$1 $(( ($(date +%s%N) - s) / 1000000 ))"; }
cd "${BENCH_DIR:-$HOME}"
[ -d termux-app ] || git clone -q --depth 1 https://github.com/termux/termux-app >/dev/null 2>&1
t exec200 'for i in $(seq 200); do /usr/bin/env true 2>/dev/null || true; done'
t node5 'for i in 1 2 3 4 5; do node -e 1; done'
t compute2s 'node -e "let x=0; const e=Date.now()+2000; while(Date.now()<e) x++"'
t gitstatus3 'cd termux-app && git status && git status && git status'
t find 'find termux-app -type f | wc -l'
t claude2 'claude --version; claude --version'
