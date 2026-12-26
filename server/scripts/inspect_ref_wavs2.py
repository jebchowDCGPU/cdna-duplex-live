import soundfile as sf, numpy as np, glob
for pat in [
    "/staging/repos/vllm-omni/tests/assets/glm_tts/voice_clone/*.wav",
    "/staging/repos/vllm-omni/tests/assets/semantic_vad/*.wav",
    "/staging/repos/vllm-omni/tests/assets/minicpmo_4_5/*.wav",
]:
    for p in sorted(glob.glob(pat)):
        d, sr = sf.read(p, always_2d=True)
        m = d.mean(axis=1)
        rms = float(np.sqrt(np.mean(m**2)))
        print(f"{p.split('assets/')[1]} | sr={sr} dur={len(m)/sr:.2f}s rms={rms:.4f}")
