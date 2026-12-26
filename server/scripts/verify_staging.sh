#!/usr/bin/env bash
set -u
echo "=== MODELS ==="
du -sh ~/realtime1-staging/models/* 2>/dev/null || true
echo "=== THINKER SHARDS ==="
ls ~/realtime1-staging/models/realtime1-mini-thinker/*.safetensors 2>/dev/null | wc -l
echo "=== ATD FILES ==="
ls ~/realtime1-staging/models/realtime1-mini-atd/*.safetensors 2>/dev/null | wc -l
echo "=== QWEN3-TTS FILES ==="
ls ~/realtime1-staging/models/Qwen3-TTS-12Hz-1.7B-Base/*.safetensors 2>/dev/null | wc -l
ls ~/realtime1-staging/models/Qwen3-TTS-12Hz-1.7B-CustomVoice/*.safetensors 2>/dev/null | wc -l
ls ~/realtime1-staging/models/Qwen3-TTS-Tokenizer-12Hz/*.safetensors 2>/dev/null | wc -l
echo "=== REPOS ==="
for d in apostate Qwen3-TTS sglang-omni vllm-omni; do
  if [ -d ~/realtime1-staging/repos/$d/.git ] && git -C ~/realtime1-staging/repos/$d rev-parse HEAD >/dev/null 2>&1; then
    echo "OK: $d ($(git -C ~/realtime1-staging/repos/$d log -1 --oneline))"
  else
    echo "PENDING/MISSING: $d"
  fi
done
echo "=== DISK FREE ==="
df -h /
echo "=== DOWNLOAD LOG TAIL ==="
tail -n 10 ~/realtime1-staging/logs/download.log 2>/dev/null || true
echo "=== CLONE LOG TAIL ==="
tail -n 10 ~/realtime1-staging/logs/clone.log 2>/dev/null || true
