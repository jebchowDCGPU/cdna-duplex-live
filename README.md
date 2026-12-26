# cdna-duplex-live

End-to-end full-duplex voice and tool stack targeting AMD Instinct CDNA (MI350P) hardware — wrapping Qwen 35B-A3B-class / Realtime1-style full-duplex omni models with a low-latency server runtime patchset, deployment configs, quantization/benchmark scripts, and an Android companion client.

## Repository Layout

```text
cdna-duplex-live/
├── android-client/          # Kotlin + Jetpack Compose Android full-duplex voice & tool client
├── server/
│   ├── patches/             # Runtime patchset + new voice_registry.py (Apache-2.0; see NOTICE)
│   ├── deploy/              # YAML deploy configs (active: fish_realtime_duplex_s2_pro_mi350p_mxfp4_turbo_v5.yaml)
│   ├── scripts/             # Launch, quantization, benchmark, and live test scripts
│   ├── quant/               # MXFP4 MoE quantization helper + index snapshot
│   └── aiter_configs/       # Tuned AITER CSV config (fmoe_mi350p_128.csv)
├── docs/                    # Engineering handoffs (HANDOFF.md .. HANDOFF_6.md, staging notes)
└── LICENSE                  # MIT (see server/patches/NOTICE for Apache-2.0 server patchset)
```

## Intentionally Excluded from This Public Repo

- Model weights, `.venv/`, caches, and server logs
- Voice samples and reference audio clips (`voices/`, `assets/`)
- Debug audio WAV fixtures (`android-client/app/src/debug/assets/*.wav`)
- Compiled APKs (`*.apk`) and local build artifacts

To run the Android audio-replay debug probes, supply your own 16 kHz mono PCM WAV fixtures under `android-client/app/src/debug/assets/`.

## Quick Start

### 1. Apply the Server Patchset

Clone upstream `vllm-project/vllm-omni` at the base commit recorded in [`server/patches/BASE_COMMIT.txt`](server/patches/BASE_COMMIT.txt), apply the patch, and copy the new `voice_registry.py` module:

```bash
git clone https://github.com/vllm-project/vllm-omni.git duplex-runtime
cd duplex-runtime
git checkout 9729d9fae43c8e4f894f32b08c5ffefe1cc20319
git apply /path/to/cdna-duplex-live/server/patches/mi350p-duplex-runtime.patch
cp /path/to/cdna-duplex-live/server/patches/untracked/vllm_omni/model_executor/models/fish_realtime/duplex/voice_registry.py \
   vllm_omni/model_executor/models/fish_realtime/duplex/voice_registry.py
```

Key deployment files:
- Active launch script: [`server/scripts/launch_turbo_v11.sh`](server/scripts/launch_turbo_v11.sh)
- Active deploy config: [`server/deploy/fish_realtime_duplex_s2_pro_mi350p_mxfp4_turbo_v5.yaml`](server/deploy/fish_realtime_duplex_s2_pro_mi350p_mxfp4_turbo_v5.yaml)
- Quantization helper: [`server/quant/quantize_mxfp4_moe.py`](server/quant/quantize_mxfp4_moe.py)

> **Note:** `launch_turbo_v11.sh` references `bf16_tuned_gemm_mi350p_128.csv`, which was not present on the staging host when these artifacts were collected. Regenerate it with `server/scripts/sweep_bf16_gemm_128_v2.py` or remove `AITER_CONFIG_GEMM_BF16` from the launch script before launching.

### 2. Build the Android Client

```bash
cd android-client
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
```

See [`android-client/README.md`](android-client/README.md), [`android-client/FRONTEND.md`](android-client/FRONTEND.md), and [`android-client/docs/LIVE2D_PLAN.md`](android-client/docs/LIVE2D_PLAN.md) for client architecture, tools (calculator, web search/fetch, isolated Python sandbox, device helpers), and artwork notes.

> **Note:** `android-client/app/build.gradle.kts` keeps `applicationId = "ai.vllm.fishlive"` for backwards compatibility with existing installs and instrumentation test commands.

## Known Issues

- **Server checkpoint restore error:** Under rapid barge-in / replayed-audio interruption on Stage 0, the server can emit `runtime_data_plane_stream_failed: Cannot restore checkpoint ... in status FINISHED_LENGTH_CAPPED; request must be parked in WAITING_FOR_STREAMING_REQ` and close the session.
- **Client interruption policy:** `FishRealtimeClient` currently interrupts local playback on `input_audio_buffer.speech_started` even when the server's `overlap.decision` chooses `listen`. On noisy speakerphone setups, following `overlap.decision` / `output_audio_buffer.cleared` instead would avoid premature cutoffs.

## License

- Original code, deploy configs, scripts, Android client, and documentation: **MIT** ([`LICENSE`](LICENSE)).
- Server patchset and `voice_registry.py` derived from `vllm-project/vllm-omni`: **Apache-2.0** ([`server/patches/NOTICE`](server/patches/NOTICE)).
- Character/background artwork in `android-client/app/src/main/res/drawable-nodpi/` is subject to separate rights terms noted in [`android-client/docs/LIVE2D_PLAN.md`](android-client/docs/LIVE2D_PLAN.md).
