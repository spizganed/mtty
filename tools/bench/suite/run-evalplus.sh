#!/bin/sh
# usage: run-evalplus.sh <label> <model.gguf> <port> <n problems> [extra llama server flags]
# Layer 1 of the model suite: the first N problems of HumanEval+ and of MBPP+, greedy, scored by the evalplus tests.
# Needs an official llama.cpp release in $LLAMA_DIR (CUDA build: set NGL=99; CPU build: NGL=0) and a venv with evalplus and openai at $SUITE/venv.
# The PC scores are for quality only: do not quote the PC speed. Output: $SUITE/results/<label>/ (server.log, scores.txt).
set -u
L=$1; M=$2; P=$3; N=$4; shift 4
SUITE=${SUITE:-$HOME/bench-suite}
LLAMA_DIR=${LLAMA_DIR:-$SUITE/llama-cuda/llama-b11963}
NGL=${NGL:-99}
export LD_LIBRARY_PATH=$LLAMA_DIR
O=$SUITE/results/$L
mkdir -p "$O"; cd "$O"
$LLAMA_DIR/llama-server -ngl $NGL -m "$M" --alias "$L" -t 12 -fa on --jinja -c 8192 -np 1 "$@" --host 127.0.0.1 --port $P > server.log 2>&1 &
SRV=$!
for i in $(seq 300); do curl -sf http://127.0.0.1:$P/health >/dev/null && break; sleep 1; done
export OPENAI_API_KEY=local
: > scores.txt
for D in humaneval mbpp; do
  START=$(date +%s)
  $SUITE/venv/bin/evalplus.codegen --model "$L" --dataset $D --backend openai --base_url http://127.0.0.1:$P/v1 \
    --greedy --root "$O/gen" --id_range "[0,$N]" > codegen-$D.log 2>&1
  END=$(date +%s)
  F=$(find "$O/gen" -name "*.jsonl" -path "*$D*" | head -1)
  $SUITE/venv/bin/evalplus.evaluate --dataset $D --samples "$F" > eval-$D.log 2>&1
  echo "$D first $N: gen $((END - START)) s" >> scores.txt
  grep -E 'pass@1|base tests|plus tests' eval-$D.log >> scores.txt
done
kill $SRV 2>/dev/null; wait $SRV 2>/dev/null
echo done >> scores.txt
