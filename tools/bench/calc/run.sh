#!/bin/sh
# usage: run.sh <label> <model.gguf> <port> [extra llama server flags]
# Starts a llama server for the model, runs pi on calc/TASK.md in a fresh app folder, then scores the result.
# Output: $HOME/bench/calc/<label>/{server.log,pi.log,score.txt}. Run it detached: setsid nohup sh run.sh ... &
# The server always gets -c and -np 1: a missing -c allocated 10 GB and Android killed the apps.
set -u
L=$1; M=$2; P=$3; shift 3
B=$HOME/.local/share/meowtty/lfm3/llama.cpp/build/bin
PI=$HOME/.local/share/meowtty/pi
W=$HOME/bench/calc
O=$W/$L
rm -rf "$O" "$W/app"; mkdir -p "$O" "$W/app" "$O/agent"
pkill -x llama 2>/dev/null; sleep 2
export LD_LIBRARY_PATH=$B
taskset -c 4-7 $B/llama serve -m "$M" --alias "$L" -t 4 -fa on --jinja -c 32768 -np 1 --metrics "$@" --host 127.0.0.1 --port $P > "$O/server.log" 2>&1 &
SRV=$!
for i in $(seq 180); do curl -sf http://127.0.0.1:$P/health >/dev/null && break; sleep 1; done
cat > "$O/agent/models.json" <<EOF
{ "providers": { "local": { "baseUrl": "http://127.0.0.1:$P/v1", "api": "openai-completions", "apiKey": "local",
  "models": [{ "id": "$L", "name": "$L", "contextWindow": 32768, "maxTokens": 4096 }] } } }
EOF
adb uninstall bench.calc >/dev/null 2>&1
START=$(date +%s)
cd "$W/app"
PI_CODING_AGENT_DIR=$O/agent timeout 1500 node $PI/node_modules/@mariozechner/pi-coding-agent/dist/cli.js \
  --provider local --model "$L" --thinking off --session-dir "$O/sessions" -p "$(cat $W/TASK.md)" > "$O/pi.log" 2>&1
END=$(date +%s)
{
  echo "model: $L ($M) port $P flags: $*"
  echo "wall: $((END - START)) s"
  echo "installed: $(adb shell pm list packages 2>/dev/null | grep -c bench.calc)"
  echo "tool calls: $(cat "$O"/sessions/*.jsonl 2>/dev/null | grep -c '"toolCall"')"
  curl -s http://127.0.0.1:$P/metrics | grep -E '^llamacpp:(tokens_predicted_total|prompt_tokens_total)'
} > "$O/score.txt"
kill $SRV 2>/dev/null; wait $SRV 2>/dev/null
echo done >> "$O/score.txt"
