import os, sys, json, subprocess, torch
from pathlib import Path

hdr = "cu_num,token,model_dim,inter_dim,expert,topk,act_type,dtype,q_dtype_a,q_dtype_w,q_type,use_g1u1,doweight_stage1,block_m,ksplit,us1,kernelName1,err1,us2,kernelName2,err2,us,run_1stage,gfx,xbf16,flat,nt,comm_fused_configs,tflops,bw,_tag"

# First check accuracy of previous winners already on disk
b = torch.load("/tmp/acc_base.pt")
w0 = torch.load("/tmp/acc_win.pt")
print("=== ACCURACY: mxmoe_16 sorted winners vs untuned ===")
for tok in (1, 2, 4, 8, 16, 64):
    cos = torch.nn.functional.cosine_similarity(b[tok].flatten(), w0[tok].flatten(), dim=0).item()
    rel = (b[tok] - w0[tok]).norm().item() / (b[tok].norm().item() + 1e-8)
    print(f"  tok={tok:>2d}: cos={cos:.6f} rel_l2={rel:.6f}")

# Check unsorted candidates (accuracy + CUDA-graph speed for tok 1..128)
CANDS = {
    "unsorted_128x128_nt": ("flydsl_mxmoe_g1_a4w4_16x128x256_f16in_hpf_nt_unsorted", "flydsl_moe2_layout_afp4_wfp4_bf16_t16x128x128_atomic_nt_sbm16"),
    "unsorted_128x128":    ("flydsl_mxmoe_g1_a4w4_16x128x256_f16in_hpf_nt_unsorted", "flydsl_moe2_layout_afp4_wfp4_bf16_t16x128x128_atomic_sbm16"),
    "unsorted_256x128_nt": ("flydsl_mxmoe_g1_a4w4_16x128x256_f16in_hpf_nt_unsorted", "flydsl_moe2_layout_afp4_wfp4_bf16_t16x256x128_atomic_nt_sbm16"),
    "xcd4_unsorted_128x128": ("flydsl_mxmoe_g1_a4w4_16x128x256_f16in_hpf_nt_xcd4_unsorted", "flydsl_moe2_layout_afp4_wfp4_bf16_t16x128x128_atomic_sbm16"),
}

TOKS = [1, 2, 4, 8, 16, 32, 64, 128]
print("\n=== UNSORTED CANDIDATES (ACCURACY + CUDA GRAPH us/layer) ===")
best_per_tok = {}
for name, (kn1, kn2) in CANDS.items():
    rows = [hdr] + [f"128,{t},2048,512,256,8,ActivationType.Silu,torch.bfloat16,torch.float4_e2m1fn_x2,torch.float4_e2m1fn_x2,QuantType.per_1x32,1,0,16,0,0,{kn1},,0,{kn2},,0,0,gfx950,0,0,0,0,0,0," for t in TOKS]
    cp = f"/tmp/fmoe_acc_{name}.csv"
    Path(cp).write_text("\n".join(rows) + "\n")
    env = os.environ.copy(); env["AITER_CONFIG_FMOE"] = cp
    # Accuracy
    p_acc = subprocess.run([sys.executable, "/tmp/acc_worker.py", f"/tmp/acc_{name}.pt"], env=env, capture_output=True, text=True, timeout=60)
    if p_acc.returncode != 0:
        print(f"  {name:24s} | ACC FAIL rc={p_acc.returncode}", flush=True)
        continue
    w = torch.load(f"/tmp/acc_{name}.pt")
    min_cos = min(torch.nn.functional.cosine_similarity(b[t].flatten(), w[t].flatten(), dim=0).item() for t in (1,2,4,8,16,64))
    # Speed
    p_sp = subprocess.run([sys.executable, "/tmp/fmoe_cg_worker.py", json.dumps(TOKS)], env=env, capture_output=True, text=True, timeout=60)
    line = [l for l in p_sp.stdout.splitlines() if l.startswith("RESULT_JSON:")]
    if not line:
        print(f"  {name:24s} | SPEED FAIL", flush=True)
        continue
    d = json.loads(line[-1].split("RESULT_JSON:", 1)[1])
    s = "  ".join(f"{t}:{d.get(str(t))}" for t in TOKS)
    print(f"  {name:24s} | min_cos={min_cos:.6f} | {s}", flush=True)
    if min_cos >= 0.999:
        for t in TOKS:
            v = d.get(str(t))
            if isinstance(v, (int, float)) and (t not in best_per_tok or v < best_per_tok[t][0]):
                best_per_tok[t] = (v, name, kn1, kn2)

# Save permanent winning CSV (also duplicate winners from sorted sweep if faster at higher tokens)
if best_per_tok:
    print("\n=== SAVING PERMANENT MI350P MXFP4 MoE CSV ===")
    rows = [hdr]
    for t in TOKS:
        if t in best_per_tok:
            v, nm, kn1, kn2 = best_per_tok[t]
            print(f"  tok={t:>3d}: {v:6.2f} us/layer ({v*40/1000:5.2f} ms/40L) -> {nm}")
            rows.append(f"128,{t},2048,512,256,8,ActivationType.Silu,torch.bfloat16,torch.float4_e2m1fn_x2,torch.float4_e2m1fn_x2,QuantType.per_1x32,1,0,16,0,0,{kn1},,0,{kn2},,0,0,gfx950,0,0,0,0,0,0,")
    # Also add sorted winners for larger prefill buckets (256..4096)
    for t in (256, 512, 1024, 2048, 4096):
        rows.append(f"128,{t},2048,512,256,8,ActivationType.Silu,torch.bfloat16,torch.float4_e2m1fn_x2,torch.float4_e2m1fn_x2,QuantType.per_1x32,1,0,16,0,0,flydsl_mxmoe_g1_a4w4_16x128x256_f16in_hpf_nt_xcd2,,0,flydsl_moe2_layout_afp4_wfp4_bf16_t16x128x256_atomic_nt_sbm16,,0,0,gfx950,0,0,0,0,0,0,")
    out_csv = Path("/staging/aiter_configs/fmoe_mi350p_128.csv")
    out_csv.write_text("\n".join(rows) + "\n")
    print(f"Wrote {out_csv} ({len(rows)-1} rows)")

# 2. Check Stage 0 BF16 GEMMs: check how tuned_gemm compares torch vs skinny vs asm vs hipblaslt!
print("\n=== STAGE 0 BF16 GEMM BACKEND CHECK (M=1, 2, 4) ===")
import aiter
from aiter.tuned_gemm import tgemm
import inspect
print("tgemm solutions available:", [a for a in dir(tgemm) if "mm" in a or "sol" in a or "tune" in a or "asm" in a or "skinny" in a])
