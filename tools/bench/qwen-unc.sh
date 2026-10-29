#!/bin/sh
# Speed and memory of the uncensored Qwen3.5 models at depth, on the fast cores, with the KV cache at f16 and at q8_0.
# Run on the phone, detached: setsid nohup sh qwen-unc.sh > qwen-unc.log 2>&1 &
# The depths 0, 16384 and 65536 show how the read and write speed fall in a long chat.
B=$HOME/.local/share/meowtty/lfm3/llama.cpp/build/bin
export LD_LIBRARY_PATH=$B
run() { echo "## $*"; taskset -c 4-7 $B/llama-bench "$@" -ngl 0 -fa 1 -t 4 -p 512 -n 64 -r 1 2>&1 | command grep -E "pp512|tg64"; free -m | sed -n 2p; }
for M in Qwen3.5-2B Qwen3.5-4B; do
  F=$HOME/models/$M-Uncensored-HauhauCS-Aggressive-Q4_K_M.gguf
  run -m $F -d 0
  run -m $F -d 16384
  run -m $F -d 65536
  run -m $F -d 65536 -ctk q8_0 -ctv q8_0
done
echo DONE
