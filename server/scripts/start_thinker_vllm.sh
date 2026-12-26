#!/usr/bin/env bash
set -euo pipefail
# Launch FishAudio Realtime1-Mini-Thinker on ROCm (MI350P / gfx950)
# Usage: ./start_thinker_vllm.sh [MODEL_DIR] [PORT]
MODEL="${1:-$HOME/realtime1-staging/models/realtime1-mini-thinker}"
PORT="${2:-8003}"

export VLLM_OMNI_TARGET_DEVICE=rocm
export VLLM_ROCM_USE_AITER=1
export HIP_VISIBLE_DEVICES="${HIP_VISIBLE_DEVICES:-0}"

echo "Starting Thinker via vllm serve (check vllm-omni docs if custom FishOmniModel plugin flag is needed)"
echo "  MODEL=$MODEL  PORT=$PORT"
exec ~/vllm_env/bin/vllm serve "$MODEL" \
  --host 0.0.0.0 \
  --port "$PORT" \
  --trust-remote-code \
  --dtype bfloat16 \
  --kv-cache-dtype fp8 \
  --max-model-len 32768 \
  --gpu-memory-utilization 0.65
