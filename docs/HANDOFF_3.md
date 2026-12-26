# Handoff 3: Fish Audio Realtime1-Mini (MXFP4) + S2-Pro Tuned on MI350P (`192.168.12.10`)

Date: 2026-12-23  
Previous handoff: [HANDOFF_2.md](file:///C:/Users/jj/.gemini/antigravity/scratch/realtime1-mi350p/HANDOFF_2.md)  
Target host: `tai@192.168.12.10` (`gfx950`, 128 CUs, `147,440 MB` / `143.98 GiB` HBM3e, `~2.57 TB/s` copy BW / `~3.51 TB/s` `wvSplitK` peak BW)  
Live endpoint: **`ws://192.168.12.10:8091/v1/realtime?duplex=1&autostart=0`** (container `realtime1-omni`, **`{"status":"healthy"}`**)  
Voice API: **`http://192.168.12.10:8091/v1/audio/voices`** (`GET` / `POST` / `DELETE`)

---

## 1. Current Live State (`turbo_v3`)

- **Deploy config:** `/home/tai/realtime1-staging/deploy/fish_realtime_duplex_s2_pro_mi350p_mxfp4_turbo.yaml`
- **Live log:** `/home/tai/realtime1-staging/logs/duplex_s2pro_mxfp4_turbo_v3.log` (startup: `235s`)
- **Live VRAM / power / temps:** **`106,540 MB / 147,440 MB` (`40,900 MB` free)**, `121 W` idle, `53 °C` hotspot, `49 °C` mem.
- **Strictly behavior-neutral:**
  - **`FISH_ENABLE_THINKING=1`** (original `<think>\n` reasoning preserved verbatim)
  - **Default `min_clause_chars=8`** (`sentence` mode preserved verbatim)
  - **Native ATD defaults** (`k_confirm=2`, `confirm_extra_chunks=1`, `max_silent_chunks=6`, `FISH_ATD_TIMEOUT_S=2.0`)
  - **Stage 0:** `realtime1-mini-thinker-mxfp4-moe`, **`num_speculative_tokens: 2`**, `AITER_CONFIG_FMOE=/staging/aiter_configs/fmoe_mi350p_128.csv`, `AITER_CONFIG_GEMM_BF16=/staging/aiter_configs/bf16_tuned_gemm_mi350p_128.csv`, `VLLM_SKINNY_GEMM_MAX_WEIGHT_BYTES=2147483648`, `GDN spec decode kernel: cuda` (fused ROCm Triton MTP kernel).
  - **Stage 1:** `realtime1-mini-atd` (native defaults).
  - **Stage 2:** `fishaudio/s2-pro` SlowAR+FastAR + built-in `_speaker_cache` keyed by `(voice_name, voice_created_at)` + trimmed **`5.65s`** Cantonese reference clip (`/staging/assets/yue_ref_5s_24k.wav`, `122` DAC frames — removed `1.75s` dead leading air from `yue_ref_24k.wav`).
  - **Stage 3:** `fishaudio/s2-pro` stateful `DACDecodeGraphs` (`fish_speech_dac_cuda_graphs: true`, `fish_speech_dac_stateful: true`, Stage 3 `async_scheduling: true`, **`initial_codec_chunk_frames: 2`** (~92 ms), `connector_get_sleep_s: 0.001`) — **`1.89 ms`** (2 fr) / **`3.93 ms`** (25 fr) batch-1 replay on MI350P ROCm.

> [!WARNING]
> **Power/reboot note:** During this session the MI350P host experienced an ungraceful reboot at `16:48` (no kernel panic, OOM, or `amdgpu` error in `journalctl -b -1`). Prior ungraceful boots also appeared on Dec 22 (`16:06`, `22:33`). Worth checking PSU / power rail if it recurs.

---

## 2. Custom User Voice API (Live & Verified)

Users can supply their own voice in **two** ways (safe by design: raw server filesystem paths over WebSocket are rejected):

1. **Upload once, select by name (recommended):**
   - `GET /v1/audio/voices` — lists `default` (backed by `FISH_TTS_REF_AUDIO`) plus all uploaded voices under `FISH_VOICES_DIR=/staging/voices`.
   - `POST /v1/audio/voices` (multipart: `name`, `audio_sample`, optional `ref_text`, optional `speaker_description`, optional `consent`, optional `overwrite=true`) — accepts WAV/FLAC/OGG via `soundfile` and MP3/M4A/AAC/WebM/Opus via `ffmpeg`, caps size (`10 MB`) and duration (`0.3–30.0 s`), resamples `> 44.1 kHz` to `44.1 kHz` mono PCM16 WAV, persists atomically.
   - `DELETE /v1/audio/voices/{name}` — deletes uploaded voice (`default` is read-only).
   - Connect with `session.update` → `"voice": "<name>"`.
2. **Inline per-session base64 data URI:**
   - Pass `"extra_body": {"ref_audio": "data:audio/wav;base64,...", "ref_text": "..."}` in `session.update` (verified live: **`671 ms` E2E TTFA**, `RMS=0.0894`).

### New / Modified Files
- **New:** `vllm_omni/model_executor/models/fish_realtime/duplex/voice_registry.py`
- **Modified:** `vllm_omni/entrypoints/openai/api_server.py` (routes `/v1/audio/voices` `GET`/`POST`/`DELETE` to `FishVoiceRegistry` when `Omnispeech` is `None` and duplex serving is active; makes `consent` optional)
- **Modified:** `vllm_omni/model_executor/models/fish_realtime/duplex/plugin.py` (wires `voice_registry`, inline `data:audio/...;base64,...`, deterministic `voice_name` + `voice_created_at` so `fish_speech_slow_ar._speaker_cache` hits 100%, and optional `extra_body.enable_thinking` defaulting to `FISH_ENABLE_THINKING=1`)
- **Permanent AITER CSVs:**
  - `/home/tai/realtime1-staging/aiter_configs/fmoe_mi350p_128.csv` (`14` MXFP4 rows for `('gfx950', 128, tok, 2048, 512, 256, 8)`)
  - `/home/tai/realtime1-staging/aiter_configs/bf16_tuned_gemm_mi350p_128.csv` (`skinny sol2` rows for Stage 0 `M=1, 2, 4`)

---

## 3. Isolated `realtime1-mini-thinker` Decode Benchmarks (Thinking ON, Greedy, MI350P)

### MXFP4 MoE CUDA-Graph Sweep (`2048, 512, 256, 8`, `min_cos = 0.999342`)
| Batch (`tok`) | Untuned (`µs/L`) | Tuned `mxmoe_16` (`µs/L`) | 40-Layer Total | Speedup |
| :---: | :---: | :---: | :---: | :---: |
| `1` | `22.31` | **`9.12`** (`unsorted_128x128_nt`) | `0.36 ms` | **`2.45×`** |
| `2` | `27.13` | **`11.46`** (`unsorted_128x128`) | `0.46 ms` | **`2.37×`** |
| `3` | — | **`16.38`** (`unsorted_128x128`) | `0.66 ms` | — |
| `4` | `34.48` | **`19.47`** (`unsorted_128x128`) | `0.78 ms` | **`1.77×`** |
| `8` | `45.73` | **`33.45`** (`unsorted_128x128`) | `1.34 ms` | **`1.37×`** |
| `16` | `68.06` | **`56.69`** (`xcd2_128x256`) | `2.27 ms` | **`1.20×`** |
| `32` | `97.43` | **`89.18`** (`xcd2_128x256`) | `3.57 ms` | **`1.09×`** |
| `64` | `131.81` | **`112.86`** (`xcd4_unsorted`) | `4.51 ms` | **`1.17×`** |
| `128` | `152.70` | **`129.67`** (`xcd4_unsorted`) | `5.19 ms` | **`1.18×`** |

### Stage 0 Dense BF16 GEMMs (`M=1`, CUDA-Graph)
- `torch` default total: `2.72 ms` → `vllm._custom_ops.wvSplitK` (`cu=128`): **`2.30 ms`** (**`-0.41 ms`**, **`1.18×`**).
  - `qkv_gdn` (`12288×2048`, ×30): `20.0 → 16.1 µs` (`3.13 TB/s`)
  - `gdn_z` (`9216×2048`, ×30): `17.8 → 12.9 µs` (`2.93 TB/s`)
  - `gdn_out` / `attn_o` (`2048×4096`, ×40): `9.6 → 6.6 µs` (`2.53 TB/s`)
  - `lm_head` (`252288×2048`): `302.1 → 294.6 µs` (`3.51 TB/s` at `M=2`)

### Real-Model End-to-End Thinker Decode (`vllm.LLM`, 3 prompts × 192 tokens)
| Config | MTP `k` | Acceptance | Tok / step | `ms / tok` | **`tok / s`** | vs `base_mtp0` |
| :--- | :---: | :---: | :---: | :---: | :---: | :---: |
| `base_mtp0` (untuned) | `0` | — | `1.00` | `4.19 ms` | `238.90` | `1.00×` |
| `base_mtp1` (untuned) | `1` | `87.1%` | `1.87` | `3.14 ms` | `318.12` | `1.33×` |
| `base_mtp3` (untuned) | `3` | `47.7%` | `2.43` | `3.16 ms` | `316.23` | `1.32×` |
| `tuned_mtp0` | `0` | — | `1.00` | `3.65 ms` | `274.15` | `1.15×` |
| `tuned_mtp1` | `1` | `87.6%` | `1.88` | `2.81 ms` | `356.24` | `1.49×` |
| **`tuned_mtp2` ★** | **`2`** | **`73.3%`** | **`2.47`** | **`2.57 ms`** | **`389.09`** | **`1.63×`** |
| `tuned_mtp3` | `3` | `56.5%` | `2.70` | `2.71 ms` | `369.17` | `1.55×` |

---

## 4. Full 4-Stage Duplex E2E Results (`turbo_v3` vs Baseline S2-Pro)

| Metric (warm steady-state, thinking ON, native ATD) | Baseline S2-Pro (eager DAC, no ref, MTP-1) | **`turbo_v3` (DAC graphs, 5.65s ref + cache, MTP-2, tuned MoE/GEMM)** |
| :--- | :---: | :---: |
| **`srv ttft` / `ttfp`** | `635 – 755 ms` | **`620.5 – 632.2 ms`** |
| **`E2E TTFA` (`response_required_16k`)** | `708 – 799 ms` | **`671 ms`** (inline) / **`700 ms`** (default T2) |
| **`E2E TTFA` (`complete.wav`)** | `1,344 – 1,356 ms` | **`1,322 – 1,334 ms`** |
| **Stage 0 total turn** | `0.52 – 1.05 s` | **`0.49 – 0.81 s`** |
| **Stage 2 total TTS gen** | `1.57 – 3.30 s` | **`0.99 – 1.05 s`** (T2) — **`~2–3×` faster!** |
| **Total `OmniTiming` (`response.done`)** | `2.25 – 5.50 s` | **`1.39 – 1.43 s`** (T2) — **`~2–4×` faster!** |
| **Stage 3 DAC replay (batch 1)** | eager stateless | **`1.89 ms`** (2 fr) / **`3.93 ms`** (25 fr) |

New test audio saved in [audio](file:///c:/Users/jj/.gemini/antigravity/scratch/realtime1-mi350p/audio/): `turbo_v3_e2e_rr*.wav`, `turbo_v3_e2e_comp*.wav`, `turbo_v3_upload.wav`, `turbo_v3_inline.wav`, plus earlier `fast_*.wav`.

---

## 5. Remaining Optimization Ideas (Next Session)

1. **S2-Pro Stage 2 (`0.99–3.40s` total):**
   - Tune `(gfx950, 128)` BF16 GEMMs for SlowAR (`N=6144/19456/2560, K=2560/4096/9728`) and test `initial_codec_chunk_frames: 1` (`46 ms`).
   - Add startup warmup for ATD `_topk_log_softmax_kernel` so cold Turn 1 never hits the `2.00s` timeout.
2. **Thinker Stage 0 (`389 tok/s` / `2.57 ms/tok`):**
   - Investigate AITER BF16 MTP draft head MoE (`QuantType.No` rows weren't matched — check `use_g1u1` flag) and small-M BF16 GEMM fusion (`qkv_gdn` + `gdn_z`, or `lm_head` MTP draft optimization).
   - Remove temporary `[TTS-IN]` (`fish_realtime.py:365`) and `[TTS-STOP]` (`omni_ar_scheduler.py:2219`) log lines on next restart.
3. **Host stability:** Watch for recurring ungraceful reboots (check BMC/PSU if it happens again).
4. **Optional voice cleanup:** `my_yue_demo` is currently persisted in `/staging/voices/` for testing — delete via `DELETE /v1/audio/voices/my_yue_demo` whenever ready.
