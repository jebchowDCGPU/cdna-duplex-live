import os, sys, subprocess, json
from pathlib import Path

CANDIDATES = {
    "untuned": None,
    "mxmoe_16_128x256": (16, "flydsl_mxmoe_g1_a4w4_16x128x256_f16in_hpf_nt", "flydsl_moe2_layout_afp4_wfp4_bf16_t16x128x256_atomic_nt_sbm16"),
    "mxmoe_16_128x128": (16, "flydsl_mxmoe_g1_a4w4_16x128x256_f16in_hpf_nt", "flydsl_moe2_layout_afp4_wfp4_bf16_t16x128x128_atomic_nt_sbm16"),
    "mxmoe_16_256x256": (16, "flydsl_mxmoe_g1_a4w4_16x128x256_f16in_hpf_nt", "flydsl_moe2_layout_afp4_wfp4_bf16_t16x256x256_atomic_nt_sbm16"),
    "mxmoe_16_xcd2_128x256": (16, "flydsl_mxmoe_g1_a4w4_16x128x256_f16in_hpf_nt_xcd2", "flydsl_moe2_layout_afp4_wfp4_bf16_t16x128x256_atomic_nt_sbm16"),
    "mxmoe_16_xcd4_128x256": (16, "flydsl_mxmoe_g1_a4w4_16x128x256_f16in_hpf_nt_xcd4", "flydsl_moe2_layout_afp4_wfp4_bf16_t16x128x256_atomic_nt_sbm16"),
    "mxmoe_16_f16_128x256": (16, "flydsl_mxmoe_g1_a4w4_16x128x256_f16in_nt", "flydsl_moe2_layout_afp4_wfp4_bf16_t16x128x256_atomic_nt_sbm16"),
    "mxmoe_16_256x128": (16, "flydsl_mxmoe_g1_a4w4_16x256x256_f16in_hpf_nt", "flydsl_moe2_layout_afp4_wfp4_bf16_t16x256x128_atomic_nt_sbm16"),
    "moe1_32x32_ck": (32, "flydsl_moe1_afp4_wfp4_bf16_t32x32x256_w4_fp4", "moe_ck2stages_gemm2_64x32x32x128_1x1_MulABScaleExpertWeightShuffled_v1_Nswizzle0_Quant3_MulRoutedWeight1_FP4X2_FP4X2_B16"),
    "moe1_32x64_ck": (32, "flydsl_moe1_afp4_wfp4_bf16_t32x64x256_w3_bnt0_fp4", "moe_ck2stages_gemm2_64x32x32x128_1x1_MulABScaleExpertWeightShuffled_v1_Nswizzle0_Quant3_MulRoutedWeight1_FP4X2_FP4X2_B16"),
    "moe1_32x64_fly": (32, "flydsl_moe1_afp4_wfp4_bf16_t32x64x256_w4", "flydsl_moe2_layout_afp4_wfp4_bf16_t32x256x256_atomic_nt_sbm32"),
    "moe1_32x128_fly": (32, "flydsl_moe1_afp4_wfp4_bf16_t32x128x256_w2", "flydsl_moe2_layout_afp4_wfp4_bf16_t32x128x256_atomic_persist_nt_sbm32"),
    "moe1_128x128_fly": (128, "flydsl_moe1_afp4_wfp4_bf16_t128x128x256_w2_bnt0", "flydsl_moe2_layout_afp4_wfp4_bf16_t128x128x256_atomic"),
}

TOKS = [1, 2, 4, 8, 16, 32, 64, 128]
hdr = "cu_num,token,model_dim,inter_dim,expert,topk,act_type,dtype,q_dtype_a,q_dtype_w,q_type,use_g1u1,doweight_stage1,block_m,ksplit,us1,kernelName1,err1,us2,kernelName2,err2,us,run_1stage,gfx,xbf16,flat,nt,comm_fused_configs,tflops,bw,_tag"

WORKER = r"""
import os, sys, json, torch
from aiter import ActivationType, QuantType, dtypes
from aiter.fused_moe import fused_moe
from aiter.ops.shuffle import shuffle_weight

toks = json.loads(sys.argv[1])
E, M_dim, N_dim, topk = 256, 2048, 512, 8
device = "cuda"
torch.manual_seed(0)
w1_s = shuffle_weight(torch.randint(0,255,(E,2*N_dim,M_dim//2),dtype=torch.uint8,device=device).view(dtypes.fp4x2), layout=(16,16))
w2_s = shuffle_weight(torch.randint(0,255,(E,M_dim,N_dim//2),dtype=torch.uint8,device=device).view(dtypes.fp4x2), layout=(16,16))
w1_sc = torch.full((E,2*N_dim,M_dim//32),127,dtype=torch.uint8,device=device).view(dtypes.fp8_e8m0)
w2_sc = torch.full((E,M_dim,N_dim//32),127,dtype=torch.uint8,device=device).view(dtypes.fp8_e8m0)

res = {}
for tok in toks:
    try:
        x = torch.randn((tok, M_dim), dtype=torch.bfloat16, device=device)
        tw, tid = torch.topk(torch.randn((tok, E), dtype=torch.float32, device=device), topk, dim=-1)
        tw = torch.softmax(tw, dim=-1).to(torch.float32)
        tid = tid.to(torch.int32)
        def fn():
            return fused_moe(x, w1_s, w2_s, tw, tid, expert_mask=None, activation=ActivationType.Silu,
                             quant_type=QuantType.per_1x32, doweight_stage1=False,
                             w1_scale=w1_sc, w2_scale=w2_sc, a1_scale=None, a2_scale=None,
                             hidden_pad=0, intermediate_pad=0)
        for _ in range(10):
            fn()
        torch.cuda.synchronize()
        g = torch.cuda.CUDAGraph()
        with torch.cuda.graph(g):
            o = fn()
        for _ in range(10):
            g.replay()
        torch.cuda.synchronize()
        reps = 100
        e0 = torch.cuda.Event(enable_timing=True); e1 = torch.cuda.Event(enable_timing=True)
        e0.record()
        for _ in range(reps):
            g.replay()
        e1.record()
        torch.cuda.synchronize()
        res[str(tok)] = round(e0.elapsed_time(e1) * 1000.0 / reps, 2)
    except Exception as e:
        res[str(tok)] = f"ERR:{str(e)[:60]}"
print("RESULT_JSON:" + json.dumps(res), flush=True)
"""

Path("/tmp/fmoe_cg_worker.py").write_text(WORKER)
all_res = {}
for name, spec in CANDIDATES.items():
    env = os.environ.copy()
    if spec is not None:
        bm, kn1, kn2 = spec
        rows = [hdr]
        for t in TOKS:
            rows.append(f"128,{t},2048,512,256,8,ActivationType.Silu,torch.bfloat16,torch.float4_e2m1fn_x2,torch.float4_e2m1fn_x2,QuantType.per_1x32,1,0,{bm},0,0,{kn1},,0,{kn2},,0,0,gfx950,0,0,0,0,0,0,")
        csv_p = f"/tmp/fmoe_cand_{name}.csv"
        Path(csv_p).write_text("\n".join(rows) + "\n")
        env["AITER_CONFIG_FMOE"] = csv_p
    p = subprocess.run([sys.executable, "/tmp/fmoe_cg_worker.py", json.dumps(TOKS)], env=env, capture_output=True, text=True, timeout=90)
    line = [l for l in p.stdout.splitlines() if l.startswith("RESULT_JSON:")]
    if line:
        d = json.loads(line[-1].split("RESULT_JSON:", 1)[1])
        all_res[name] = d
        row_s = "  ".join(f"{t}:{d.get(str(t))}" for t in TOKS)
        print(f"{name:22s} | {row_s}", flush=True)
    else:
        print(f"{name:22s} | FAILED rc={p.returncode} stderr={p.stderr[-180:]!r}", flush=True)

# Pick fastest per token and print winning CSV!
print("\n=== WINNERS (CUDA GRAPH GPU us/layer) ===")
win_rows = [hdr]
for t in TOKS:
    best = None
    for name, d in all_res.items():
        v = d.get(str(t))
        if isinstance(v, (int, float)) and (best is None or v < best[0]):
            best = (v, name)
    if best:
        base_v = all_res.get("untuned", {}).get(str(t))
        sp = f" ({base_v/best[0]:.2f}x vs untuned {base_v}us)" if isinstance(base_v, (int,float)) else ""
        print(f"  tok={t:>3d}: {best[0]:6.2f} us/layer ({best[0]*40/1000:5.2f} ms/40L) -> {best[1]}{sp}")
        spec = CANDIDATES[best[1]]
        if spec is not None:
            bm, kn1, kn2 = spec
            win_rows.append(f"128,{t},2048,512,256,8,ActivationType.Silu,torch.bfloat16,torch.float4_e2m1fn_x2,torch.float4_e2m1fn_x2,QuantType.per_1x32,1,0,{bm},0,0,{kn1},,0,{kn2},,0,0,gfx950,0,0,0,0,0,0,")
Path("/tmp/fmoe_mi350p_128_winners.csv").write_text("\n".join(win_rows) + "\n")
print("Saved /tmp/fmoe_mi350p_128_winners.csv")
