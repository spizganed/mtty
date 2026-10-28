#!/bin/sh
# usage: run.sh <label> <model.gguf> <port> [extra llama server flags]. Starts a server, sends prompt.json twice, prints timings, stops the server.
L=$1; M=$2; P=$3; shift 3
B=$HOME/.local/share/meowtty/lfm3/llama.cpp/build/bin; export LD_LIBRARY_PATH=$B
taskset -c 4-7 $B/llama serve -m "$M" -t 4 -fa on --jinja -c 8192 -np 1 --host 127.0.0.1 --port $P "$@" > srv-$L.log 2>&1 &
PID=$!
for i in $(seq 120); do curl -sf http://127.0.0.1:$P/health >/dev/null && break; sleep 1; done
for n in 1 2; do
  curl -s http://127.0.0.1:$P/v1/chat/completions -H 'content-type: application/json' -d @prompt.json > out-$L-$n.json
  jq -r --arg l "$L" --arg n "$n" '"\($l) run \($n): prompt \(.timings.prompt_n) tok @ \(.timings.prompt_per_second|floor)/s, gen \(.timings.predicted_n) tok @ \(.timings.predicted_per_second*10|floor/10)/s, draft \(.timings.draft_n // 0) accepted \(.timings.draft_n_accepted // 0)"' out-$L-$n.json
done
kill $PID 2>/dev/null; wait $PID 2>/dev/null
