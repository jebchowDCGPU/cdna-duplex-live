import os
from pathlib import Path
import numpy as np
import soundfile as sf

out_dir = Path("/staging/assets")
out_dir.mkdir(parents=True, exist_ok=True)

specs = [
    (
        "/staging/repos/vllm-omni/tests/assets/cosyvoice3/zero_shot_prompt.wav",
        "zh_ref_short_24k.wav",
        "zh_ref_short_text.txt",
        "希望你以后能够做的比我还好呦。",
    ),
    (
        "/staging/repos/vllm-omni/tests/assets/qwen3_tts/clone_2.wav",
        "en_ref_short_24k.wav",
        "en_ref_short_text.txt",
        "Okay. Yeah. I resent you. I love you. I respect you. But you know what? You blew it! And thanks to you.",
    ),
]

for src, wav_name, txt_name, transcript in specs:
    data, sr = sf.read(src, dtype="float32", always_2d=True)
    mono = data.mean(axis=1)
    assert sr == 24000, f"Unexpected sr {sr} for {src}"
    peak = float(np.max(np.abs(mono)))
    thr = max(0.005, peak * 0.02)
    idx = np.where(np.abs(mono) > thr)[0]
    pad = int(0.08 * sr)
    start = max(0, int(idx[0]) - pad) if len(idx) else 0
    end = min(len(mono), int(idx[-1]) + 1 + pad) if len(idx) else len(mono)
    trimmed = np.ascontiguousarray(mono[start:end], dtype=np.float32)
    wav_path = out_dir / wav_name
    txt_path = out_dir / txt_name
    sf.write(str(wav_path), trimmed, sr, subtype="PCM_16")
    txt_path.write_text(transcript, encoding="utf-8")
    rms = float(np.sqrt(np.mean(trimmed**2)))
    print(f"WROTE {wav_path} | sr={sr} dur={len(trimmed)/sr:.2f}s (was {len(mono)/sr:.2f}s) rms={rms:.4f} text={transcript!r}")
