import inspect, torch, aiter
import vllm._custom_ops as vops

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

# Test signatures of skinny / splitK kernels
for name, fn in [
    ("aiter.wvSpltK", getattr(aiter, "wvSpltK", None)),
    ("aiter.wv_splitk_small_fp16_bf16", getattr(aiter, "wv_splitk_small_fp16_bf16", None)),
    ("aiter.gemm_a16w16_asm", getattr(aiter, "gemm_a16w16_asm", None)),
    ("aiter.gemm_a16w16_opus", getattr(aiter, "gemm_a16w16_opus", None)),
    ("vops.wvSplitK", getattr(vops, "wvSplitK", None)),
    ("vops.fp32_router_gemm", getattr(vops, "fp32_router_gemm", None)),
]:
    if fn is None: continue
    try:
        print(f"{name}: {inspect.signature(fn)}")
    except Exception:
        print(f"{name}: (no py sig) doc={getattr(fn, '__doc__', '')[:120]!r}")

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

# Also test fused qkv_gdn+gdn_z? Wait: check kernel speed directly with wvSplitK / wv_splitk_small / torch.compile!
for M in (1, 2, 4):
    print(f"\n=== M={M} (CU_COUNT=128) ===")
    tot_t = 0.0; tot_b = 0.0
    for nm, N, K, cnt in SHAPES:
        A = torch.randn((M, K), dtype=torch.bfloat16, device="cuda")
        B = torch.randn((N, K), dtype=torch.bfloat16, device="cuda")
        bytes_rw = (N * K + M * K + M * N) * 2
        ref = torch.nn.functional.linear(A, B)
        us_t = cg_us(lambda: torch.nn.functional.linear(A, B))
        best_us, best_nm = us_t, "torch"
        info = [f"torch={us_t:5.1f}us"]

        # vllm._custom_ops.wvSplitK(in_a, in_b, out_c, cu_count, bias=None)
        if hasattr(vops, "wvSplitK"):
            for cu in (128, 64, 32):
                try:
                    out = torch.empty((M, N), dtype=torch.bfloat16, device="cuda")
                    def run_wv(cu=cu):
                        return vops.wvSplitK(B, A, out, cu)
                    run_wv()
                    cos = torch.nn.functional.cosine_similarity(ref.float().flatten(), out.float().flatten(), dim=0).item()
                    if cos > 0.999:
                        u = cg_us(run_wv)
                        info.append(f"wv{cu}={u:5.1f}us")
                        if u < best_us: best_us, best_nm = u, f"wvSplitK({cu})"
                except Exception as e:
                    if cu == 128:
                        info.append(f"wv=ERR({str(e)[:28]})")
                    break

        # aiter.wv_splitk_small_fp16_bf16
        if hasattr(aiter, "wv_splitk_small_fp16_bf16"):
            try:
                out2 = torch.empty((M, N), dtype=torch.bfloat16, device="cuda")
                def run_ws():
                    return aiter.wv_splitk_small_fp16_bf16(B, A, out2)
                run_ws()
                cos = torch.nn.functional.cosine_similarity(ref.float().flatten(), out2.float().flatten(), dim=0).item()
                if cos > 0.999:
                    u = cg_us(run_ws)
                    info.append(f"wvsm={u:5.1f}us")
                    if u < best_us: best_us, best_nm = u, "wvsm"
            except Exception as e:
                info.append(f"wvsm=ERR({str(e)[:28]})")

        # aiter.wvSpltK(in_a, in_b, bias, cu_count)
        if hasattr(aiter, "wvSpltK"):
            try:
                def run_awv():
                    return aiter.wvSpltK(B, A, None, 128)
                o3 = run_awv()
                cos = torch.nn.functional.cosine_similarity(ref.float().flatten(), o3.float().flatten(), dim=0).item()
                if cos > 0.999:
                    u = cg_us(run_awv)
                    info.append(f"awv={u:5.1f}us")
                    if u < best_us: best_us, best_nm = u, "awv"
            except Exception as e:
                info.append(f"awv=ERR({str(e)[:28]})")

        tot_t += us_t * cnt
        tot_b += best_us * cnt
        bw = bytes_rw / (best_us * 1e-6) / 1e12
        print(f"  {nm:10s} ({N:6d}x{K:4d}, x{cnt:2d}) | BEST={best_nm:12s} {best_us:5.1f}us ({bw:.2f}TB/s) | " + " | ".join(info), flush=True)
    print(f"  TOTAL M={M}: torch={tot_t/1000:.2f}ms -> best={tot_b/1000:.2f}ms (save {(tot_t-tot_b)/1000:.2f}ms, {tot_t/tot_b:.2f}x!)")
