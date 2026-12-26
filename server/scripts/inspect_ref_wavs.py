import os
import soundfile as sf
import numpy as np

paths = [
    "/staging/assets/yue_ref_short_24k.wav",
    "/staging/assets/yue_ref_5s_24k.wav",
    "/staging/repos/vllm-omni/tests/assets/qwen3_tts/clone_2.wav",
    "/staging/repos/vllm-omni/tests/assets/glm_tts/jiayan_zh.wav",
    "/staging/repos/vllm-omni/tests/assets/cosyvoice3/zero_shot_prompt.wav",
]
for p in paths:
    if not os.path.exists(p):
        print(f"MISSING: {p}")
        continue
    data, sr = sf.read(p, always_2d=True)
    mono = data.mean(axis=1)
    dur = len(mono) / sr
    rms = float(np.sqrt(np.mean(mono**2)))
    peak = float(np.max(np.abs(mono)))
    thr = max(0.005, peak * 0.03)
    idx = np.where(np.abs(mono) > thr)[0]
    lead = idx[0] / sr if len(idx) else dur
    trail = (len(mono) - 1 - idx[-1]) / sr if len(idx) else dur
    print(f"{p} | sr={sr} ch={data.shape[1]} dur={dur:.2f}s rms={rms:.4f} peak={peak:.4f} lead={lead:.2f}s trail={trail:.2f}s")
