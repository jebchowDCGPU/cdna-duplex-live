import numpy as np, soundfile as sf
a, sr = sf.read("/staging/logs/_mem_t1.wav", dtype="float32")
if a.ndim > 1: a = a.mean(axis=1)
# Replace 1.46s synthetic silence with realistic 0.50s period pause
p1 = a[:int(2.10 * sr)]
p2 = a[int(3.50 * sr):]
joined = np.concatenate([p1, np.zeros(int(0.50 * sr), dtype=np.float32), p2])
sf.write("/staging/logs/_mem_t1_500ms.wav", joined, sr, subtype="PCM_16")
print(f"Wrote _mem_t1_500ms.wav dur={len(joined)/sr:.2f}s (internal gap=0.50s)")
