import os, sys, json, subprocess, torch
from pathlib import Path

# 1. Verify numerical equivalence of mxmoe_16_128x256 vs untuned
hdr = "cu_num,token,model_dim,inter_dim,expert,topk,act_type,dtype,q_dtype_a,q_dtype_w,q_type,use_g1u1,doweight_stage1,block_m,ksplit,us1,kernelName1,err1,us2,kernelName2,err2,us,run_1stage,gfx,xbf16,flat,nt,comm_fused_configs,tflops,bw,_tag"

ACC_WORKER = r"""
import os, sys, torch
from aiter import ActivationType, QuantType, dtypes
from aiter.fused_moe import fused_moe
from aiter.ops.shuffle import shuffle_weight

out_p = sys.argv[1]
E, M_dim, N_dim, topk = 256, 2048, 512, 8
device = "cuda"
torch.manual_seed(42)
w1_s = shuffle_weight(torch.randint(0,255,(E,2*N_dim,M_dim//2),dtype=torch.uint8,device=device).view(dtypes.fp4x2), layout=(16,16))
w2_s = shuffle_weight(torch.randint(0,255,(E,M_dim,N_dim//2),dtype=torch.uint8,device=device).view(dtypes.fp4x2), layout=(16,16))
w1_sc = torch.full((E,2*N_dim,M_dim//32),126,dtype=torch.uint8,device=device).view(dtypes.fp8_e8m0)
w2_sc = torch.full((E,M_dim,N_dim//32),126,dtype=torch.uint8,device=device).view(dtypes.fp8_e8m0)
res = {}
for tok in (1, 2, 4, 8, 16, 64):
    x = torch.randn((tok, M_dim), dtype=torch.bfloat16, device=device) * 0.5
    tw, tid = torch.topk(torch.randn((tok, E), dtype=torch.float32, device=device), topk, dim=-1)
    tw = torch.softmax(tw, dim=-1).to(torch.float32)
    tid = tid.to(torch.int32)
    o = fused_moe(x, w1_s, w2_s, tw, tid, expert_mask=None, activation=ActivationType.Silu,
                  quant_type=QuantType.per_1x32, doweight_stage1=False,
                  w1_scale=w1_sc, w2_scale=w2_sc, a1_scale=None, a2_scale=None,
                  hidden_pad=0, intermediate_pad=0)
    res[tok] = o.float().cpu()
torch.save(res, out_p)
"""
Path("/tmp/acc_worker.py").write_text(ACC_WORKER)
subprocess.run([sys.executable, "/tmp/acc_worker.py", "/tmp/acc_base.pt"], check=True)
env = os.environ.copy(); env["AITER_CONFIG_FMOE"] = "/tmp/fmoe_mi350p_128_winners.csv"
subprocess.run([sys.executable, "/tmp/acc_worker.py", "/tmp/acc_win.pt"], env=env, check=True)
b = torch.load("/tmp/acc_base.pt"); w = torch.load("/tmp/acc_win.pt")
print("=== MXFP4 MoE NUMERICAL ACCURACY (winners vs untuned) ===")
for tok in b:
    cos = torch.nn.functional.cosine_similarity(b[tok].flatten(), w[tok].flatten(), dim=0).item()
    mx = (b[tok] - w[tok]).abs().max().item()
    rel = (b[tok] - w[tok]).norm().item() / (b[tok].norm().item() + 1e-8)
    print(f"  tok={tok:>2d}: cos={cos:.6f}  rel_l2={rel:.6f}  max_abs={mx:.6f}")

# 2. Check extra ultra-fast Stage 0 candidates (unsorted, swiglu, persist, and prefill 256..4096)
EXTRA = {
    "mxmoe_16_unsorted_128x128": (16, "flydsl_mxmoe_g1_a4w4_16x128x256_f16in_hpf_nt_unsorted", "flydsl_moe2_layout_afp4_wfp4_bf16_t16x128x128_atomic_nt_sbm16"),
    "mxmoe_16_unsorted_256x128": (16, "flydsl_mxmoe_g1_a4w4_16x128x256_f16in_hpf_nt_unsorted", "flydsl_moe2_layout_afp4_wfp4_bf16_t16x256x128_atomic_nt_sbm16"),
    "mxmoe_16_xcd4_persist": (16, "flydsl_mxmoe_g1_a4w4_16x128x256_f16in_hpf_nt_xcd4", "flydsl_moe2_layout_afp4_wfp4_bf16_t16x128x256_atomic_persist_sbm16"),
    "mxmoe_16_swiglu_128x128": (16, "flydsl_mxmoe_g1_a4w4_16x128x256_f16in_hpf_nt_swiglu", "flydsl_moe2_layout_afp4_wfp4_bf16_t16x128x128_atomic_sbm16"),
    "mxmoe_16_swiglu_xcd4_p": (16, "flydsl_mxmoe_g1_a4w4_16x128x256_f16in_hpf_nt_swiglu_xcd4", "flydsl_moe2_layout_afp4_wfp4_bf16_t16x128x128_atomic_persist_sbm16"),
    "flat_16x32": (16, "_ZN5aiter49fmoe_bf16_pertokenMXfp4_g1u1_flat_novs_silu_16x32E", ""),
    "flat_16x128": (16, "_ZN5aiter50fmoe_bf16_pertokenMXfp4_g1u1_flat_novs_silu_16x128E", ""),
}
print("\n=== EXTRA CANDIDATE SWEEP (tok 1, 2, 4, 8) ===")
for name, (bm, kn1, kn2) in EXTRA.items():
    rows = [hdr]
    for t in (1, 2, 4, 8):
        rows.append(f"128,{t},2048,512,256,8,ActivationType.Silu,torch.bfloat16,torch.float4_e2m1fn_x2,torch.float4_e2m1fn_x2,QuantType.per_1x32,1,0,{bm},0,0,{kn1},,0,{kn2},,0,0,gfx950,0,0,0,0,0,0,")
    cp = f"/tmp/fmoe_extra_{name}.csv"
    Path(cp).write_text("\n".join(rows) + "\n")
    e2 = os.environ.copy(); e2["AITER_CONFIG_FMOE"] = cp
    p = subprocess.run([sys.executable, "/tmp/fmoe_cg_worker.py", json.dumps([1,2,4,8])], env=e2, capture_output=True, text=True, timeout=60)
    line = [l for l in p.stdout.splitlines() if l.startswith("RESULT_JSON:")]
    if line:
        print(f"  {name:26s} | {line[-1].split('RESULT_JSON:',1)[1]}", flush=True)
    else:
        print(f"  {name:26s} | FAIL rc={p.returncode}", flush=True)

# 3. Profile Stage 0 BF16 dense GEMMs at decode M=1, 2, 4 (all 40 layers + lm_head!)
print("\n=== STAGE 0 BF16 DENSE GEMMs (M=1, 2, 4) — GPU us ===")
SHAPES = [
    ("qkv_gdn", 12288, 2048, 30),
    ("gdn_z",   9216,  2048, 30),  # approx
    ("gdn_out", 2048,  4096, 30),
    ("attn_qkv", 1024, 2048, 10),
    ("attn_o",   2048, 4096, 10),
    ("shared_gu", 1024, 2048, 40),
    ("shared_d",  2048, 512,  40),
    ("router",    256,  2048, 40),
    ("lm_head",   252288, 2048, 1),
]
import aiter
from aiter.tuned_gemm import tgemm
for M in (1, 2, 4):
    tot_us = 0.0
    parts = []
    for nm, N, K, cnt in SHAPES:
        A = torch.randn((M, K), dtype=torch.bfloat16, device="cuda")
        B = torch.randn((N, K), dtype=torch.bfloat16, device="cuda")
        for _ in range(10):
            _ = tgemm.mm(A, B)
        torch.cuda.synchronize()
        g = torch.cuda.CUDAGraph()
        with torch.cuda.graph(g):
            _ = tgemm.mm(A, B)
        for _ in range(5): g.replay()
        torch.cuda.synchronize()
        e0 = torch.cuda.Event(enable_timing=True); e1 = torch.cuda.Event(enable_timing=True)
        e0.record()
        for _ in range(80): g.replay()
        e1.record()
        torch.cuda.synchronize()
        us = e0.elapsed_time(e1) * 1000.0 / 80.0
        tot_us += us * cnt
        parts.append(f"{nm}:{us:.1f}us(x{cnt}={us*cnt/1000:.2f}ms)")
    print(f"  M={M}: TOTAL={tot_us/1000:.2f} ms | " + "  ".join(parts[:5]))
    print(f"       " + "  ".join(parts[5:]))
