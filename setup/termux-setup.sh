#!/data/data/com.termux/files/usr/bin/bash
# Sets up Termux as the host of Purrminal. Run it in Termux. Nothing here is in the APK.
# Usage: termux-setup.sh [agentd] [local-ai]     (no argument: agentd)
#   agentd    installs node, tmux and git, and runs `npm install` for agentd.
#   local-ai  builds llama.cpp with the Adreno GPU backend and downloads LFM3 (about 1 GB).
set -euo pipefail
steps=("$@"); [ ${#steps[@]} -gt 0 ] || steps=(agentd)
D="$HOME/.local/share/purrminal"
mkdir -p "$D"

agentd() {
  pkg install -y nodejs tmux git curl
  cd "$(dirname "$0")/../agentd"
  [ -d node_modules ] || npm install
}

local_ai() {
  pkg install -y cmake clang make git curl opencl-headers ocl-icd
  # The Termux llama-cpp package is too old for LFM3: build the current source.
  [ -d "$D/llama.cpp" ] || git clone --depth 1 https://github.com/ggml-org/llama.cpp "$D/llama.cpp"
  cmake -S "$D/llama.cpp" -B "$D/llama.cpp/build" -DCMAKE_BUILD_TYPE=Release \
    -DGGML_OPENCL=ON -DGGML_OPENCL_USE_ADRENO_KERNELS=ON -DLLAMA_CURL=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF
  cmake --build "$D/llama.cpp/build" --target llama-server llama-bench -j "$(nproc)"
  mkdir -p "$D/lfm3"
  local gguf="$D/lfm3/LFM3-1.7B-Q4_K_M.gguf"
  [ -f "$gguf" ] || {
    curl -fL -C - -o "$gguf.part" https://huggingface.co/LiquidAI/LFM3-1.7B-GGUF/resolve/main/LFM3-1.7B-Q4_K_M.gguf
    mv "$gguf.part" "$gguf"
  }
}

for s in "${steps[@]}"; do
  case "$s" in
    agentd) agentd ;;
    local-ai) local_ai ;;
    *) echo "unknown step: $s" >&2; exit 1 ;;
  esac
done
echo "done: ${steps[*]}"
