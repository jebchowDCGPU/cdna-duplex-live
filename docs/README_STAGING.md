# Realtime1-Mini + Qwen3-TTS Staging (`192.168.12.10`)

Everything is staged under `~/realtime1-staging/` without modifying your existing
`~/models` or `~/vllm_env`.

## Detected Host Environment
- **OS:** Ubuntu 24.04.4 LTS (192 threads, 251 GiB RAM)
- **ROCm:** 7.2.3 (`/opt/rocm-7.2.3`)
- **Existing Venv (`~/vllm_env`):** `torch 2.12.0+git6bbd260`, `vllm 0.28.0`, `quark 0.12.post1`, `transformers 5.17.0`, `safetensors 0.8.0`
- **Existing Docker image:** `vllm/vllm-openai-rocm:nightly`

## Staged Directory Layout
- `models/realtime1-mini-thinker` (`fishaudio/realtime1-mini-thinker`, ~72.4 GB BF16, `FishOmniModel`)
- `models/realtime1-mini-atd` (`fishaudio/realtime1-mini-atd`, ~9.8 GB)
- `models/Qwen3-TTS-12Hz-1.7B-Base` (~4.5 GB, 3s zero-shot voice cloning)
- `models/Qwen3-TTS-12Hz-1.7B-CustomVoice` (~4.5 GB, 9 built-in voices + emotion/style control)
- `models/Qwen3-TTS-Tokenizer-12Hz` (~0.7 GB, required audio codec)
- `repos/vllm-omni` (primary ROCm omni serving path)
- `repos/sglang-omni` (Fish reference serving path; check ROCm tracking status)
- `repos/apostate` (refusal-abliteration / Diode weight-editing tool, commit `a9fd2ee`)
- `repos/Qwen3-TTS` (official Qwen3-TTS code)
- `quant/quantize_mxfp4_moe.py` (AMD Quark 0.12.post1 `file2file_quantization` selective MXFP4 MoE script)
- `scripts/` (verification, quant wrapper, and launch starters)

## After You Plug In the MI350P (`gfx950`)

1. **Verify GPU & downloads:**
   ```bash
   rocminfo | grep gfx950
   ~/realtime1-staging/scripts/verify_staging.sh
   ```
   (If a download or clone was interrupted, just re-run `scripts/download_models.py` or `scripts/clone_repos.sh` — both resume/skip safely.)

2. **Install omni / TTS Python packages (without overwriting ROCm PyTorch!):**
   ```bash
   # Check vllm-omni & Qwen3-TTS deps cleanly:
   ~/vllm_env/bin/pip install --no-deps -e ~/realtime1-staging/repos/Qwen3-TTS
   ~/vllm_env/bin/pip install soundfile librosa
   # For vllm-omni (prefer a separate venv cloned from vllm_env or inspect pyproject.toml first):
   # ~/vllm_env/bin/pip install --no-deps -e ~/realtime1-staging/repos/vllm-omni
   ```

3. **Dry-run & run selective MXFP4 MoE quantization (AMD Quark 0.12.post1):**
   Only the 80 packed routed-expert tensors (`model.language_model.layers.{0..39}.mlp.experts.{gate_up_proj,down_proj}`)
   are quantized to OCP MXFP4 (and unfused into per-expert tensors matching Quark's `qwen3_5_moe` f2f layout).
   `audio_encoder.*`, `mtp.*` (all 256 unpacked MTP experts), `*.linear_attn.*`, `*.self_attn.*`,
   `*.shared_expert.*`, `*mlp.gate*`, embeddings, norms, and `lm_head` stay **BF16**.
   ```bash
   # Verify tensor match list:
   python3 ~/realtime1-staging/quant/quantize_mxfp4_moe.py --dry-run
   # Run quantization (default scheme=mxfp4; alternatives: mxfp4_weight_only, mxfp4_fp8):
   ~/realtime1-staging/scripts/run_quant_mxfp4.sh mxfp4
   ```

4. **If running Apostate (`repos/apostate`):**
   - Always run Apostate on the **BF16** checkpoint **FIRST**, verify benign quality & audio turns,
     and **only then** run `run_quant_mxfp4.sh` on the edited BF16 directory.
   - Install without replacing ROCm torch:
     ```bash
     ~/vllm_env/bin/pip install --no-deps -e ~/realtime1-staging/repos/apostate
     ~/vllm_env/bin/apostate doctor
     ```
   - Note: `realtime1-mini-thinker` uses custom `FishOmniModel` (`model_type: fish_omni`, no `auto_map`),
     so you may need to target/patch the `model.language_model` backbone inside `apostate` (its `moe_compat.py`
     already understands packed MoE and `shared_expert`).

5. **Serve the base / quantized Thinker with ROCm + AITER:**
   ```bash
   export VLLM_OMNI_TARGET_DEVICE=rocm
   export VLLM_ROCM_USE_AITER=1
   ~/realtime1-staging/scripts/start_thinker_vllm.sh
   ```
