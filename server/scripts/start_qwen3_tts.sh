#!/usr/bin/env bash
set -euo pipefail
# Quick Qwen3-TTS smoke test / starter (uses Base for cloning or CustomVoice for 9 built-in voices)
MODEL="${1:-$HOME/realtime1-staging/models/Qwen3-TTS-12Hz-1.7B-CustomVoice}"
export HIP_VISIBLE_DEVICES="${HIP_VISIBLE_DEVICES:-0}"

echo "Model staged at: $MODEL"
echo "Install qwen-tts once GPU is active (do NOT overwrite ROCm torch):"
echo "  ~/vllm_env/bin/pip install --no-deps qwen-tts"
echo "  (plus pure-python deps: soundfile, librosa, etc. as needed)"
echo "Repo staged at: $HOME/realtime1-staging/repos/Qwen3-TTS"
