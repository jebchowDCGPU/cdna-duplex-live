# Handoff: Fish Audio Realtime1-Mini + Qwen3-TTS on MI350P (`192.168.12.10`)

Date: 2026-12-22  
Target host: `tai@192.168.12.10`  
Staging root (remote): `/home/tai/realtime1-staging`  
Status: **Staging complete (GPU not yet plugged in).** Existing `~/models` and `~/vllm_env` were left untouched.

---

## 1. Host Environment Snapshot

| Component | Detected Value |
| :--- | :--- |
| OS | Ubuntu 24.04.4 LTS (`6.17.0-35-generic`) |
| CPU / RAM | 192 threads / 251 GiB RAM |
| Disk Free | **378 GB free** on `/` (after all downloads & clones) |
| ROCm | **7.2.3** (`/opt/rocm-7.2.3`) |
| User Groups | `tai` in `docker`, `render`, `video`, `sudo` |
| Docker Images | `vllm/vllm-openai-rocm:nightly` (already pulled) |
| Existing Venv (`~/vllm_env`) | `torch 2.12.0+git6bbd260`, `vllm 0.28.0`, `quark 0.12.post1`, `transformers 5.17.0`, `safetensors 0.8.0`, `numpy 2.3.5` |
| Staging Venv (`~/realtime1-staging/.venv`) | `huggingface_hub` (`hf_transfer` / `hf_xet`) |

> Do **not** install packages that overwrite ROCm PyTorch inside `~/vllm_env`. Always use `--no-deps` when adding `Qwen3-TTS`, `vllm-omni`, or `apostate` to `~/vllm_env`, or clone/create a dedicated venv.

---

## 2. Downloaded Models (`~/realtime1-staging/models/`)

All downloads completed (`[ALL DONE]` in `~/realtime1-staging/logs/download.log`), all repos ungated:

| Directory | HF Repo | Size | Shards | Role |
| :--- | :--- | ---: | ---: | :--- |
| `realtime1-mini-thinker` | `fishaudio/realtime1-mini-thinker` | 68 GB | 15 | Speech-in, text/tool-call-out 35B-A3B hybrid MoE (`FishOmniModel`) |
| `realtime1-mini-atd` | `fishaudio/realtime1-mini-atd` | 9.1 GB | 2 | Streaming Automatic Turn Detector (~4.86B) |
| `Qwen3-TTS-12Hz-1.7B-Base` | `Qwen/Qwen3-TTS-12Hz-1.7B-Base` | 4.3 GB | 1 | Streaming TTS (~97 ms TTFA), 3s zero-shot voice cloning |
| `Qwen3-TTS-12Hz-1.7B-CustomVoice` | `Qwen/Qwen3-TTS-12Hz-1.7B-CustomVoice` | 4.3 GB | 1 | Streaming TTS, 9 built-in voices + emotion/style control |
| `Qwen3-TTS-Tokenizer-12Hz` | `Qwen/Qwen3-TTS-Tokenizer-12Hz` | 651 MB | 1 | Required Qwen3-TTS audio codec |

Note: `fishaudio/realtime1-mini-thinker` has **no TTS decoder** (`audio_decoder_config: null`). `S3 Pro` is proprietary/API-only; we chose `Qwen3-TTS-12Hz-1.7B` for lowest latency (~97 ms TTFA, ~8–10 GB VRAM). (`fishaudio/drama-3` is Fish's open-weight expressive successor to S2-Pro if you later want it.)

---

## 3. Cloned Repositories (`~/realtime1-staging/repos/`)

All shallow-cloned cleanly (`[CLONES ALL DONE]` in `~/realtime1-staging/logs/clone.log`):

| Repo | Commit | Notes |
| :--- | :--- | :--- |
| `vllm-omni` | `9729d9f` | **Primary ROCm serving path.** Already has native `fish_realtime/thinker.py`, `atd.py`, `pipeline.py`, and `duplex/plugin.py`! Delegates Thinker backbone to native vLLM `Qwen3_5MoeForCausalLM` + `FishRealtimeThinkerMTP`. |
| `sglang-omni` | `a912d7b` | Fish Audio's reference serving path (has `docs/cookbook/fishaudio_realtime1_mini.md`). Historically CUDA-first; check ROCm tracking status before relying on it. |
| `apostate` | `a9fd2ee` | Refusal-abliteration / Diode weight-editing tool. Includes `moe_compat.py` with packed-MoE + `shared_expert` support and ROCm detection (`/dev/kfd`). |
| `Qwen3-TTS` | `022e286` | Official Qwen3-TTS codebase. |

---

## 4. Staged Quantization & Helper Scripts

- `~/realtime1-staging/quant/quantize_mxfp4_moe.py`
  - Uses **AMD Quark `0.12.post1`** file-to-file API (`quantize_model_per_safetensor` + `SplitFusedExperts`), matching Quark's `qwen3_5_moe` f2f layout (no need to load custom `FishOmniModel` into `transformers`).
  - Verified with `--dry-run` against the **real** `model.safetensors.index.json` (**2,003 tensors** total):
    - **Quantizes ONLY 80 tensors to OCP MXFP4:** `model.language_model.layers.{0..39}.mlp.experts.{gate_up_proj,down_proj}`
    - **Keeps 1,923 tensors in BF16:** `audio_encoder.*`, `mtp.*` (including all 256 unpacked MTP experts), `*.linear_attn.*`, `*.self_attn.*`, `*.shared_expert.*`, `*mlp.gate*`, `*shared_expert_gate*`, `embed_tokens`, `lm_head`, and all layernorms.
  - Supports `--scheme mxfp4` (W4A4, native `gfx950`), `mxfp4_weight_only` (W4A16, safest quality), and `mxfp4_fp8`.
- `~/realtime1-staging/quant/thinker_index_snapshot.json` — snapshot of Thinker's `model.safetensors.index.json`.
- `~/realtime1-staging/scripts/run_quant_mxfp4.sh` — runs dry-run audit + Quark f2f quantization.
- `~/realtime1-staging/scripts/start_thinker_vllm.sh` — starter script with `VLLM_OMNI_TARGET_DEVICE=rocm` and `VLLM_ROCM_USE_AITER=1`.
- `~/realtime1-staging/scripts/start_qwen3_tts.sh` — Qwen3-TTS setup reminder & launcher stub.
- `~/realtime1-staging/scripts/verify_staging.sh` — checks model sizes, shard counts, repo commits, disk free, and log tails.
- `~/realtime1-staging/scripts/download_models.py` & `clone_repos.sh` — safe to re-run (resume/skip).
- `~/realtime1-staging/README_STAGING.md` — concise quickstart summary.

---

## 5. CPU Verification Results (Before GPU Plug-In)

Verified in pure PyTorch on CPU against real shard 3 (`model-00003-of-00015.safetensors`, layer 5):
- **Unfuse geometry (`SplitFusedExperts`, `axis=0`):**
  - `gate_up_proj (256, 1024, 2048)` BF16 (1,073.7 MB) → 256 × `gate_proj (512, 2048)` + 256 × `up_proj (512, 2048)`
  - `down_proj (256, 2048, 512)` BF16 (536.9 MB) → 256 × `down_proj (2048, 512)`
- **OCP MXFP4 round-trip error (E2M1 + block-32 E8M0 scale, CPU sim):**
  - `layer5.expert0.gate_proj`: `2.10 → 0.56 MB` (3.76×), `cos = 0.99320`, `rel_l2 = 0.1168`
  - `layer5.expert0.up_proj`: `2.10 → 0.56 MB` (3.76×), `cos = 0.99329`, `rel_l2 = 0.1160`
  - `layer5.expert0.down_proj`: `2.10 → 0.56 MB` (3.76×), `cos = 0.99325`, `rel_l2 = 0.1164`
- **Full-model size projection (40 layers × 256 experts = 32.21B expert params):**
  - Routed experts: **64.42 GB BF16 → 17.11 GB MXFP4** (saves **47.31 GB**)
  - Estimated Thinker total: **72.36 GB → ~25.05 GB**
- **Why Quark itself wasn't run on CPU:**
  1. Importing `quark.torch` triggers `aiter`, which runs `rocminfo` and fails without `/sys/class/kfd/kfd/topology/nodes`.
  2. Even bypassing `aiter` (`sys.modules["aiter"] = None`), `quark.torch.kernel.mx.hip` tries to JIT-compile `hw_emulation` and requires `ninja` (not installed in `~/vllm_env`).

---

## 6. Exact Next Steps After Plugging In the MI350P

1. **Verify GPU & staging integrity:**
   ```bash
   rocminfo | grep gfx950
   amd-smi
   ~/realtime1-staging/scripts/verify_staging.sh
   ```

2. **Install `vllm-omni` & `Qwen3-TTS` (preserve ROCm PyTorch!):**
   ```bash
   ~/vllm_env/bin/pip install --no-deps -e ~/realtime1-staging/repos/Qwen3-TTS
   ~/vllm_env/bin/pip install soundfile librosa
   # Inspect vllm-omni pyproject.toml first, or install in a cloned venv so vllm 0.28.0 isn't disturbed:
   # ~/vllm_env/bin/pip install --no-deps -e ~/realtime1-staging/repos/vllm-omni
   ```
   Check whether `vllm_omni/model_executor/models/fish_realtime/thinker.py` falls back cleanly from FlashInfer's GDN prefill kernel to vLLM's Triton/AITER Gated DeltaNet kernel on ROCm (`gfx950`).

3. **Test hosting the base BF16 Thinker first:**
   ```bash
   export VLLM_OMNI_TARGET_DEVICE=rocm
   export VLLM_ROCM_USE_AITER=1
   ~/realtime1-staging/scripts/start_thinker_vllm.sh
   ```
   (Check `vllm-omni`'s `fish_realtime/pipeline.py` flags if launching via `vllm-omni` CLI instead of raw `vllm serve`.)

4. **(Optional) Run `apostate` on BF16 FIRST — before MXFP4 quantization:**
   ```bash
   ~/vllm_env/bin/pip install --no-deps -e ~/realtime1-staging/repos/apostate
   ~/vllm_env/bin/apostate doctor
   ```
   - `realtime1-mini-thinker` uses custom `FishOmniModel` (`model_type: fish_omni`, **no `auto_map`**), so verify/adapt `apostate`'s loader/hooks to target `model.language_model` (its `moe_compat.py` already handles packed MoE + `shared_expert`).
   - Test both benign quality (KL drift) and actual audio-conditioned turns (plus `<think>` mode) before quantizing.

5. **Run selective MXFP4 MoE quantization via AMD Quark `0.12.post1`:**
   ```bash
   # Pass either base BF16 or your apostate-edited BF16 dir as arg 2:
   ~/realtime1-staging/scripts/run_quant_mxfp4.sh mxfp4
   # Or safest quality first:
   ~/realtime1-staging/scripts/run_quant_mxfp4.sh mxfp4_weight_only
   ```
   Then verify the exported checkpoint's shards and `config.json` `quantization_config`, and confirm `vllm-omni` loads it with AITER fused MXFP4 MoE kernels (`VLLM_ROCM_USE_AITER=1`).

6. **Bring up ATD + Qwen3-TTS alongside Thinker:**
   - Full BF16 stack VRAM on 144 GB MI350P:
     - Unquantized Thinker (~72 GB) + ATD (~9–12 GB) + Qwen3-TTS 1.7B (~8–10 GB) ≈ **89–94 GB**
     - With MXFP4-MoE Thinker (~25 GB) + ATD (~10 GB) + Qwen3-TTS 1.7B (~10 GB) ≈ **~45 GB** (massive KV cache & multi-session headroom!)

---

## 7. Quick Reminders / Gotchas
- **Default voice profile:** `fish_realtime` disables `<think>` blocks by default for lower latency; pass `--thinker.factory.enable_thinking true` (or equivalent `vllm-omni` flag) when you want explicit reasoning.
- **MI350P vs H200:** 144 GB HBM3e / **4.0 TB/s** (vs 141 GB / 4.8 TB/s), higher dense compute (**1.15 PFLOPS BF16 / 2.3 PFLOPS FP8**), plus native **MXFP4/MXFP6 (4.6 PFLOPS)**.
- **Don't use NVFP4 weights** expecting native speed on CDNA 4 (NVFP4 uses 16-elem blocks + E4M3 scales; MI350P native is OCP MXFP4: 32-elem blocks + E8M0 scales).
- **License:** `realtime1-mini-thinker` and `realtime1-mini-atd` are under Fish Audio Community License v1.1 (free for research/non-commercial and commercial under $500K/yr revenue).

---

## 8. Future Optimization Note: True Token-by-Token TTS Streaming (`input_stream`)

- **Why `streamed_text` misbehaved here:** `FishRealtimeOutputRouter` forwarded every tiny Thinker delta (`'吧'`, `'，'`, ...) to `thinker2qwen3tts` as a *separate* non-streaming `CustomVoice` request, causing Stage 2 to miss EOS (`2150`) and run to `max_tokens` (`40–125s` of audio per turn).
- **Short-term fix:** `FISH_TTS_MODE=clause` (`FISH_TTS_MIN_CLAUSE_CHARS=6`) buffers Thinker tokens into natural clauses before calling Stage 2.
- **Future low-latency upgrade (true token-by-token TTS streaming):**
  - **`Qwen3-TTS-12Hz-1.7B-CustomVoice`** (already staged!) is the **only standalone TTS model** in this `vllm-omni` checkout with native `Qwen3TTSTextInput` (`qwen3_tts/input_stream.py`, `text_lead.py`, `TextEndGate`).
  - Requirements on Stage 2: `task_type="CustomVoice"`, `non_streaming_mode=False`, `resumable=False`, `TP=PP=DP=1`, no prefix cache / speculation on Stage 2, and wiring `thinker2qwen3tts` to append incremental text tokens into a single persistent `info["input_stream"]` request per turn instead of launching one request per fragment.
  - Other models in this `vllm-omni` tree with `input_stream` / duplex streaming hooks: `qwen3_omni`, `minicpmo_4_5`, `aura_omni`, `haru`, `joyai_vl_interaction`, `magenta_realtime_3`, `nemotron_voicechat`, `personaplex`.
- **Also pending:** AITER tuned BF16 GEMM CSV for untuned dense shapes on `gfx950` (`cu_num=128`).

---

## 9. Intended-Behavior Restoration, `last_tok=[668]` Root Cause & AITER CSV Audit (2026-12-23)

### Active Config (`/home/tai/realtime1-staging/deploy/fish_realtime_duplex_qwen3_tts_mi350p_mxfp4_intended.yaml`)
- **Restored to upstream defaults:**
  - Stage 2 (`Qwen3-TTS-12Hz-1.7B-CustomVoice`) sampling: `temperature: 0.9`, `top_k: 50`, `max_tokens: 4096`, `repetition_penalty: 1.05`; subtalker: `temperature: 0.9`, `top_k: 50`, `top_p: 1.0` (matches `generation_config.json` and upstream `fish_realtime_duplex_qwen3_tts.yaml`).
  - `stage_input_processors/fish_realtime.py:350`: `tts_max_new_tokens` default restored `160 → 2048`.
  - Stage 1 ATD turn-taking thresholds: `FISH_ATD_K_CONFIRM`, `FISH_ATD_CONFIRM_EXTRA_CHUNKS`, `FISH_ATD_MAX_SILENT_CHUNKS` unset (back to upstream defaults).
  - Stage 0 Thinker `<think>` prompt: untouched (upstream `plugin.py:2006–2012`; note `chat_template.jinja:149–150` and `sglang-omni` cookbook confirm `enable_thinking=false` is officially supported as a voice-profile trade-off, while the checkpoint was RL'd to reason inside `<think>` for complex/tool turns).
- **Still overridden (temporarily):**
  - `FISH_TTS_MODE=clause` (`FISH_TTS_MIN_CLAUSE_CHARS=6`) — because upstream `thinker2qwen3tts` does **not** actually wire `input_stream` / `text_lead` / `non_streaming_mode=False` (it sends raw deltas to non-streaming `CustomVoice`).
  - `FISH_ATD_TIMEOUT_S=2.0` (avoids cold Triton JIT timeout on first turn).
  - `initial_codec_chunk_frames: 2`, `connector_get_sleep_s: 0.002` (transport chunk sizing only).
  - Temporary diagnostic logging: `[TTS-IN]` (`fish_realtime.py:363`) and `[TTS-STOP]` (`omni_ar_scheduler.py:2219`).

### Root Cause of `last_tok=[668]` / `[1318]` (`clause_response_required.wav`, 14.48s)
- Waveform profile showed **`0.0s–2.1s` speech** (`RMS 0.04–0.20`), followed by **`2.2s–14.48s` pure digital silence (`RMS=0.0002`, max `|sample|=0.001068`)**.
- Tokens `668` and `1318` were **not** repeated speech — they were silence codec tokens that locked up under clamped `temperature=0.35, top_k=8` on the 2nd clause of a multi-clause turn instead of emitting EOS `2150`.
- **Re-test with native `temp=0.9, top_k=50, max_tokens=4096` (`duplex_mxfp4_intended_probe.log`):**
  - **13 / 13 clauses stopped cleanly** (`FINISHED_STOPPED`, `stop_reason=2150`, `last_tok=[2150]`; **0 / 13 length-capped**).
  - **Residual duration anomaly still present** (now active audio instead of silence):
    - `intended_complete.wav` (`4.32s`): `'好的，那你自己注意安全，'` (`29` frames) + `'地铁上见。'` (`27` frames) — `E2E TTFA=7676 ms` (cold ATD turn 1).
    - `intended_complete_t2.wav` (`8.48s`): `'好的，那你自己路上注意安全，'` (**`81` frames / `6.5s`**) + `'有需要随时叫我。'` (`27` frames) — `srv ttft=637 ms`, `srv ttfp=698 ms`, `TTS=55 ms`, `E2E TTFA=1397 ms`.
    - `intended_response_required.wav` (`7.36s`): `'那后来呢，事情闹到进局子，'` (`54` frames) + `'最后是怎么解决的？'` (`40` frames) — `srv ttft=634 ms`, `srv ttfp=636 ms`, `E2E TTFA=698 ms`.
    - `intended_response_required_t2.wav` (`6.88s`): `'你这话重复了两遍，'` (`23` frames) + `'是想让我帮你查这个人的事吗？'` (`65` frames) — `srv ttft=860 ms`, `srv ttfp=955 ms`, `TTS=94 ms`, `E2E TTFA=1016 ms`.
    - `intended_response_required_r2.wav` (`21.68s`): `'啊？这闹得也太大了吧，'` (`33` frames) + `'后来怎么解决的？'` (**`240` frames / `19.2s` nonstop speech, `RMS 0.10–0.25`**) — `srv ttft=635 ms`, `srv ttfp=635 ms`, `E2E TTFA=712 ms`.
    - `intended_response_required_r2_t2.wav` (`8.32s`): `'啊？他当时还跟线下其他的站姐吵架，'` (`58`) + `'然后打架进局子了？'` (`25`) + `'这也太离谱了吧。'` (`24`) — `srv ttft=718 ms`, `srv ttfp=802 ms`, `TTS=84 ms`, `E2E TTFA=862 ms`.
  - Why this still happens: `thinker2qwen3tts` passes `language='Auto'` + `non_streaming_mode=True` with `resumable=True` multi-clause updates (`fish_realtime.py:343–351`), whereas `Qwen3TTSTalkerForConditionalGeneration.create_input_stream()` (`qwen3_tts_talker.py:827`) expects one persistent non-resumable `input_stream` request per turn.

### ROOT CAUSE FOUND & FIXED: Missing `meta.replace_streaming_prompt = True` in `thinker2qwen3tts`
- **Actual bug in upstream `vllm-omni` (`9729d9f`):** User heard Clause 1 clearly and pure **gibberish** on Clause 2+ in every multi-clause clip (`intended_response_required_r2.wav`).
- `vllm_omni/core/sched/utils.py:9–32` and `chunk_transfer_adapter.py:671` require every new sentence/clause on a resumable TTS request to carry `meta.replace_streaming_prompt = True`. Without it, Stage 2 **did not clear** Clause 1's Talker KV cache or `embed["prefill"]` / `talker_prefill_offset` — so Clause 2 sliced past the end of Clause 1's prompt buffer (`qwen3_tts_talker.py:1005–1011`) and fed blank `tts_pad_embed` rows (zero text conditioning) onto leftover Clause 1 codec KV.
- That single missing flag caused **both**: gibberish + runaway audio at `temp=0.9` (`240` frames / `19.2s`) and digital silence (`668`/`1318`) at `temp=0.35`.
- *(Note: `thinker2s2pro` and `thinker2drama3` in the same file also omit `meta.replace_streaming_prompt = True`.)*
- **Fix applied** in `vllm_omni/model_executor/stage_input_processors/fish_realtime.py` (`thinker2qwen3tts`, non-`close_only` path):
  ```python
  if close_only:
      tts_info["fish_tts_close_only"] = [True]
  else:
      tts_info["meta"] = {"replace_streaming_prompt": True}
  ```
- **Verified results (`duplex_mxfp4_replace_prompt.log`, native `temp=0.9, top_k=50, max_tokens=4096, rep=1.05`, subtalker `0.9/50`):** **12 / 12 clauses** stopped cleanly at `2150`, **0** outliers, normal `~2.5–3.5 frames/char` across every Clause 1, 2, and 3:
  - `fixed_complete.wav` (`4.08s`): `'好的，那你坐地铁注意安全，'` (`31`) + `'到家了跟我说一声。'` (`22`) — cold T1 (`E2E=7756 ms`)
  - `fixed_complete_t2.wav` (`4.72s`): `'好的，那你自己注意安全，'` (`33`) + `'有需要随时叫我。'` (`28`) — `srv ttft/ttfp=633.6 ms`, `E2E=1352 ms`
  - `fixed_response_required.wav` (`1.84s`): `'那后来事情处理得怎么样了？'` (`24`) — `srv ttft/ttfp=652.2 ms`, `E2E=710 ms`, `done=711 ms`
  - `fixed_response_required_t2.wav` (`2.80s`): `'哦，这样啊，'` (`25`) + `'那后来呢？'` (`12`) — `srv ttft/ttfp=635.6 ms`, `E2E=696 ms`
  - `fixed_response_required_r2.wav` (`5.68s`): `'啊？打架进局子？'` (`36`) + `'那后来怎么处理的啊？'` (`37`) — `srv ttft/ttfp=634.0 ms`, `E2E=696 ms`
  - `fixed_response_required_r2_t2.wav` (`7.68s`): `'好的，我记下了，'` (`26`) + `'他当时跟线下其他站姐吵架，'` (`49`) + `'后来打架进局子了。'` (`24`) — `srv ttft/ttfp=632.6 ms`, `E2E=696 ms`

---

## 10. All-Fish-Audio Stack: MXFP4 Thinker + ATD + S2-Pro (`fishaudio/s2-pro`) for Native Cantonese (2026-12-23)

- **Why:** `Qwen3-TTS-12Hz-1.7B-CustomVoice` has no Cantonese (`yue`) support (reads Cantonese text with Mandarin pronunciation). `fishaudio/s2-pro` natively supports 80+ languages including Cantonese.
- **Model:** Downloaded `fishaudio/s2-pro` to `/home/tai/realtime1-staging/models/s2-pro` (`11 GB`, 2 safetensor shards + `codec.pth`, `101s`).
- **Patches / Config:**
  - Patched `thinker2s2pro` (`stage_input_processors/fish_realtime.py`) to set `meta.replace_streaming_prompt = True` on both text-only and voice-clone non-`close_only` paths (same upstream bug fix as Qwen3-TTS).
  - Deploy config: `/home/tai/realtime1-staging/deploy/fish_realtime_duplex_s2_pro_mi350p_mxfp4.yaml`
    - Stage 0: `realtime1-mini-thinker-mxfp4-moe` (`gpu_memory_utilization: 0.45`, 1L MTP)
    - Stage 1: `realtime1-mini-atd` (`0.14`)
    - Stage 2: `s2-pro` SlowAR+FastAR (`0.18`, `async_scheduling: false`, `enable_chunked_prefill: false`)
    - Stage 3: `s2-pro` DAC (`0.08`, `enforce_eager: true`, `fish_speech_dac_cuda_graphs: false`, `fish_speech_dac_stateful: false` — note `stateful: true` requires `cuda_graphs: true`)
  - Live VRAM: **`101,684 MB / 147,440 MB` (`45,756 MB` free)**. Live log: `/home/tai/realtime1-staging/logs/duplex_s2pro_mxfp4.log`. Startup: `174s`.
- **Side-by-side latency vs Qwen3-TTS (same MXFP4 + 1L MTP + native ATD defaults):**
  - **First audio (`srv ttfp` / `E2E TTFA`, warm):**
    - **Qwen3-TTS:** `srv ttfp = 633–652 ms`, `E2E TTFA = 696–710 ms` (`response_required_16k.wav`)
    - **S2-Pro:** `srv ttfp = 635–755 ms`, `E2E TTFA = 708–799 ms` (`+12 to +89 ms` on `response_required_16k.wav`)
  - **Full utterance completion (`done` / Stage 2 total):**
    - **Qwen3-TTS:** Stage 2 `0.20–0.27s`, `done = 0.71–1.35s`
    - **S2-Pro:** Stage 2 **`1.57–3.30s`**, `done = 2.25–5.50s` (**`+2.0 to +4.1s` slower to finish**, ~`1.0–2.0×` RT with eager stateless DAC).
- **Note:** S2-Pro without a fixed reference voice clip can drift speaker/volume across turns (`RMS 0.042–0.295` seen here). Passing a fixed Cantonese `ref_audio` + `ref_text` stabilizes voice identity.

### AITER BF16 GEMM Tuned CSV Audit (Behavior-Neutral Speed Lever)
- Per-shape CSV keyed by `(gfx, cu_num, M, N, K, bias, dtype, outdtype, scaleAB, bpreshuffle)`.
- Container `/tmp/aiter_configs/bf16_tuned_gemm.csv`: `7,742` rows total — **`209`** for `('gfx950', '128')` (MI350P) vs **`4,738`** for `('gfx950', '256')` (MI350X/MI355X).
- Host `/home/tai/aiter-src/aiter/configs/bf16_tuned_gemm.csv`: `112` rows, all `('gfx950', '256')`.
- Untuned dense BF16 shapes reported on startup: **Stage 0 Thinker: 9**, **Stage 1 ATD: 6**, **Stage 2 Qwen3-TTS: 5**.
- Also note: `realtime1-mini-thinker` README states its 1-layer MTP head was trained to **draft 3 tokens** (currently running `num_speculative_tokens: 1`; safe behavior-neutral A/B: `0` vs `1` vs `3`).
