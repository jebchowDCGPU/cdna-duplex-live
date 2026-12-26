import numpy as np, soundfile as sf
a, sr = sf.read("/staging/logs/_mem_t1.wav", dtype="float32")
if a.ndim > 1: a = a.mean(axis=1)
win = int(sr * 0.02)
rms = np.array([np.sqrt(np.mean(a[i:i+win]**2)) for i in range(0, len(a)-win, win)])
sil = rms < 0.01
best = (0, 0, 0)
cur = 0; st = 0
for i, s in enumerate(sil):
    if s and i > 10 and i < len(sil) - 15:
        if cur == 0: st = i
        cur += 1
        if cur > best[0]: best = (cur, st, i)
    else:
        cur = 0
print(f"_mem_t1.wav dur={len(a)/sr:.2f}s longest_internal_silence={best[0]*0.02:.2f}s ({best[1]*0.02:.2f}s -> {best[2]*0.02:.2f}s)")
