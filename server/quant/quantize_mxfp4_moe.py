#!/usr/bin/env python3
"""Stage-ready AMD Quark (0.12.post1+) selective MXFP4 MoE quantizer for
fishaudio/realtime1-mini-thinker (FishOmniModel, packed qwen3_5_moe layout).

Quantizes ONLY the 40 main-backbone routed MoE experts:
  model.language_model.layers.{0..39}.mlp.experts.gate_up_proj  [256, 1024, 2048]
  model.language_model.layers.{0..39}.mlp.experts.down_proj     [256, 2048, 512]

Keeps in BF16:
  - audio_encoder.*           (32-layer causal streaming audio encoder)
  - mtp.*                     (MTP speculative decoding head + unpacked experts)
  - *mlp.gate / *shared_expert_gate*
  - *.shared_expert.*
  - *.linear_attn.*           (30 Gated DeltaNet layers)
  - *.self_attn.*             (10 full-attention layers)
  - model.language_model.embed_tokens* / model.language_model.norm* / lm_head

NOTE: If you plan to run Apostate weight editing on the Thinker, ALWAYS run
Apostate on the BF16 checkpoint FIRST, verify quality/audio behavior, and
only then pass the edited BF16 directory to --model here.
"""

import argparse
import fnmatch
import json
import os
import sys

DEFAULT_MODEL = os.path.expanduser("~/realtime1-staging/models/realtime1-mini-thinker")
DEFAULT_OUT = os.path.expanduser("~/realtime1-staging/models/realtime1-mini-thinker-mxfp4-moe")

EXCLUDE_PATTERNS = [
    "lm_head",
    "lm_head.*",
    "audio_encoder.*",
    "mtp.*",
    "*mlp.gate",
    "*mlp.gate.*",
    "*mlp.gate.linear",
    "*shared_expert_gate*",
    "*.linear_attn.*",
    "*.self_attn.*",
    "*.shared_expert.*",
    "model.language_model.embed_tokens*",
    "model.language_model.norm*",
    "*.input_layernorm*",
    "*.post_attention_layernorm*",
]

SCHEMES = {
    # Native CDNA4 (gfx950) OCP MXFP4 weights + dynamic MXFP4 activations (W4A4)
    "mxfp4": "MXFP4Scheme",
    # OCP MXFP4 weights only, BF16 activations (W4A16) - safest quality
    "mxfp4_weight_only": "MXFP4WeightOnlyScheme",
    # OCP MXFP4 weights + FP8 activations (requires calibration/static scale)
    "mxfp4_fp8": "MXFP4_FP8Scheme",
}


def should_exclude(tensor_name: str) -> bool:
    return any(fnmatch.fnmatch(tensor_name, pat) for pat in EXCLUDE_PATTERNS)


def dry_run_audit(model_dir: str) -> None:
    idx_path = os.path.join(model_dir, "model.safetensors.index.json")
    if not os.path.exists(idx_path):
        sys.exit(f"Missing index file: {idx_path}")
    idx = json.load(open(idx_path))
    wm = idx["weight_map"]
    quant_tensors = []
    keep_tensors = []
    for k in sorted(wm):
        if should_exclude(k):
            keep_tensors.append(k)
        elif k.endswith(".weight") or "mlp.experts." in k:
            quant_tensors.append(k)
        else:
            keep_tensors.append(k)

    print(f"Model dir: {model_dir}")
    print(f"Total tensors in index: {len(wm)}")
    print(f"Will MXFP4-quantize: {len(quant_tensors)} tensors")
    for k in quant_tensors[:10]:
        print(f"  [QUANT] {k}")
    if len(quant_tensors) > 10:
        print(f"  ... ({len(quant_tensors) - 10} more)")
    print(f"Will keep BF16:      {len(keep_tensors)} tensors")
    non_expert_q = [k for k in quant_tensors if ".mlp.experts." not in k]
    if non_expert_q:
        print("WARNING: Unexpected non-expert tensors matched for quantization:")
        for k in non_expert_q:
            print(f"  [CHECK] {k}")
    else:
        print("OK: ONLY model.language_model.layers.*.mlp.experts.{gate_up_proj,down_proj} will be quantized.")


def run_quantize(args: argparse.Namespace) -> None:
    # Deferred imports so --dry-run works without a GPU present.
    from quark.torch.quantization.config.config import QConfig
    import quark.torch.quantization.config.template as qt
    from quark.torch.quantization.file2file_quantization import quantize_model_per_safetensor
    from quark.torch.quantization.weight_convert import SplitFusedExperts, WeightConverter

    scheme_cls = getattr(qt, SCHEMES[args.scheme])
    layer_cfg = scheme_cls().config

    quant_config = QConfig(
        global_quant_config=layer_cfg,
        exclude=EXCLUDE_PATTERNS,
    )

    weight_converters = None
    if args.unfuse_experts:
        weight_converters = [
            WeightConverter(
                "gate_up_proj",
                ["gate_proj.weight", "up_proj.weight"],
                operations=[SplitFusedExperts(split_axis=0)],
            ),
            WeightConverter(
                "down_proj",
                ["down_proj.weight"],
                operations=[SplitFusedExperts(split_axis=0)],
            ),
        ]

    print(f"Starting Quark file-to-file quantization:")
    print(f"  model:          {args.model}")
    print(f"  save_path:      {args.out}")
    print(f"  scheme:         {args.scheme} ({SCHEMES[args.scheme]})")
    print(f"  device:         {args.device}")
    print(f"  unfuse_experts: {args.unfuse_experts}")
    quantize_model_per_safetensor(
        pretrained_model_path=args.model,
        quant_config=quant_config,
        save_path=args.out,
        keep_excluded_layers_as_original_model_state=False,
        weight_converters=weight_converters,
        device=args.device,
    )
    print(f"Done! Saved quantized checkpoint to {args.out}")


def main() -> None:
    p = argparse.ArgumentParser(description="Selective MXFP4 MoE quantizer for FishAudio Realtime1-Mini-Thinker")
    p.add_argument("--model", default=DEFAULT_MODEL)
    p.add_argument("--out", default=DEFAULT_OUT)
    p.add_argument("--scheme", choices=sorted(SCHEMES.keys()), default="mxfp4")
    p.add_argument("--device", default="cuda:0")
    p.add_argument(
        "--unfuse-experts",
        action="store_true",
        default=True,
        help="Split fused [256, ...] experts into per-expert tensors (Quark qwen3_5_moe f2f layout). Enabled by default.",
    )
    p.add_argument("--no-unfuse-experts", dest="unfuse_experts", action="store_false")
    p.add_argument("--dry-run", action="store_true", help="Audit tensor matches without importing GPU libraries.")
    args = p.parse_args()

    if args.dry_run:
        dry_run_audit(args.model)
    else:
        run_quantize(args)


if __name__ == "__main__":
    main()
