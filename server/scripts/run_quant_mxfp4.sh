#!/usr/bin/env bash
set -euo pipefail
# Run this AFTER plugging in the MI350P (check `rocminfo | grep gfx950`).
# Optional arg: scheme (mxfp4 | mxfp4_weight_only | mxfp4_fp8), default mxfp4
SCHEME="${1:-mxfp4}"
MODEL="${2:-$HOME/realtime1-staging/models/realtime1-mini-thinker}"
OUT="${3:-$HOME/realtime1-staging/models/realtime1-mini-thinker-${SCHEME}-moe}"

echo "=== Dry-run tensor audit ==="
~/vllm_env/bin/python ~/realtime1-staging/quant/quantize_mxfp4_moe.py --model "$MODEL" --dry-run

echo "=== Launching Quark f2f quantization (scheme=$SCHEME) ==="
~/vllm_env/bin/python ~/realtime1-staging/quant/quantize_mxfp4_moe.py \
  --model "$MODEL" \
  --out "$OUT" \
  --scheme "$SCHEME" \
  --device cuda:0
