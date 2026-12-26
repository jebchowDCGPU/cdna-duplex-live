import os, sys, json, subprocess, torch
from pathlib import Path

hdr = "cu_num,token,model_dim,inter_dim,expert,topk,act_type,dtype,q_dtype_a,q_dtype_w,q_type,use_g1u1,doweight_stage1,block_m,ksplit,us1,kernelName1,err1,us2,kernelName2,err2,us,run_1stage,gfx,xbf16,flat,nt,comm_fused_configs,tflops,bw,_tag"

# 1. Check what BF16 MoE kernels exist in /tmp/aiter_configs/tuned_fmoe.csv for gfx950
lines = Path("/tmp/aiter_configs/tuned_fmoe.csv").read_text().splitlines()
bf16_kns = set()
for l in lines[1:]:
    p = l.split(",")
    if len(p) >= 24 and p[23] == "gfx950" and p[8] == "torch.bfloat16" and p[9] == "torch.bfloat16" and p[10] == "QuantType.No" and int(p[1]) <= 8:
        bf16_kns.add((p[13], p[16], p[19]))
print(f"Found {len(bf16_kns)} unique gfx950 BF16 MoE configs for tok<=8:")
for x in sorted(bf16_kns)[:15]:
    print(" ", x)

# 2. Check tok=3 MXFP4 MoE speed vs tok=4
WORKER_FP4 = r"""
import os, sys, json, torch
from aiter import ActivationType, QuantType, dtypes
from aiter.fused_moe import fused_moe
from aiter.ops.shuffle import shuffle_weight
E, M_dim, N_dim, topk = 256, 2048, 512, 8
device = "cuda"
torch.manual_seed(0)
w1_s = shuffle_weight(torch.randint(0,255,(E,2*N_dim,M_dim//2),dtype=torch.uint8,device=device).view(dtypes.fp4x2), layout=(16,16))
w2_s = shuffle_weight(torch.randint(0,255,(E,M_dim,N_dim//2),dtype=torch.uint8,device=device).view(dtypes.fp4x2), layout=(16,16))
w1_sc = torch.full((E,2*N_dim,M_dim//32),127,dtype=torch.uint8,device=device).view(dtypes.fp8_e8m0)
w2_sc = torch.full((E,M_dim,N_dim//32),127,dtype=torch.uint8,device=device).view(dtypes.fp8_e8m0)
res = {}
for tok in (1, 2, 3, 4):
    x = torch.randn((tok, M_dim), dtype=torch.bfloat16, device=device)
    tw, tid = torch.topk(torch.randn((tok, E), dtype=torch.float32, device=device), topk, dim=-1)
    tw = torch.softmax(tw, dim=-1).to(torch.float32); tid = tid.to(torch.int32)
    def fn():
        return fused_moe(x, w1_s, w2_s, tw, tid, expert_mask=None, activation=ActivationType.Silu,
                         quant_type=QuantType.per_1x32, doweight_stage1=False,
                         w1_scale=w1_sc, w2_scale=w2_sc, a1_scale=None, a2_scale=None,
                         hidden_pad=0, intermediate_pad=0)
    for _ in range(10): fn()
    torch.cuda.synchronize()
    g = torch.cuda.CUDAGraph()
    with torch.cuda.graph(g): fn()
    for _ in range(5): g.replay()
    torch.cuda.synchronize()
    e0 = torch.cuda.Event(enable_timing=True); e1 = torch.cuda.Event(enable_timing=True)
    e0.record()
    for _ in range(100): g.replay()
    e1.record(); torch.cuda.synchronize()
    res[str(tok)] = round(e0.elapsed_time(e1) * 1000.0 / 100, 2)
print("FP4_RES:" + json.dumps(res), flush=True)
"""
Path("/tmp/w_fp4_3.py").write_text(WORKER_FP4)
# Build temp CSV with tok=3 row too
fmoe_p = Path("/staging/aiter_configs/fmoe_mi350p_128.csv")
cur = fmoe_p.read_text().splitlines()
if not any(l.startswith("128,3,2048,512,") for l in cur):
    cur.append("128,3,2048,512,256,8,ActivationType.Silu,torch.bfloat16,torch.float4_e2m1fn_x2,torch.float4_e2m1fn_x2,QuantType.per_1x32,1,0,16,0,0,flydsl_mxmoe_g1_a4w4_16x128x256_f16in_hpf_nt_unsorted,,0,flydsl_moe2_layout_afp4_wfp4_bf16_t16x128x128_atomic_sbm16,,0,0,gfx950,0,0,0,0,0,0,")
    fmoe_p.write_text("\n".join(cur) + "\n")
env = os.environ.copy(); env["AITER_CONFIG_FMOE"] = str(fmoe_p)
p = subprocess.run([sys.executable, "/tmp/w_fp4_3.py"], env=env, capture_output=True, text=True, timeout=60)
print("MXFP4 tok 1..4:", [l for l in p.stdout.splitlines() if l.startswith("FP4_RES:")])

# 3. Benchmark BF16 MTP MoE layer (1x per draft step!) untuned vs top gfx950 candidates
WORKER_BF16 = r"""
import os, sys, json, torch
from aiter import ActivationType, QuantType
from aiter.fused_moe import fused_moe
from aiter.ops.shuffle import shuffle_weight
E, M_dim, N_dim, topk = 256, 2048, 512, 8
device = "cuda"
torch.manual_seed(0)
w1_s = shuffle_weight(torch.randn((E,2*N_dim,M_dim),dtype=torch.bfloat16,device=device) * 0.02, layout=(16,16))
w2_s = shuffle_weight(torch.randn((E,M_dim,N_dim),dtype=torch.bfloat16,device=device) * 0.02, layout=(16,16))
res = {}
for tok in (1, 2, 4):
    x = torch.randn((tok, M_dim), dtype=torch.bfloat16, device=device)
    tw, tid = torch.topk(torch.randn((tok, E), dtype=torch.float32, device=device), topk, dim=-1)
    tw = torch.softmax(tw, dim=-1).to(torch.float32); tid = tid.to(torch.int32)
    def fn():
        return fused_moe(x, w1_s, w2_s, tw, tid, expert_mask=None, activation=ActivationType.Silu,
                         quant_type=QuantType.No, doweight_stage1=False,
                         w1_scale=None, w2_scale=None, a1_scale=None, a2_scale=None,
                         hidden_pad=0, intermediate_pad=0)
    for _ in range(10): fn()
    torch.cuda.synchronize()
    g = torch.cuda.CUDAGraph()
    with torch.cuda.graph(g): fn()
    for _ in range(5): g.replay()
    torch.cuda.synchronize()
    e0 = torch.cuda.Event(enable_timing=True); e1 = torch.cuda.Event(enable_timing=True)
    e0.record()
    for _ in range(80): g.replay()
    e1.record(); torch.cuda.synchronize()
    res[str(tok)] = round(e0.elapsed_time(e1) * 1000.0 / 80, 2)
print("BF16_RES:" + json.dumps(res), flush=True)
"""
Path("/tmp/w_bf16_mtp.py").write_text(WORKER_BF16)
print("\n=== BF16 MTP DRAFT MoE (tok=1,2,4) ===")
pb = subprocess.run([sys.executable, "/tmp/w_bf16_mtp.py"], capture_output=True, text=True, timeout=60)
print(f"  {'untuned':30s} | {[l for l in pb.stdout.splitlines() if l.startswith('BF16_RES:')]}")
best_bf16 = {}
for idx, (bm, kn1, kn2) in enumerate(sorted(bf16_kns)[:10]):
    rows = [hdr] + [f"128,{t},2048,512,256,8,ActivationType.Silu,torch.bfloat16,torch.bfloat16,torch.bfloat16,QuantType.No,1,0,{bm},0,0,{kn1},,0,{kn2},,0,0,gfx950,0,0,0,0,0,0," for t in (1,2,4)]
    cp = f"/tmp/bf16_moe_c{idx}.csv"
    Path(cp).write_text("\n".join(rows) + "\n")
    e = os.environ.copy(); e["AITER_CONFIG_FMOE"] = cp
    pc = subprocess.run([sys.executable, "/tmp/w_bf16_mtp.py"], env=e, capture_output=True, text=True, timeout=60)
    ln = [l for l in pc.stdout.splitlines() if l.startswith("BF16_RES:")]
    if ln:
        d = json.loads(ln[-1].split("BF16_RES:", 1)[1])
        print(f"  cand{idx} bm={bm:>2s} | {d} | {kn1[:35]} / {kn2[:35]}")
        for t in (1, 2, 4):
            v = d.get(str(t))
            if isinstance(v, (int, float)) and (t not in best_bf16 or v < best_bf16[t][0]):
                best_bf16[t] = (v, bm, kn1, kn2)
    else:
        print(f"  cand{idx} bm={bm:>2s} | FAIL rc={pc.returncode}")
print("BEST BF16 MTP MoE:", {t: (v, bm, k1[:32], k2[:32]) for t, (v, bm, k1, k2) in best_bf16.items()})
