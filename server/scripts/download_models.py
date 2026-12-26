import os
import time
from huggingface_hub import snapshot_download

os.environ.setdefault("HF_HUB_ENABLE_HF_TRANSFER", "1")
os.environ.setdefault("HF_HUB_DISABLE_PROGRESS_BARS", "1")

BASE = os.path.expanduser("~/realtime1-staging/models")
MODELS = [
    ("fishaudio/realtime1-mini-thinker", "realtime1-mini-thinker"),
    ("fishaudio/realtime1-mini-atd", "realtime1-mini-atd"),
    ("Qwen/Qwen3-TTS-12Hz-1.7B-Base", "Qwen3-TTS-12Hz-1.7B-Base"),
    ("Qwen/Qwen3-TTS-12Hz-1.7B-CustomVoice", "Qwen3-TTS-12Hz-1.7B-CustomVoice"),
    ("Qwen/Qwen3-TTS-Tokenizer-12Hz", "Qwen3-TTS-Tokenizer-12Hz"),
]

for repo_id, dirname in MODELS:
    dest = os.path.join(BASE, dirname)
    os.makedirs(dest, exist_ok=True)
    t0 = time.time()
    print(f"[START] {repo_id} -> {dest}", flush=True)
    try:
        snapshot_download(
            repo_id=repo_id,
            local_dir=dest,
            max_workers=8,
        )
        print(f"[DONE]  {repo_id} in {time.time() - t0:.1f}s", flush=True)
    except Exception as e:
        print(f"[FAIL]  {repo_id}: {e}", flush=True)
        raise

print("[ALL DONE]", flush=True)
