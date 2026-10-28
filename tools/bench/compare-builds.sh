#!/bin/sh
# Compare the Termux build with the official Android build on the same model.
G=$HOME/models/granite-4.2-3b-Q4_0.gguf
L=$HOME/models/../.local/share/meowtty/lfm3/LFM3-1.7B-QAD-Q4_0.gguf
T=$HOME/.local/share/meowtty/lfm3/llama.cpp/build/bin
A=$HOME/bench/llama-android/x/llama-b11962
for m in $L $G; do
  echo "## termux-build $(basename $m)"; LD_LIBRARY_PATH=$T taskset -c 4-7 $T/llama-bench -m $m -t 4 -fa 1 -p 512 -n 64 -r 2 2>&1 | command grep -E "pp512|tg64"
  echo "## official-android $(basename $m)"; LD_LIBRARY_PATH=$A taskset -c 4-7 $A/llama-bench -m $m -t 4 -fa 1 -p 512 -n 64 -r 2 2>&1 | command grep -E "pp512|tg64|rror|Backend|load"
done
echo DONE
