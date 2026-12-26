import os, torch, aiter
from pathlib import Path

try:
    aiter.hipb_create_extension()
    HAS_HIPB = True
except Exception as e:
    HAS_HIPB = False
    print("hipb_create_extension failed:", e)

def cg_us(fn, reps=100):
    for _ in range(10): fn()
    torch.cuda.synchronize()
    g = torch.cuda.CUDAGraph()
    with torch.cuda.graph(g): fn()
    for _ in range(5): g.replay()
    torch.cuda.synchronize()
    e0 = torch.cuda.Event(enable_timing=True); e1 = torch.cuda.Event(enable_timing=True)
    e0.record()
    for _ in range(reps): g.replay()
    e1.record()
    torch.cuda.synchronize()
    return e0.elapsed_time(e1) * 1000.0 / reps

# Probe aiter.ops.gemm_op_a16w16 / skinny_gemm / wvSplitK / hipb_findallsols
import aiter.tuned_gemm as tg
print("aiter.tuned_gemm soltype:", tg.soltype if hasattr(tg, "soltype") else "N/A")
print("wvSplitK funcs:", [a for a in dir(aiter) if "wv" in a.lower() or "split" in a.lower() or "skinny" in a.lower() or "gemm_a16w16" in a.lower()])

# Also check vllm rocm wvSplitK
try:
    import vllm._custom_ops as vops
    print("vllm wvSplitK:", [a for a in dir(vops) if "wv" in a.lower() or "split" in a.lower() or "skinny" in a.lower() or "llgemm" in a.lower() or "gemm" in a.lower()][:20])
except Exception as e:
    print("no vllm._custom_ops:", e)

# Measure peak HBM BW on MI350P first!
big = torch.empty((1024 * 1024 * 256,), dtype=torch.bfloat16, device="cuda")  # 512MB
big2 = torch.empty_like(big)
us_copy = cg_us(lambda: big2.copy_(big), reps=40)
print(f"\nMeasured HBM copy BW (512MB R+W): {(2 * 512e6) / (us_copy * 1e-6) / 1e12:.2f} TB/s ({us_copy:.1f} us)")
del big, big2

SHAPES = [
    ("qkv_gdn",   12288,  2048, 30),
    ("gdn_z",      9216,  2048, 30),
    ("gdn_out",    2048,  4096, 30),
    ("attn_qkv",   1024,  2048, 10),
    ("attn_o",     2048,  4096, 10),
    ("shared_gu",  1024,  2048, 40),
    ("shared_d",   2048,   512, 40),
    ("router",      256,  2048, 40),
    ("lm_head",  252288,  2048,  1),
]

# Also check if aiter's tuned_gemm skinny_gemm / splitk / hipb_findallsols works!
for M in (1, 2, 4):
    print(f"\n=== M={M} ===")
    tot_torch = 0.0
    tot_best = 0.0
    for nm, N, K, cnt in SHAPES:
        A = torch.randn((M, K), dtype=torch.bfloat16, device="cuda")
        B = torch.randn((N, K), dtype=torch.bfloat16, device="cuda")
        BT = B.t()
        bytes_rw = (N * K + M * K + M * N) * 2
        us_t = cg_us(lambda: torch.nn.functional.linear(A, B))
        best_us, best_nm = us_t, "torch"
        info = [f"torch={us_t:5.1f}us({bytes_rw/(us_t*1e-6)/1e12:.2f}TB/s)"]

        # hipBLASLt find all solutions (pick top 10 fastest!)
        if HAS_HIPB:
            try:
                sols = aiter.hipb_findallsols(A, BT)
                best_h, best_sid = 1e9, -1
                for sid in sols[:40]:
                    try:
                        us_h = cg_us(lambda s=sid: aiter.hipb_mm(A, BT, solution_index=s), reps=40)
                        if us_h < best_h:
                            best_h, best_sid = us_h, sid
                    except Exception:
                        pass
                if best_sid >= 0:
                    info.append(f"hipb[{best_sid}]={best_h:5.1f}us({bytes_rw/(best_h*1e-6)/1e12:.2f}TB/s)")
                    if best_h < best_us: best_us, best_nm = best_h, f"hipb[{best_sid}]"
            except Exception as e:
                info.append(f"hipb=ERR({str(e)[:25]})")

        # aiter.wvSplitKrc / wvSplitK (if available)
        for fn_nm in ("wvSplitK", "wvSplitKrc", "skinny_gemm"):
            fn = getattr(aiter, fn_nm, None)
            if callable(fn):
                try:
                    us_w = cg_us(lambda: fn(B, A))
                    info.append(f"{fn_nm}={us_w:5.1f}us")
                    if us_w < best_us: best_us, best_nm = us_w, fn_nm
                except Exception:
                    pass

        tot_torch += us_t * cnt
        tot_best += best_us * cnt
        print(f"  {nm:10s} ({N:6d}x{K:4d}, x{cnt:2d}) | BEST={best_nm:12s} {best_us:5.1f}us | " + " | ".join(info), flush=True)
    print(f"  TOTAL M={M}: torch={tot_torch/1000:.2f}ms -> best={tot_best/1000:.2f}ms (save {(tot_torch-tot_best)/1000:.2f}ms, {tot_torch/tot_best:.2f}x!)")
