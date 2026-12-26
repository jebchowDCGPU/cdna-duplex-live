import os, sys, time, json

def main():
    label = sys.argv[1]
    mtp_k = int(sys.argv[2])
    use_tuned = sys.argv[3] == "1"

    os.environ["VLLM_ENABLE_V1_MULTIPROCESSING"] = "0"
    if use_tuned:
        os.environ["AITER_CONFIG_FMOE"] = "/staging/aiter_configs/fmoe_mi350p_128.csv"
        os.environ["AITER_CONFIG_GEMM_BF16"] = "/staging/aiter_configs/bf16_tuned_gemm_mi350p_128.csv"
        os.environ["VLLM_SKINNY_GEMM_MAX_WEIGHT_BYTES"] = "2147483648"

    from vllm import LLM, SamplingParams
    import torch

    kw = dict(
        model="/staging/models/realtime1-mini-thinker-mxfp4-moe",
        dtype="bfloat16",
        trust_remote_code=False,
        max_model_len=8192,
        max_num_seqs=4,
        gpu_memory_utilization=0.40,
        enable_prefix_caching=False,
        mamba_ssm_cache_dtype="bfloat16",
        compilation_config={"cudagraph_mode": "FULL_AND_PIECEWISE"},
        disable_log_stats=False,
    )
    if mtp_k > 0:
        kw["speculative_config"] = {"method": "mtp", "num_speculative_tokens": mtp_k}

    t_init = time.monotonic()
    llm = LLM(**kw)
    init_s = time.monotonic() - t_init

    prompts = [
        "<|im_start|>system\nYou are a concise, helpful voice assistant.<|im_end|>\n<|im_start|>user\nExplain in two short sentences why the sky is blue.<|im_end|>\n<|im_start|>assistant\n<think>\n",
        "<|im_start|>system\nYou are a concise, helpful voice assistant.<|im_end|>\n<|im_start|>user\nGive me three quick tips for staying focused while coding.<|im_end|>\n<|im_start|>assistant\n<think>\n",
        "<|im_start|>system\nYou are a concise, helpful voice assistant.<|im_end|>\n<|im_start|>user\nWhat is the difference between latency and throughput in serving an LLM?<|im_end|>\n<|im_start|>assistant\n<think>\n",
    ]
    # Greedy decoding (exact target equivalence across MTP 0/1/3 and tuned/untuned!)
    sp = SamplingParams(temperature=0.0, max_tokens=192, ignore_eos=True)

    # Warmup
    _ = llm.generate([prompts[0]], SamplingParams(temperature=0.0, max_tokens=32, ignore_eos=True), use_tqdm=False)

    times = []
    toks = []
    sample_txt = ""
    for i, pr in enumerate(prompts):
        torch.cuda.synchronize()
        t0 = time.monotonic()
        outs = llm.generate([pr], sp, use_tqdm=False)
        torch.cuda.synchronize()
        dt = time.monotonic() - t0
        nt = len(outs[0].outputs[0].token_ids)
        times.append(dt)
        toks.append(nt)
        if i == 0:
            sample_txt = outs[0].outputs[0].text[:160]

    # Try to capture spec-decode metrics if available
    spec_info = {}
    try:
        for m in llm.get_metrics():
            if "spec_decode" in m.name:
                spec_info[m.name] = getattr(m, "value", getattr(m, "sum", None))
    except Exception:
        pass

    tot_tok = sum(toks)
    tot_t = sum(times)
    res = {
        "label": label,
        "mtp_k": mtp_k,
        "tuned": use_tuned,
        "init_s": round(init_s, 1),
        "tok_per_s": round(tot_tok / tot_t, 2),
        "ms_per_tok": round((tot_t * 1000.0) / tot_tok, 2),
        "runs_ms_tok": [round(t * 1000.0 / n, 2) for t, n in zip(times, toks)],
        "spec": spec_info,
        "sample_prefix": sample_txt,
    }
    print("BENCH_RESULT:" + json.dumps(res, ensure_ascii=False), flush=True)

if __name__ == "__main__":
    main()
