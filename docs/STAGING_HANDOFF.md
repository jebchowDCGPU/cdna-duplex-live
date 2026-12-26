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
