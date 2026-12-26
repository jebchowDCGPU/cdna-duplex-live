#!/usr/bin/env bash
set -euo pipefail

exec docker exec -d \
  -e VLLM_OMNI_TARGET_DEVICE=rocm \
  -e VLLM_ROCM_USE_AITER=1 \
  -e AITER_CONFIG_FMOE=/staging/aiter_configs/fmoe_mi350p_128.csv \
  -e AITER_CONFIG_GEMM_BF16=/staging/aiter_configs/bf16_tuned_gemm_mi350p_128.csv \
  -e VLLM_SKINNY_GEMM_MAX_WEIGHT_BYTES=2147483648 \
  -e MIOPEN_FIND_MODE=NORMAL \
  -e MIOPEN_DEBUG_CONV_DIRECT=0 \
  -e MIOPEN_DEBUG_CONV_GEMM=0 \
  -e FISH_ATD_TIMEOUT_S=2.0 \
  -e FISH_ATD_K_CONFIRM=1 \
  -e FISH_ATD_CONFIRM_EXTRA_CHUNKS=0 \
  -e FISH_EAGER_DYNAMIC_HOLD=1 \
  -e FISH_EAGER_SHORT_TURN_S=1.2 \
  -e FISH_EAGER_EXTRA_CHUNKS=1 \
  -e FISH_ENABLE_THINKING=1 \
  -e FISH_TONE_STATE_LOCK=1 \
  -e FISH_LAT_TRACE=1 \
  -e FISH_TOOL_TRACE=1 \
  -e FISH_VOICES_DIR=/staging/voices \
  -e FISH_TTS_REF_AUDIO=/staging/assets/yue_ref_short_24k.wav \
  -e FISH_TTS_REF_TEXT_FILE=/staging/assets/yue_ref_short_text.txt \
  -e FISH_TTS_REF_AUDIO_YUE=/staging/assets/yue_ref_short_24k.wav \
  -e FISH_TTS_REF_TEXT_FILE_YUE=/staging/assets/yue_ref_short_text.txt \
  -e FISH_TTS_REF_AUDIO_ZH=/staging/assets/zh_ref_short_24k.wav \
  -e FISH_TTS_REF_TEXT_FILE_ZH=/staging/assets/zh_ref_short_text.txt \
  -e FISH_TTS_REF_AUDIO_EN=/staging/assets/en_ref_short_24k.wav \
  -e FISH_TTS_REF_TEXT_FILE_EN=/staging/assets/en_ref_short_text.txt \
  realtime1-omni bash -c '
    exec /usr/local/bin/vllm serve /staging/models/realtime1-mini-thinker-mxfp4-moe \
      --omni \
      --deploy-config /staging/deploy/fish_realtime_duplex_s2_pro_mi350p_mxfp4_turbo_v5.yaml \
      --host 0.0.0.0 \
      --port 8091 \
      > /staging/logs/duplex_s2pro_mxfp4_turbo_v11.log 2>&1
  '
