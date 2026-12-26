import torch, aiter
import vllm._custom_ops as vops

def cg_us(fn, reps=120):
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

        # vops.wvSplitK(in_a=B[N,K], in_b=A[M,K], cu_count=128)
        for cu in (128, 64, 32):
            try:
                o = vops.wvSplitK(B, A, cu)
                if o.shape != ref.shape:
                    o = o.view_as(ref)
                cos = torch.nn.functional.cosine_similarity(ref.float().flatten(), o.float().flatten(), dim=0).item()
                if cos > 0.999:
                    u = cg_us(lambda cu=cu: vops.wvSplitK(B, A, cu))
                    info.append(f"v_wv{cu}={u:5.1f}us")
                    if u < best_us: best_us, best_nm = u, f"v_wv{cu}"
                elif cu == 128:
                    info.append(f"v_wv=cos{cos:.3f}")
            except Exception as e:
                if cu == 128:
                    info.append(f"v_wv=ERR({str(e)[:28]})")
                break

        # aiter.wvSpltK(B, A, out, M, cu)
        for cu in (128, 64):
            try:
                out = torch.empty((M, N), dtype=torch.bfloat16, device="cuda")
                aiter.wvSpltK(B, A, out, M, cu)
                cos = torch.nn.functional.cosine_similarity(ref.float().flatten(), out.float().flatten(), dim=0).item()
                if cos > 0.999:
                    u = cg_us(lambda cu=cu: aiter.wvSpltK(B, A, out, M, cu))
                    info.append(f"a_wv{cu}={u:5.1f}us")
                    if u < best_us: best_us, best_nm = u, f"a_wv{cu}"
            except Exception as e:
                if cu == 128:
                    info.append(f"a_wv=ERR({str(e)[:24]})")
                break

        # aiter.wv_splitk_small_fp16_bf16(B, A, out, M, cu)
        for cu in (128, 64):
            try:
                out = torch.empty((M, N), dtype=torch.bfloat16, device="cuda")
                aiter.wv_splitk_small_fp16_bf16(B, A, out, M, cu)
                cos = torch.nn.functional.cosine_similarity(ref.float().flatten(), out.float().flatten(), dim=0).item()
                if cos > 0.999:
                    u = cg_us(lambda cu=cu: aiter.wv_splitk_small_fp16_bf16(B, A, out, M, cu))
                    info.append(f"wvsm{cu}={u:5.1f}us")
                    if u < best_us: best_us, best_nm = u, f"wvsm{cu}"
            except Exception as e:
                if cu == 128:
                    info.append(f"wvsm=ERR({str(e)[:24]})")
                break

        # aiter.gemm_a16w16_opus(A, B)
        try:
            o = aiter.gemm_a16w16_opus(A, B)
            cos = torch.nn.functional.cosine_similarity(ref.float().flatten(), o.float().flatten(), dim=0).item()
            if cos > 0.999:
                u = cg_us(lambda: aiter.gemm_a16w16_opus(A, B))
                info.append(f"opus={u:5.1f}us")
                if u < best_us: best_us, best_nm = u, "opus"
        except Exception as e:
            info.append(f"opus=ERR({str(e)[:24]})")

        tot_t += us_t * cnt
        tot_b += best_us * cnt
        bw = bytes_rw / (best_us * 1e-6) / 1e12
        print(f"  {nm:10s} ({N:6d}x{K:4d}, x{cnt:2d}) | BEST={best_nm:8s} {best_us:5.1f}us ({bw:.2f}TB/s) | " + " | ".join(info), flush=True)
    print(f"  TOTAL M={M}: torch={tot_t/1000:.2f}ms -> best={tot_b/1000:.2f}ms (save {(tot_t-tot_b)/1000:.2f}ms, {tot_t/tot_b:.2f}x!)")
