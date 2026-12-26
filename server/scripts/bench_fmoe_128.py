import os, sys, torch
from pathlib import Path
import aiter
from aiter import ActivationType, QuantType, dtypes
from aiter.fused_moe import fused_moe
from aiter.ops.shuffle import shuffle_weight

print("GPU:", torch.cuda.get_device_name(0), flush=True)
E, M_dim, N_dim, topk = 256, 2048, 512, 8
device = "cuda"

torch.manual_seed(0)
w1_u8 = torch.randint(0, 255, (E, 2 * N_dim, M_dim // 2), dtype=torch.uint8, device=device)
w2_u8 = torch.randint(0, 255, (E, M_dim, N_dim // 2), dtype=torch.uint8, device=device)
w1 = w1_u8.view(dtypes.fp4x2)
w2 = w2_u8.view(dtypes.fp4x2)
w1_s = shuffle_weight(w1, layout=(16, 16))
w2_s = shuffle_weight(w2, layout=(16, 16))
w1_scale = torch.full((E, 2 * N_dim, M_dim // 32), 127, dtype=torch.uint8, device=device).view(dtypes.fp8_e8m0)
w2_scale = torch.full((E, M_dim, N_dim // 32), 127, dtype=torch.uint8, device=device).view(dtypes.fp8_e8m0)

mode = sys.argv[1] if len(sys.argv) > 1 else "baseline"
print(f"MODE={mode} AITER_CONFIG_FMOE={os.environ.get('AITER_CONFIG_FMOE')}", flush=True)

def bench_tokens(tok, reps=80, warmup=20):
    x = torch.randn((tok, M_dim), dtype=torch.bfloat16, device=device)
    logits = torch.randn((tok, E), dtype=torch.float32, device=device)
    tw, tid = torch.topk(logits, topk, dim=-1)
    tw = torch.softmax(tw, dim=-1).to(torch.float32)
    tid = tid.to(torch.int32)
    for _ in range(warmup):
        out = fused_moe(
            x, w1_s, w2_s, tw, tid,
            expert_mask=None, activation=ActivationType.Silu,
            quant_type=QuantType.per_1x32, doweight_stage1=False,
            w1_scale=w1_scale, w2_scale=w2_scale,
            a1_scale=None, a2_scale=None,
            hidden_pad=0, intermediate_pad=0,
        )
    torch.cuda.synchronize()
    ev0 = torch.cuda.Event(enable_timing=True)
    ev1 = torch.cuda.Event(enable_timing=True)
    ev0.record()
    for _ in range(reps):
        out = fused_moe(
            x, w1_s, w2_s, tw, tid,
            expert_mask=None, activation=ActivationType.Silu,
            quant_type=QuantType.per_1x32, doweight_stage1=False,
            w1_scale=w1_scale, w2_scale=w2_scale,
            a1_scale=None, a2_scale=None,
            hidden_pad=0, intermediate_pad=0,
        )
    ev1.record()
    torch.cuda.synchronize()
    return ev0.elapsed_time(ev1) * 1000.0 / reps, out

results = {}
for tok in (1, 2, 4, 8, 16, 32, 64, 128, 256):
    us, out = bench_tokens(tok, reps=80 if tok <= 32 else 40)
    results[tok] = us
    print(f"  tok={tok:>3d}: {us:7.2f} us/layer  ({us*40/1000:5.2f} ms for 40L)", flush=True)
torch.save({"results": results, "out_tok1": out[:1].cpu()}, f"/tmp/fmoe_{mode}.pt")
