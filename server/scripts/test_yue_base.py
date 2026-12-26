import os, time, numpy as np, soundfile as sf

def main():
    os.environ.update({
        "VLLM_OMNI_TARGET_DEVICE": "rocm",
        "VLLM_ROCM_USE_AITER": "1",
        "HIP_FORCE_DEV_KERNARG": "1",
        "HSA_NO_SCRATCH_RECLAIM": "1",
        "PYTORCH_CUDA_ALLOC_CONF": "expandable_segments:True",
        "HF_HUB_OFFLINE": "1",
        "TRANSFORMERS_OFFLINE": "1",
    })
    from vllm_omni import Omni
    from vllm_omni.model_executor.stage_input_processors.fish_realtime import (
        _estimate_qwen3_tts_prompt_len,
        set_default_qwen3_tts_model_path,
    )

    model_path = "/staging/models/Qwen3-TTS-12Hz-1.7B-Base"
    set_default_qwen3_tts_model_path(model_path)
    ref_text = open("/staging/assets/yue_ref_text.txt", encoding="utf-8").read().strip()
    ref_wav, ref_sr = sf.read("/staging/assets/yue_ref_24k.wav", dtype="float32")
    print(f"Ref: {len(ref_wav)/ref_sr:.2f}s @ {ref_sr}Hz, text={ref_text!r}")

    t0 = time.perf_counter()
    omni = Omni(
        model=model_path,
        deploy_config="/staging/deploy/qwen3_tts_base_probe.yaml",
    )
    print(f"Loaded Omni Base in {time.perf_counter()-t0:.1f}s")

    tests = [
        ("yue_base_reply1_auto", "好呀，地鐵返去都方便嘅，唔使客氣。", "Auto"),
        ("yue_base_reply1_zh", "好呀，地鐵返去都方便嘅，唔使客氣。", "Chinese"),
        ("yue_base_reply2_auto", "啊？真係進咗局子？咁嚴重，你冇事嘛？", "Auto"),
        ("yue_base_reply3_cantonese", "你今日食咗飯未呀？得閒一齊去飲茶啦！", "Auto"),
    ]
    for name, text, lang in tests:
        tts_info = {
            "task_type": ["Base"],
            "language": [lang],
            "text": [text],
            "ref_audio": ["/staging/assets/yue_ref_24k.wav"],
            "ref_text": [ref_text],
            "x_vector_only_mode": [False],
            "max_new_tokens": [512],
        }
        plen = _estimate_qwen3_tts_prompt_len(tts_info, task_type="Base", info={"tts_model": model_path})
        prompt = {
            "prompt_token_ids": [0] * plen,
            "additional_information": tts_info,
        }
        t1 = time.perf_counter()
        outs = list(omni.generate(prompts=[prompt]))
        chunks = []
        sr = 24000
        for o in outs:
            for item in [o] + list(getattr(o, "outputs", None) or []):
                mm = getattr(item, "multimodal_output", None) or {}
                wav = mm.get("audio")
                if wav is not None:
                    sr = int(mm.get("sr", 24000))
                    arr = wav.detach().cpu().float().numpy() if hasattr(wav, "detach") else np.asarray(wav, dtype=np.float32)
                    if arr.size > 0:
                        chunks.append(arr.reshape(-1))
        if chunks:
            full = np.concatenate(chunks)
            out_path = f"/staging/logs/{name}.wav"
            sf.write(out_path, full, sr)
            rms = float(np.sqrt(np.mean(full**2)))
            print(f"  {name}: dur={len(full)/sr:.2f}s RMS={rms:.4f} sr={sr} plen={plen} gen={time.perf_counter()-t1:.2f}s -> {out_path}")
        else:
            print(f"  {name}: NO AUDIO outs={len(outs)} mm_keys={[list((getattr(o,'multimodal_output',None) or {}).keys()) for o in outs]}")
    omni.close()

if __name__ == "__main__":
    main()
