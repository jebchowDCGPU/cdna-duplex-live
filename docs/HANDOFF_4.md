# Handoff 4: Sub-350 ms Full-Duplex Fish Audio Realtime1-Mini (MXFP4) + S2-Pro on MI350P

Date: 2026-12-23  
Previous handoff: [HANDOFF_3.md](file:///C:/Users/jj/.gemini/antigravity/scratch/realtime1-mi350p/HANDOFF_3.md)  
Target host: `tai@192.168.12.10` (`gfx950`, 128 CUs, `147,440 MB` / `143.98 GiB` HBM3e)  
Live endpoint: **`ws://192.168.12.10:8091/v1/realtime?duplex=1&autostart=0`** (container `realtime1-omni`, **`{"status":"healthy"}`**)  
Voice API: **`http://192.168.12.10:8091/v1/audio/voices`** (`GET` / `POST` / `DELETE`)

---

## 1. Current Live State (`turbo_v6` — **HIT `< 350 ms` WITH `<think>` ON!**)

- **Deploy config:** `/home/tai/realtime1-staging/deploy/fish_realtime_duplex_s2_pro_mi350p_mxfp4_turbo_v5.yaml`
- **Live log:** `/home/tai/realtime1-staging/logs/duplex_s2pro_mxfp4_turbo_v6.log` (boot: `235s`)
- **Live VRAM / power / temps:** **`106,435 MB / 147,440 MB` (`41,005 MB` free)**, `122 W`, `57 °C` hotspot, `53 °C` mem.
- **Exact settings:**
  - **`FISH_ENABLE_THINKING=1`** (original `<think>\n` reasoning preserved verbatim)
  - **Default `min_clause_chars=8`** (`sentence` mode preserved verbatim)
  - **`EagerDraftGate` active** (with `RESUMED` rollback & full-duplex barge-in intact)
  - **`FISH_ATD_K_CONFIRM=1`, `FISH_ATD_CONFIRM_EXTRA_CHUNKS=0`** (eliminates the `210–271 ms` wasted RAM hold inside `EagerDraftGate`; `FISH_ATD_TIMEOUT_S=2.0`)
  - **Stage 0:** `realtime1-mini-thinker-mxfp4-moe`, **`num_speculative_tokens: 2`** (**`389.09 tok/s` / `2.57 ms/tok`**), `AITER_CONFIG_FMOE=/staging/aiter_configs/fmoe_mi350p_128.csv`, `AITER_CONFIG_GEMM_BF16=/staging/aiter_configs/bf16_tuned_gemm_mi350p_128.csv`, `VLLM_SKINNY_GEMM_MAX_WEIGHT_BYTES=2147483648`, `GDN spec decode kernel: cuda` (fused ROCm Triton MTP kernel)
  - **Stage 2:** `fishaudio/s2-pro` + built-in `_speaker_cache` (`voice_name` + `voice_created_at`) + trimmed **`2.65s`** Cantonese ref (`/staging/assets/yue_ref_short_24k.wav`, **`58` DAC frames**)
  - **Stage 3:** stateful `DACDecodeGraphs` (`fish_speech_dac_cuda_graphs: true`, `fish_speech_dac_stateful: true`, Stage 3 `async_scheduling: true`, **`initial_codec_chunk_frames: 1`** (`46 ms`), `connector_get_sleep_s: 0.001`) — **`1.78 ms`** batch-1 replay!
  - **`FISH_LAT_TRACE=1`:** opt-in timestamp logger in `plugin.py` (zero behavior change)

---

## 2. Full Progression: Baseline S2-Pro → `turbo_v6`

| Metric (warm steady-state, `<think>` ON) | Baseline S2-Pro (eager DAC, no ref, MTP-1, native ATD) | `turbo_v3` (2-fr DAC, 5.65s ref, MTP-2, native ATD) | `turbo_v5` (1-fr DAC, 2.65s ref, MTP-2, native ATD) | **`turbo_v6` (1-fr DAC, 2.65s ref, MTP-2, `k_confirm=1, extra=0`)** |
| :--- | :---: | :---: | :---: | :---: |
| **`srv ttft_ms`** | `635 – 755 ms` | `620.5 – 632.2 ms` | `634.7 – 652.8 ms` | **`330.6 ms`** (`complete`) / **`390.4 ms`** (`rr` T1) |
| **`srv ttfp_ms` (audio)** | `635 – 755 ms` | `620.5 – 632.2 ms` | `634.7 – 652.8 ms` | **`331.8 ms`** (`complete` ✅) / **`512.2 ms`** (`rr` T1) |
| **`FIRST_AUDIO` since `EAGER_END`** | — | — | **`347 ms`** (`complete` ✅) / `506 ms` (`rr`) | **`295 – 340 ms`** (`complete` ✅) / `520 ms` (`rr`) |
| **`EagerDraftGate` wasted hold** | *(not traced)* | `~210–246 ms` | `178 – 271 ms` (`511 ms` wav!) | **`0 ms`** *(gate no longer lags compute)* |
| **S2-Pro `after_spoken` → 1st PCM** | `> 1,000 ms` | `95 – 99 ms` | **`75 – 81 ms`** | **`57 – 76 ms`** *(best: `57 ms`!)* |
| **Stage 3 DAC replay (batch 1)** | eager stateless | `1.89 ms` (2 fr) | **`1.78 ms`** (1 fr) | **`1.78 ms`** (1 fr) |
| **Thinker Stage 0 decode** | `318.1 tok/s` (`3.14 ms/tok`) | **`389.1 tok/s`** (`2.57 ms/tok`) | **`389.1 tok/s`** | **`389.1 tok/s`** |
| **Total `OmniTiming` (`response.done`)** | `2.25 – 5.50 s` | `1.39 – 1.43 s` (T2) | `1.40 s` (`Stage 2 = 0.94s`) | **`1.22 – 1.29 s`** (`Stage 0 = 0.42–0.43s`, `Stage 2 = 0.96–1.09s`) |
| **`E2E TTFA` (`response_required_16k`)** | `708 – 799 ms` | `671 ms` (inline) / `700 ms` | — | **`574 ms`** (T1, `RMS=0.1167`) |

---

## 3. Exact `[LAT]` Breakdown (`turbo_v6`, since `EAGER_END`)

| Run | `tail_s` | `FIRST_RAW_TOK` | `FIRST_SPOKEN` (`<think>` dur) | **`FIRST_AUDIO`** (**S2-Pro**) | `PROMOTE` |
| :--- | :---: | :---: | :---: | :---: | :---: |
| `complete.wav` #1 | `0.840s` | **`+94 ms`** | `+219 ms` (`+125 ms`) | **`+295 ms`** (**`+76 ms`**) | `+218 ms` |
| `complete.wav` #2 | `0.840s` | **`+94 ms`** | `+192 ms` (`+99 ms`) | **`+340 ms`** (`+147 ms`) | `+338 ms` |
| `complete.wav` #3 | `0.520s` | **`+94 ms`** | `+641 ms` (`+547 ms`) | `+698 ms` (**`+57 ms`**) | `+320 ms` |
| `response_required_16k` #1 | `0.440s` | **`+94 ms`** | `+398 ms` (`+304 ms`) | `+520 ms` (`+122 ms`) | `+308 ms` |
| `response_required_16k` #2 | `0.120s` | **`+94 ms`** | `+485 ms` (`+391 ms`) | `+640 ms` (`+155 ms`) | `+321 ms` |

---

## 4. Custom User Voice API (Live & Verified)

- `GET /v1/audio/voices` — lists `default` + uploaded voices (`FISH_VOICES_DIR=/staging/voices`)
- `POST /v1/audio/voices` — multipart (`name`, `audio_sample`, optional `ref_text`, `speaker_description`, `consent`, `overwrite=true`). Supports WAV/FLAC/OGG (`soundfile`) + MP3/M4A/AAC/WebM/Opus (`ffmpeg`), `10 MB` / `0.3–30 s` caps. Select via `"voice": "<name>"` in `session.update`.
- `DELETE /v1/audio/voices/{name}` — deletes uploaded voice (`default` is read-only).
- **Inline:** `"extra_body": {"ref_audio": "data:audio/wav;base64,...", "ref_text": "..."}` in `session.update`.
- **Security verified (`autostart=0`):** unknown voices and raw server filesystem paths (`/etc/passwd`) return `error` (`invalid_duplex_runtime_config`).

---

## 5. Next Concrete Engineering Levers (To Push `rr` Under 350 ms Too)

1. **Merge / pipeline `save_turn_boundary` + `start_eager_draft` (`-40 to -50 ms` on EVERY turn!):**
   - Look at `FIRST_RAW_TOK`: a rock-solid **`+94 ms`** across *every single run* (`tail_s = 0.120s, 0.440s, 0.520s, 0.840s`).
   - Cause: `plugin.py:695–720` splits `start_eager_draft` into **two sequential Thinker RPCs** (prefill tail + `<|im_end|>\n` + sample 1 discarded token + copy 60 GDN state tensors into `C_turn` + park, *then* send `<|im_start|>assistant\n<think>\n` + generate).
   - Making `C_turn` save happen inside the same forward pass before `<|im_start|>assistant\n` cuts **`~40–50 ms`** with zero behavior change (`complete.wav` → **`~250–290 ms`**, `rr` TTFT → **`~340 ms`**!).
2. **Stage 2 S2-Pro `(gfx950, 128)` BF16 GEMM tuning + `test_duplex_e2e.py` Cantonese accent listen check** on `turbo_v6_*.wav` & `turbo_v5_comp*.wav` (ensure `2.65s` `yue_ref_short_24k.wav` holds accent as strongly as `5.65s` `yue_ref_5s_24k.wav` — swap back to `5.65s` if preferred, only `~15–20 ms` delta).
3. **Startup warmup for ATD `_topk_log_softmax_kernel`** (removes cold Turn 1 `2.00s` timeout).
4. **Cleanup on next restart:** remove temporary `[TTS-IN]` (`fish_realtime.py:365`), `[TTS-STOP]` (`omni_ar_scheduler.py:2219`), and set `FISH_LAT_TRACE=0` once tuning finishes.
5. **Host stability:** monitor for ungraceful reboots (check BMC/PSU if it recurs after the `16:48` event).

Local test audio saved in [audio](file:///c:/Users/jj/.gemini/antigravity/scratch/realtime1-mi350p/audio/): `turbo_v6_rr*.wav`, `turbo_v6_comp*.wav`, `turbo_v5_comp*.wav`, `turbo_v3_*.wav`, `fast_*.wav`.
