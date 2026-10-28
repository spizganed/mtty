#!/bin/sh
# Context and flag tests with llama-bench on the fast cores. Output: one table row per run.
B=$HOME/.local/share/meowtty/lfm3/llama.cpp/build/bin
export LD_LIBRARY_PATH=$B
M=$HOME/.local/share/meowtty/lfm3
run() { echo "## $*"; taskset -c 4-7 $B/llama-bench "$@" -fa 1 -p 512 -n 64 -r 1 2>&1 | command grep -E "pp512|tg64"; }
L=$M/LFM3-1.7B-QAD-Q4_0.gguf
run -m $L -t 3 -d 0
run -m $L -t 3 -d 0 -ctk q8_0 -ctv q8_0
run -m $L -t 4 -d 0
run -m $L -t 3 -d 8192
run -m $L -t 3 -d 8192 -ctk q8_0 -ctv q8_0
run -m $L -t 3 -d 0 -ub 256
run -m $L -t 3 -d 0 -ub 1024
E=$M/LFM2.5-8B-A1B-Q4_0.gguf
run -m $E -t 3 -d 4096
run -m $E -t 3 -d 4096 -ctk q8_0 -ctv q8_0
echo DONE
