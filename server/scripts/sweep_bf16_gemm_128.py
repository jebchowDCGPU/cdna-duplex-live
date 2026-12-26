import os, torch, aiter
from pathlib import Path
from aiter.tuned_gemm import tgemm

print("=== INSPECT tgemm available backends ===")
import inspect
from aiter.tuned_gemm import TunedGemm
for nm in ("mm", "soltype_map"):
    if hasattr(TunedGemm, nm):
        obj = getattr(TunedGemm, nm)
        print(nm, ":", obj if not callable(obj) else "")
print("tgemm.soltype:", getattr(tgemm, "soltype", None))
print("aiter.ops.gemm_op_a16w16 attrs:", [a for a in dir(aiter) if "gemm" in a.lower() or "wvSplitK" in a or "skinny" in a.lower() or "bf16" in a.lower()][:40])

# Show existing (gfx950, 256) tuned rows for our exact N,K shapes!
src_lines = Path("/tmp/aiter_configs/bf16_tuned_gemm.csv").read_text().splitlines()
hdr = src_lines[0]
print("\nHeader:", hdr)
target_nk = {(12288, 2048), (9216, 2048), (2048, 4096), (1024, 2048), (2048, 512), (256, 2048), (252288, 2048)}
matches = {}
for l in src_lines[1:]:
    p = l.split(",")
    if len(p) < 12 or p[0] != "gfx950": continue
    try:
        m, n, k = int(p[2]), int(p[3]), int(p[4])
    except Exception:
        continue
    if (n, k) in target_nk and m in (1, 2, 4, 8) and p[6] == "torch.bfloat16" and p[7] == "torch.bfloat16" and p[5] == "False":
        matches[(p[1], m, n, k)] = l
print(f"Found {len(matches)} exact matching rows in bf16_tuned_gemm.csv:")
for key in sorted(matches):
    print(" ", matches[key])

# Check actual CUDA-graph speed across: torch F.linear vs aiter.wvSplitK / gemm_a16w16_asm / skinny!
print("\n=== BENCHMARKING ACTUAL KERNEL BACKENDS ON MI350P (M=1, 2, 4) ===")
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

has_wv = hasattr(aiter, "wvSplitK")
has_wv_rc = hasattr(aiter, "wvSplitKrc")
has_skinny = hasattr(aiter, "gemm_a16w16_asm")
has_a16w16 = hasattr(aiter, "gemm_a16w16")
print(f"has_wv={has_wv} has_wv_rc={has_wv_rc} has_gemm_a16w16_asm={has_skinny} has_gemm_a16w16={has_a16w16}")

# Also check vllm's custom wvSplitK / skinny ops
try:
    from vllm._custom_ops import wvSplitK as vllm_wv
    print("has vllm._custom_ops.wvSplitK")
except Exception:
    vllm_wv = None
try:
    import aiter.ops.triton.gemm.basic.gemm_a16w16 as trg
    print("has triton gemm_a16w16:", [x for x in dir(trg) if "gemm" in x])
except Exception as e:
    trg = None
    print("no triton gemm_a16w16:", e)

# Check skinny_gemm / hipblaslt / aiter.gemm_a16w16 / asm solutions via aiter.tuned_gemm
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
for M in (1, 2, 4):
    print(f"\n--- M={M} ---")
    for nm, N, K, cnt in SHAPES:
        A = torch.randn((M, K), dtype=torch.bfloat16, device="cuda")
        B = torch.randn((N, K), dtype=torch.bfloat16, device="cuda")
        bytes_rw = (N * K + M * K + M * N) * 2
        row = []
        us_torch = cg_us(lambda: torch.nn.functional.linear(A, B))
        bw_t = bytes_rw / (us_torch * 1e-6) / 1e12
        row.append(f"torch={us_torch:5.1f}us({bw_t:.2f}TB/s)")
        # Try aiter's tuned_gemm skinny/hipblaslt/asm directly
        for sol_fn_name in ("_hipb_mm", "_skinny_mm", "_asm_mm", "_triton_mm"):
            pass
        if has_a16w16:
            try:
                us_a = cg_us(lambda: aiter.gemm_a16w16(A, B))
                row.append(f"a16w16={us_a:5.1f}us")
            except Exception as e:
                row.append(f"a16w16=ERR")
        if has_wv:
            try:
                us_w = cg_us(lambda: aiter.wvSplitK(B, A))
                row.append(f"wvSplitK={us_w:5.1f}us")
            except Exception:
                pass
        # Check aiter.hipb_mm
        if hasattr(aiter, "hipb_mm"):
            try:
                BT = B.t()
                us_h = cg_us(lambda: aiter.hipb_mm(A, BT, solution_index=-1))
                row.append(f"hipb={us_h:5.1f}us")
            except Exception:
                row.append("hipb=ERR")
        # Check aiter skinny_gemm / wvSplitK / gemm_a16w16_atomic
        for fn_nm in ("skinny_gemm", "wvSplitK_bf16", "wv_splitk_small_fp16_bf16"):
            fn = getattr(aiter, fn_nm, None)
            if callable(fn):
                try:
                    us_x = cg_us(lambda: fn(A, B))
                    row.append(f"{fn_nm}={us_x:5.1f}us")
                except Exception:
                    pass
        # Check triton skinny / splitk gemm
        if trg is not None and hasattr(trg, "gemm_a16w16"):
            try:
                us_tr = cg_us(lambda: trg.gemm_a16w16(A, B))
                row.append(f"triton={us_tr:5.1f}us")
            except Exception:
                pass
        print(f"  {nm:10s} ({N:6d}x{K:4d}, x{cnt:2d}) | " + " | ".join(row), flush=True)
