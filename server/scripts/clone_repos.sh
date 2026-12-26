#!/usr/bin/env bash
set -u
cd ~/realtime1-staging/repos
for pair in \
  "https://github.com/heterodoxin/apostate.git|apostate" \
  "https://github.com/QwenLM/Qwen3-TTS.git|Qwen3-TTS" \
  "https://github.com/sgl-project/sglang-omni.git|sglang-omni" \
  "https://github.com/vllm-project/vllm-omni.git|vllm-omni"; do
  url="${pair%%|*}"
  name="${pair##*|}"
  if [ -d "$name/.git" ] && git -C "$name" rev-parse HEAD >/dev/null 2>&1; then
    echo "[SKIP] $name"
  else
    rm -rf "$name"
    echo "[START] $name"
    if git clone --depth 1 "$url" "$name"; then
      echo "[DONE] $name $(git -C "$name" log -1 --oneline)"
    else
      echo "[FAIL] $name"
    fi
  fi
done
echo "[CLONES ALL DONE]"
