# Handoff 2: Fish Audio Realtime1-Mini (MXFP4) + S2-Pro / Qwen3-TTS on MI350P (`192.168.12.10`)

Date: 2026-12-23  
Previous handoff: [HANDOFF.md](file:///C:/Users/jj/.gemini/antigravity/scratch/realtime1-mi350p/HANDOFF.md)  
Target host: `tai@192.168.12.10` (`gfx950`, 128 CUs, `147,440 MB` / `143.98 GiB` HBM3e, `342 GB` disk free)  
Live endpoint: **`ws://192.168.12.10:8091/v1/realtime?duplex=1`** (Docker container `realtime1-omni`, **`{"status":"healthy"}`**)

---

## 1. Current Live State

- **Active stack:** **All-Fish-Audio** 4-stage full-duplex pipeline (native Cantonese / Mandarin / 80+ languages):
  - **Stage 0:** `realtime1-mini-thinker-mxfp4-moe` (Quark `0.12.post1` OCP MXFP4 W4A4 routed MoE experts, **`24 GiB`** vs `68 GiB` BF16, 1-layer BF16 `FishRealtimeThinkerMTP`, `num_speculative_tokens: 1`, `FULL_AND_PIECEWISE` cudagraphs, AITER FlyDSL GDN prefill + patched AITER fused GDN decode).
  - **Stage 1:** `realtime1-mini-atd` (`9.1 GiB` BF16, upstream ATD turn-taking defaults, `FISH_ATD_TIMEOUT_S=2.0`).
  - **Stage 2:** `fishaudio/s2-pro` SlowAR+FastAR (`11 GB` total on disk, `gpu_memory_utilization: 0.18`, `async_scheduling: false`, `enable_chunked_prefill: false`).
  - **Stage 3:** `fishaudio/s2-pro` DAC Vocoder (`gpu_memory_utilization: 0.08`, `enforce_eager: true`, `fish_speech_dac_cuda_graphs: false`, `fish_speech_dac_stateful: false`).
- **Deploy config:** `/home/tai/realtime1-staging/deploy/fish_realtime_duplex_s2_pro_mi350p_mxfp4.yaml`
- **Live log:** `/home/tai/realtime1-staging/logs/duplex_s2pro_mxfp4.log` (startup: `174s`)
- **Live VRAM:** **`103,567 MB / 147,440 MB` (`43,873 MB` free)**
- **Container:** `realtime1-omni` (from `vllm/vllm-openai-rocm:nightly`: `vllm 0.36.0rc1`, `torch 2.14.0+rocm10.1.0`, `amd-aiter 0.1.32`, `amd-quark 0.12.post1`, `transformers 5.27.0`).
- **Untouched / preserved:** `nemochonk-nano` container (stopped, do not remove), `~/vllm_env`, `~/models`.

---

## 2. Models & Assets on Remote (`/home/tai/realtime1-staging/`)

| Path | Size | Notes |
| :--- | ---: | :--- |
| `models/realtime1-mini-thinker` | `68G` | Original BF16 Thinker (keep untouched) |
| `models/realtime1-mini-thinker-mxfp4-moe` | `24G` | Native CDNA 4 OCP MXFP4 W4A4 experts (`30,720` E8M0 scale tensors, `2,160` excluded BF16 modules) |
| `models/realtime1-mini-atd` | `9.1G` | Streaming Automatic Turn Detector |
| `models/s2-pro` | `11G` | Newly downloaded `fishaudio/s2-pro` (2 safetensor shards + `codec.pth`) — **native Cantonese (`yue`)** |
| `models/Qwen3-TTS-12Hz-1.7B-CustomVoice` | `4.3G` | Fast English/Mandarin TTS (**no Cantonese support**) |
| `models/Qwen3-TTS-12Hz-1.7B-Base` | `4.3G` | Base voice-clone model (**no native Cantonese**) |
| `models/Qwen3-TTS-Tokenizer-12Hz` | `651M` | Qwen3-TTS 12 Hz codec |
| `assets/yue_ref_24k.wav` + `yue_ref_text.txt` | `539K` | Matched studio Cantonese clip (`11.48s` @ 24 kHz) from `MagicHub/magicdata-dialect-cantonese-tts-lite` |
| `assets/yue_ref_matched.wav` + `yue_prosody.txt` | `1.1M` | Original 48 kHz clip + corpus transcripts |

---

## 3. Deploy Configs (`/home/tai/realtime1-staging/deploy/`)

- `fish_realtime_duplex_s2_pro_mi350p_mxfp4.yaml` — **ACTIVE** (MXFP4 + ATD + S2-Pro eager stateless DAC; running untouched).
- `fish_realtime_duplex_s2_pro_mi350p_mxfp4_fast.yaml` — **READY (not yet launched)**: enables `fish_speech_dac_cuda_graphs: true`, `fish_speech_dac_stateful: true`, Stage 3 `async_scheduling: true`, `max_model_len: 16384`, `max_num_batched_tokens: 16384` (keeps Stage 2 `async_scheduling: false` & `enable_chunked_prefill: false`). Launch with `FISH_TTS_REF_AUDIO=/staging/assets/yue_ref_24k.wav FISH_TTS_REF_TEXT_FILE=/staging/assets/yue_ref_text.txt`.
- `fish_realtime_duplex_qwen3_tts_mi350p_mxfp4_intended.yaml` — MXFP4 + ATD + Qwen3-TTS with **native upstream sampling** (`temp=0.9, top_k=50, max_tokens=4096, rep=1.05`, subtalker `0.9/50`) and native ATD defaults.
- `fish_realtime_duplex_qwen3_tts_mi350p_mxfp4_fast.yaml` — earlier clamped Qwen3-TTS config (`temp=0.35, top_k=8, max_tokens=160` — **do not use**, caused silence lockups!).
- `fish_realtime_duplex_qwen3_tts_mi350p_mxfp4.yaml` — earlier MXFP4 Qwen3-TTS (no MTP).
- `fish_realtime_duplex_qwen3_tts_mi350p.yaml` — BF16 single-GPU baseline.
- `qwen3_tts_base_probe.yaml` — scratch offline probe config (safe to delete).

---

## 4. Major Bugs Found & Fixed (Since `HANDOFF.md`)

1. **Upstream `vllm-omni` bug — missing `meta.replace_streaming_prompt = True` (fixed!):**
   - `vllm_omni/core/sched/utils.py:9–32` and `chunk_transfer_adapter.py:671` require every new sentence/clause on a resumable TTS request to carry `meta.replace_streaming_prompt = True`.
   - `thinker2qwen3tts` and `thinker2s2pro` in `vllm_omni/model_executor/stage_input_processors/fish_realtime.py` **never set it** (neither does `thinker2drama3`).
   - Symptom: Clause 1 was clear Mandarin; Clause 2+ sliced past the end of Clause 1's `embed["prefill"]` buffer (`qwen3_tts_talker.py:1005–1011`), feeding blank `tts_pad_embed` rows onto leftover Clause 1 codec KV → **pure gibberish** at `temp=0.9` (`240` frames / `19.2s`) and **pure digital silence (`668`/`1318`, `RMS=0.0002`)** at `temp=0.35`.
   - **Fix applied** in `stage_input_processors/fish_realtime.py` for:
     - `thinker2qwen3tts` (non-`close_only` path)
     - `thinker2s2pro` (both text-only and voice-clone non-`close_only` paths)
   - Result on Qwen3-TTS: **12 / 12 clauses** clean (`~2.5–3.5 frames/char`, 0 outliers, 0 caps).
2. **Restored Qwen3-TTS intended behavior:**
   - Sampling restored to upstream `temperature: 0.9, top_k: 50, max_tokens: 4096, repetition_penalty: 1.05` (subtalker `0.9 / 50 / 1.0`).
   - `tts_max_new_tokens` default in `fish_realtime.py` restored `160 → 2048`.
   - ATD env vars (`FISH_ATD_K_CONFIRM`, `FISH_ATD_CONFIRM_EXTRA_CHUNKS`, `FISH_ATD_MAX_SILENT_CHUNKS`) unset back to upstream defaults.
3. **Why `Qwen3-TTS` still spoke Cantonese with Mandarin accent:**
   - Verified in `README.md` and `config.json`: `Qwen3-TTS-12Hz-1.7B-CustomVoice` and `Base` have **no Cantonese (`yue`) support** (`codec_language_id` only has `chinese`, `beijing_dialect`, `sichuan_dialect`). Switching to `fishaudio/s2-pro` solved this — confirmed real Cantonese speech.
4. **S2-Pro Stage 3 DAC startup error:**
   - `ValueError: fish_speech_dac_stateful needs fish_speech_dac_cuda_graphs (the channels-last decoder)`.
   - Resolved for initial bring-up by setting `fish_speech_dac_stateful: false` + `fish_speech_dac_cuda_graphs: false` + `enforce_eager: true`.
5. **Known `api_server.py` / `vllm 0.36` mismatches (not needed for duplex `/v1/realtime`):**
   - Standalone `vllm serve` on `Qwen3-TTS-Base` hit `ChatTemplateConfig(..., trust_request_mm_kwargs=...)` and `OnlineRenderer(..., chat_template=...)` mismatches. Reverted `api_server.py` edit so repo stays clean for duplex serving.
6. **Container-only patch (lost if `realtime1-omni` is recreated!):**
   - `/usr/local/lib/python3.14/dist-packages/vllm/model_executor/layers/mamba/gdn/qwen_gdn_linear_attn.py:1287` (backup at `.py.bak_orig`) — removed `or self.speculative_config is not None` so non-spec decode uses AITER fused `gdn_aiter_fused_gdn_decode_qkvz`.
7. **Temporary diagnostic log lines still in repo:**
   - `[TTS-IN]` in `vllm_omni/model_executor/stage_input_processors/fish_realtime.py:365`
   - `[TTS-STOP]` in `vllm_omni/core/sched/omni_ar_scheduler.py:2219`
   - Remove both once all tuning is done.

### `vllm-omni` Modified Files (`18 files, +109 / -19`)
```
vllm_omni/core/sched/omni_ar_scheduler.py
vllm_omni/core/sched/omni_generation_scheduler.py
vllm_omni/core/sched/omni_scheduler_mixin.py
vllm_omni/core/sched/output.py
vllm_omni/diffusion/diffusion_kv/initialization.py
vllm_omni/engine/__init__.py
vllm_omni/engine/stage_pool.py
vllm_omni/metrics/stat_logger.py
vllm_omni/model_executor/models/fish_omni/fish_omni_model.py
vllm_omni/model_executor/models/fish_realtime/atd.py
vllm_omni/model_executor/models/fish_realtime/duplex/output_router.py
vllm_omni/model_executor/models/fish_realtime/duplex/plugin.py
vllm_omni/model_executor/models/fish_realtime/duplex/turn_controller.py
vllm_omni/model_executor/models/fish_realtime/thinker.py
vllm_omni/model_executor/stage_input_processors/fish_realtime.py
vllm_omni/outputs/output_processor.py
vllm_omni/worker/triton_attention_warmup.py
vllm_omni/worker_v2/omni_generation_model_runner.py
```

---

## 5. Side-by-Side Latency Benchmark (Same MXFP4 + 1L MTP + Native ATD Defaults)

| Metric (warm steady-state) | Qwen3-TTS (`fixed_*.wav`) | S2-Pro (`s2pro_*.wav`) | Delta |
| :--- | :---: | :---: | :---: |
| **`srv ttft` / `ttfp`** | `633–652 ms` | `635–755 ms` | `+2 to +103 ms` |
| **`E2E TTFA` (`response_required_16k`)** | `696–710 ms` | `708–799 ms` | `+12 to +89 ms` |
| **`E2E TTFA` (`complete.wav`)** | `1352 ms` | `1344–1356 ms` | `~0 ms` |
| **Stage 2 total TTS gen** | `0.20–0.27s` | **`1.57–3.30s`** | **`+1.3 to +3.0s` (~7–12× slower)** |
| **Total `response.done`** | `0.71–1.35s` | **`2.25–5.50s`** | **`+1.5 to +4.2s` (~`1.0–2.0×` RT)** |

*Key insight:* Streaming first-audio latency (`TTFA`) is nearly identical between Qwen3-TTS and S2-Pro. The gap is **total utterance generation time** (`Stage 2 + eager stateless Stage 3 DAC`).

---

## 6. Local Test Audio (`C:\Users\jj\.gemini\antigravity\scratch\realtime1-mi350p\audio\`)

- **Fixed Mandarin (Qwen3-TTS + `replace_streaming_prompt=True` + native `0.9/50`):** `fixed_complete.wav`, `fixed_complete_t2.wav`, `fixed_response_required.wav`, `fixed_response_required_t2.wav`, `fixed_response_required_r2.wav`, `fixed_response_required_r2_t2.wav`
- **Cantonese & Mandarin (S2-Pro, native 44.1 kHz / 24 kHz resampled, NO reference clip yet):** `s2pro_yue_complete.wav`, `s2pro_yue_complete_t2.wav`, `s2pro_yue_response_required.wav`, `s2pro_yue_response_required_t2.wav`, `s2pro_mandarin.wav`, `s2pro_mandarin_t2.wav`
- **Earlier diagnostic clips:** `clause_*.wav`, `intended_*.wav`, `cantonese_*.wav`, inputs `complete.wav` & `response_required_16k.wav`.

---

## 7. Audit Findings (Worth Remembering Tomorrow)

- **Qwen3-TTS `streamed_text` / `input_stream`:** `Qwen3TTSTalkerForConditionalGeneration.create_input_stream()` (`qwen3_tts_talker.py:827`) **does** support true single-request token-by-token streaming (`CustomVoice`, `non_streaming_mode=False`, `resumable=False`, `TP=PP=DP=1`), **but** `fish_realtime`'s `thinker2qwen3tts` never wires `input_stream` or `text_lead` (contradicting `output_router.py:10–11`'s docstring).
- **AITER BF16 GEMM CSV (behavior-neutral speed lever):** Per-shape CSV keyed by `(gfx, cu_num, M, N, K, bias, dtype, outdtype, scaleAB, bpreshuffle)`. Container `/tmp/aiter_configs/bf16_tuned_gemm.csv` has only **`209`** rows for `('gfx950', '128')` (our MI350P) vs **`4,738`** rows for `('gfx950', '256')`. Host `/home/tai/aiter-src/aiter/configs/bf16_tuned_gemm.csv` has `112` rows, all `256`. Untuned counts on startup: **Stage 0: 9, Stage 1: 6, Stage 2: 5** (on Qwen3-TTS).
- **MTP drafting (behavior-neutral):** `realtime1-mini-thinker` README states its 1-layer MTP head was trained to **draft 3 tokens** (`num_speculative_tokens: 3`); currently set to `1`.
- **`<think>` toggle (official profile trade-off):** `chat_template.jinja:149–150` supports `enable_thinking=false` (`<think>\n\n</think>\n\n`), and `sglang-omni` cookbook confirms the default voice profile skips extended reasoning for latency. `vllm-omni`'s `plugin.py:2006–2012` currently hardcodes `<think>\n`.

---

## 8. Prioritized Plan for Tomorrow

1. **Lock S2-Pro speaker & Cantonese accent — CODE PREPPED (pending restart tomorrow):**
   - Patched `vllm_omni/model_executor/models/fish_realtime/duplex/plugin.py` (`plan_append`) to forward `ref_audio`/`ref_text` from `runtime_config` or `FISH_TTS_REF_AUDIO` + `FISH_TTS_REF_TEXT` / `FISH_TTS_REF_TEXT_FILE` env vars (cached once in memory as `(float32 tensor, sr)`).
   - Also added `meta.replace_streaming_prompt = True` to `thinker2drama3` (`stage_input_processors/fish_realtime.py`).
   - Tomorrow: restart with `FISH_TTS_REF_AUDIO=/staging/assets/yue_ref_24k.wav FISH_TTS_REF_TEXT_FILE=/staging/assets/yue_ref_text.txt` (or swap in a cleaner 4–6s Hong Kong Cantonese clip).
2. **Speed up S2-Pro full-utterance generation — CODE & CONFIG PREPPED (pending restart tomorrow):**
   - Patched `vllm_omni/model_executor/models/fish_speech/fish_speech_dac_decoder.py:260` from `is_cuda()` → `is_cuda_alike()` (`dac_channels_last.py` already has `_FAST_SIN = torch.version.hip is None` for ROCm).
   - Wrote `/home/tai/realtime1-staging/deploy/fish_realtime_duplex_s2_pro_mi350p_mxfp4_fast.yaml` (`fish_speech_dac_cuda_graphs: true`, `fish_speech_dac_stateful: true`, Stage 3 `async_scheduling: true`, `max_model_len: 16384`, `max_num_batched_tokens: 16384`; Stage 2 keeps `async_scheduling: false` & `enable_chunked_prefill: false`).
   - Syntax verified (`py_compile` + YAML parse); live server on `8091` was left untouched (`{"status":"healthy"}`).
   - Tomorrow: launch `fish_realtime_duplex_s2_pro_mi350p_mxfp4_fast.yaml` and watch for any ROCm MIOpen Conv1d graph-capture or `DACDecodeGraphs` issues (fall back to `fish_realtime_duplex_s2_pro_mi350p_mxfp4.yaml` if needed).
3. **Push `srv ttft` (`~635 ms`) down toward `<= 200 ms`:**
   - **Behavior-neutral first:**
     - A/B test Thinker MTP `num_speculative_tokens`: `0` vs `1` vs `3`.
     - Tune the missing `gfx950, cu_num=128` BF16 GEMM shapes in `bf16_tuned_gemm.csv`.
   - **Configurable profile toggle:**
     - Add an `enable_thinking` toggle in `plugin.py:2006–2012` (instead of hardcoding `<think>\n`) so casual voice turns can emit `<think>\n\n</think>\n\n` like `sglang-omni`'s default voice profile while keeping reasoning available when needed.
   - **Startup polish:** Warm up ATD's `_topk_log_softmax_kernel` on boot so Turn 1 never hits a cold JIT timeout.
4. **Cleanup & optional experiments:**
   - Remove temporary `[TTS-IN]` (`fish_realtime.py:365`) and `[TTS-STOP]` (`omni_ar_scheduler.py:2219`) logs.
   - Delete scratch `deploy/qwen3_tts_base_probe.yaml` and `scripts/test_yue_base.py`.
   - If you want Mandarin-only ultra-low latency (`0.20–0.27s` Stage 2), switch back to `fish_realtime_duplex_qwen3_tts_mi350p_mxfp4_intended.yaml` and optionally wire true single-request `input_stream` + `text_lead`.
   - Optional: test `fishaudio/drama-3` (100+ langs including Cantonese, 35B MoE, native in `vllm-omni` `fish_realtime_duplex_drama3.yaml` — remember to add `meta.replace_streaming_prompt = True` to `thinker2drama3`!).

---

## 9. Quick Restart / SSH Reminders

- **Always pipe SSH scripts from PowerShell 5.1 with:**
  ```powershell
  @'
  ...
  '@ | ssh -o StrictHostKeyChecking=accept-new tai@192.168.12.10 "tr -d '\015' | bash -s"
  ```
- **Always use bracket trick when killing `vllm serve` and wait until `pgrep` count hits `0`:**
  ```bash
  docker exec realtime1-omni bash -c 'pkill -TERM -f "[v]llm serve" || true; pkill -TERM -f "[S]tageEngineCoreProc" || true'
  ```
- **Arg order for `/staging/scripts/test_duplex_e2e.py`:** `URL WAV OUT` (e.g. `ws://127.0.0.1:8091/v1/realtime?duplex=1&model=/staging/models/realtime1-mini-thinker-mxfp4-moe <in.wav> <out.wav>`).
- **Important:** Check `amd-smi metric --mem` after stopping to confirm VRAM returns to `~284 MB` before relaunching.
