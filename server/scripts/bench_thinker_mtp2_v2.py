import os, sys, time, json

def main():
    os.environ["VLLM_ENABLE_V1_MULTIPROCESSING"] = "0"
    os.environ["AITER_CONFIG_FMOE"] = "/staging/aiter_configs/fmoe_mi350p_128.csv"
    os.environ["AITER_CONFIG_GEMM_BF16"] = "/staging/aiter_configs/bf16_tuned_gemm_mi350p_128.csv"
    os.environ["VLLM_SKINNY_GEMM_MAX_WEIGHT_BYTES"] = "2147483648"
    from vllm import LLM, SamplingParams
    import torch

    llm = LLM(
        model="/staging/models/realtime1-mini-thinker-mxfp4-moe",
        dtype="bfloat16",
        trust_remote_code=False,
        max_model_len=8192,
        max_num_seqs=4,
        gpu_memory_utilization=0.40,
        enable_prefix_caching=False,
        mamba_ssm_cache_dtype="bfloat16",
        speculative_config={"method": "mtp", "num_speculative_tokens": 2},
        compilation_config={
            "cudagraph_mode": "FULL_AND_PIECEWISE",
            "cudagraph_capture_sizes": [1, 2, 3, 4, 6, 8, 12, 16, 24, 32],
        },
        disable_log_stats=False,
    )
    prompts = [
        "<|im_start|>system\nYou are a concise, helpful voice assistant.<|im_end|>\n<|im_start|>user\nExplain in two short sentences why the sky is blue.<|im_end|>\n<|im_start|>assistant\n<think>\n",
        "<|im_start|>system\nYou are a concise, helpful voice assistant.<|im_end|>\n<|im_start|>user\nGive me three quick tips for staying focused while coding.<|im_end|>\n<|im_start|>assistant\n<think>\n",
        "<|im_start|>system\nYou are a concise, helpful voice assistant.<|im_end|>\n<|im_start|>user\nWhat is the difference between latency and throughput in serving an LLM?<|im_end|>\n<|im_start|>assistant\n<think>\n",
    ]
    sp = SamplingParams(temperature=0.0, max_tokens=192, ignore_eos=True)
    _ = llm.generate([prompts[0]], SamplingParams(temperature=0.0, max_tokens=32, ignore_eos=True), use_tqdm=False)
    times, toks = [], []
    for pr in prompts:
        torch.cuda.synchronize(); t0 = time.monotonic()
        outs = llm.generate([pr], sp, use_tqdm=False)
        torch.cuda.synchronize(); times.append(time.monotonic() - t0)
        toks.append(len(outs[0].outputs[0].token_ids))
    spec_info = {}
    try:
        for m in llm.get_metrics():
            if "spec_decode" in m.name:
                spec_info[m.name] = getattr(m, "value", getattr(m, "sum", None))
    except Exception:
        pass
    print("BENCH_RESULT:" + json.dumps({
        "label": "tuned_mtp2_v2",
        "tok_per_s": round(sum(toks) / sum(times), 2),
        "ms_per_tok": round(sum(times) * 1000.0 / sum(toks), 2),
        "runs_ms_tok": [round(t * 1000.0 / n, 2) for t, n in zip(times, toks)],
        "spec": spec_info,
    }), flush=True)

if __name__ == "__main__":
    main()
