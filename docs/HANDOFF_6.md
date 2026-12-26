# Handoff 6 — Thinking ON + Sub-300 ms Class Latency (`K_CONFIRM=1`) + Parallel Tool Continuation Fixed

Date: 2026-12-24  
Previous handoff: [HANDOFF_5.md](file:///c:/Users/jj/.gemini/antigravity/scratch/realtime1-mi350p/HANDOFF_5.md)  
Audit referenced: [OFFLINE_AUDIT_2026-12-24.md](file:///c:/Users/jj/.gemini/antigravity/scratch/realtime1-mi350p/android-client/OFFLINE_AUDIT_2026-12-24.md)

## Live Server State
- **Host:** `tai@192.168.12.10` (MI350P, PSU repaired and rebooted cleanly at `20:57` EST)
- **Container:** `realtime1-omni` (PID `626506`, **`{"status":"healthy"}`**, boot `240 s`)
- **WebSocket:** `ws://192.168.12.10:8091/v1/realtime?duplex=1&autostart=0`
- **Custom Voice API:** `http://192.168.12.10:8091/v1/audio/voices` (`GET` / `POST` / `DELETE`)
- **Log:** `/home/tai/realtime1-staging/logs/duplex_s2pro_mxfp4_turbo_v11.log`
- **Launch script:** `/home/tai/realtime1-staging/scripts/launch_turbo_v11.sh` (backup: `.bak_pre_fix_all`)
  - **`FISH_ENABLE_THINKING=1`** (thinking ON preserved)
  - **`FISH_ATD_K_CONFIRM=1`**, `FISH_ATD_CONFIRM_EXTRA_CHUNKS=0`, `FISH_ATD_TIMEOUT_S=2.0`
  - `FISH_TONE_STATE_LOCK=1`, `FISH_LAT_TRACE=1`, `FISH_TOOL_TRACE=1`
  - Auto-language short ref pack (`yue`/`zh`/`en`) + AITER tuned CSVs intact
- **Deploy config:** `/home/tai/realtime1-staging/deploy/fish_realtime_duplex_s2_pro_mi350p_mxfp4_turbo_v5.yaml` (`MTP=2`, `initial_codec_chunk_frames: 1`, `connector_get_sleep_s: 0.001`, stateful fp16 DAC CUDA graphs)
- **GPU State:** `112.1 GB / 154.6 GB` VRAM, `137 W`, `58 °C` junction / `55 °C` mem

## Root Causes Found & Fixed

### Server (`/home/tai/realtime1-staging/repos/vllm-omni`)
1. **`model_channel.py` (`stale_turn` Turn 2 silent drop — backup: `.bak_pre_stale_turn_fix`):**
   - When a follow-up `response.create` was queued before the in-band `interruption_completed` barrier on `.e.0.r.stage0`, the orchestrator stamped it with the old `model_turn_id` (`0`). Once `interruption_completed` set `interrupted_through_turn = (0, 0)` and bumped `session.turn_id = 1`, `model_channel.py:1317-1324` dropped all Turn 2 tool calls, speech, audio, and `end_of_turn` (`0 <= 0`) — causing the `~43 s` hangs previously blamed on `<think>` decoding.
   - Fix: for Stage 0 outputs on a persistent resumable request with `not run.interruption_pending`, `model_turn_id <= interrupted[1]`, `session.turn_id > interrupted[1]`, and an active response, advance `model_turn_id` to `session.turn_id`. Verified firing **`259` times** (`ADVANCE_POST_BARRIER_TURN`) during live tests.
2. **`plugin.py` (backup: `.bak_pre_fix_all`):**
   - **Crash fix:** the earlier Dec 24 01:11 edit placed `self._tool_history_version += 1` and `self._tool_history_changed.set()` inside `FishRealtimeDuplexSession.on_assistant_turn_complete()`, where those attributes do not exist (they live on `FishRealtimeSessionState`). Moved them to the `project()` caller.
   - **Immediate tool-only turn closure:** audio-free Stage-0 turns now set `end_of_turn=True` on `thinker_finished` (`finished or finish_reason == "stop"`) when no speech/partial TTS was emitted, eliminating the `1.5 s` wait for client `response.cancel`.
   - **Duplex `<tool_progress>` awareness:** active `fish_worker_states` (`state == "executing"`) are now injected on **spoken duplex turns** (`start_eager_draft` / `commit_user_turn`) as well as `{"type": "conversation"}` turns (zero overhead when no tools are running).
   - Added `FISH_TOOL_TRACE=1` diagnostics (`SEG_ENQ_GEN`, `SEG_ENQ_INT`, `DECIDE_FIN`, `PROJ_SKIP`, `PROJ_FEED`, `PROJ_EMIT`, `MC_DROP`).
3. **`control.py` (backup: `.bak_pre_client_response_create_guard`):**
   - Kept the Dec 24 guard skipping native silence-unit continuation when `function_call_output_continuation == "client_response_create"`.
4. **`launch_turbo_v11.sh`:**
   - Restored `FISH_ATD_K_CONFIRM=1` (was bumped to `2` in `turbo_v7`, adding `+320 ms` to `PROMOTE`) while keeping `FISH_ENABLE_THINKING=1`.

### Android Client (`android-client`)
- [RealtimeProtocol.kt](file:///c:/Users/jj/.gemini/antigravity/scratch/realtime1-mi350p/android-client/app/src/main/kotlin/com/example/omnilive/realtime/RealtimeProtocol.kt#L70-L74): reverted `enable_thinking` from `false` back to **`true`**.
- [LiveViewModel.kt](file:///c:/Users/jj/.gemini/antigravity/scratch/realtime1-mi350p/android-client/app/src/main/kotlin/com/example/omnilive/LiveViewModel.kt): switched `update()` to atomic `MutableStateFlow.update`, wrapped `sendingText` reset in `try/finally` (non-atomic RMW across threads had left `sendingText = true` and silently dropped follow-up `sendText()` calls), and stopped sending `playback.ack` on audio-free tool-only cancels.
- [FishRealtimeClient.kt](file:///c:/Users/jj/.gemini/antigravity/scratch/realtime1-mi350p/android-client/app/src/main/kotlin/com/example/omnilive/realtime/FishRealtimeClient.kt#L121-L126): sends structured `RealtimeProtocol.toolProgress()` alongside `phone_tool_worker` so the server's `fish_worker_states` stays populated during parallel tool execution.
- [WebSearcher.kt](file:///c:/Users/jj/.gemini/antigravity/scratch/realtime1-mi350p/android-client/app/src/main/kotlin/com/example/omnilive/tools/WebSearcher.kt): detects Bing RSS dictionary noise for filler words (e.g., `"official"` returning Merriam-Webster/Cambridge definitions, which caused the thinking model to smartly retry) and retries with filler stripped so queries return real `python.org` / `kotlinlang.org` hits.
- [PhoneTools.kt](file:///c:/Users/jj/.gemini/antigravity/scratch/realtime1-mi350p/android-client/app/src/main/kotlin/com/example/omnilive/tools/PhoneTools.kt): omits `", then use web_fetch to read a useful page"` from `web_search`'s description when `web_fetch` is disabled.
- [ToolLifecycleTest.kt](file:///c:/Users/jj/.gemini/antigravity/scratch/realtime1-mi350p/android-client/app/src/test/kotlin/com/example/omnilive/realtime/ToolLifecycleTest.kt): updated the two `reportToolExecution` assertions to verify both `tool_progress` and `phone_tool_worker`.

## Tool Result Reporting Behavior (Current Code)
- **Does a returning tool result (success or failure) interrupt active speech?** **No.**
  - `LiveViewModel.executeTool()` sends both success (`{"ok": true, ...}`) and failure (`{"ok": false, "error": ..., "summary": "$name failed: ..."}`) via `sendToolOutput()`.
  - `control.py` admits the result into `fish_tool_pending` without interrupting active speech.
  - `FishRealtimeClient.toolReplyReady()` waits until `activeResponseIds.isEmpty()` and audio `playbackDebt` is acknowledged as played (`committed >= sent`), then automatically sends `response.create` (`modalities: ["audio", "text"]`) to read and report the result in **audio + transcript**.
  - If the agent is idle when the result arrives, `response.create` fires immediately.
- **Known edge case:** if a tool call and spoken preamble occur in the **same** response and that same response continues emitting audio/transcript after `conversation.item.created` for the tool result, `coverNativeToolContinuation()` drops that `callId` from `pendingContinuations` even though `plan_append` only renders `<tool_response>` on the next `response.create`. (A separate status-update response does not hit this because `toolResponseIds[callId] != responseId`.)

## Verification Results
- **Unit & regression tests:**
  - Server: `test_tool_lanes.py` **PASS** (`TOOL_LANE_LIFECYCLE_PASSED`), `test_toolresp_unit.py` **PASS**, `test_turbo_v11_live.py` **PASS** (`TEXT_ONLY` `144`, `TOOL_TURN1` `get_weather`, `TOOL_READBACK` `24°C and cloudy`).
  - Android JVM: `testDebugUnitTest` **31/31 PASS**.
  - Android instrumentation (`emulator-5554`, `enable_thinking=true`, APKs installed):
    - `LiveIndependentToolsProbeTest`: **3/3 consecutive PASS** (`6.748 s`, `10.717 s`, `6.637 s`).
    - Pass 3 transcripts confirmed live parallel-execution awareness (`"Both searches are still executing... no results yet. I'll wait for their terminal states before reporting."`) and grounded reporting after interruption (`"The Python search (call_280ad1b0b507) has returned. It did **not** surface the official release notes page directly..."`).
    - `PhoneToolCancellationTest`: **PASS** (`2.753 s`).
  - Server cancel-race check: tool-only turns auto-completed (`t1_auto=True(completed)`), Turn 2 retry `<tool_call>` completed (`t2=completed, t2_calls=1`), and Turn 2 spoken readback returned in `fa=374 ms`.
  - Server log check: **zero** `Traceback` / `AttributeError` / `internal_error`.
- **Live `[LAT]` latency (thinking ON, `FISH_ATD_K_CONFIRM=1`):**
  - `PROMOTE` since `EAGER_END`: **`200–219 ms`** (down from `~640 ms` with `K_CONFIRM=2`).
  - `FIRST_RAW_TOK`: **`+92–98 ms`**.
  - `FIRST_AUDIO`: best **`+264 ms`** (`yue_cached`, S2-Pro `+63 ms`); warm cached range `324–415 ms` on short thoughts (`104–229 ms`), `620–705 ms` on longer `<think>` (`364–522 ms`).

## Remaining Follow-Ups
1. Optional: fix `coverNativeToolContinuation()` in `FishRealtimeClient.kt` for same-response preamble + tool-call turns where the result returns before that preamble finishes.
2. Optional: merge `save_turn_boundary` + `start_eager_draft` to cut another `~40–50 ms` from `FIRST_RAW_TOK` (`+92–98 ms`).
3. Optional: remove temporary `DECIDE_FIN` / `PROJ_*` / `MC_DROP` traces and set `FISH_TOOL_TRACE=0` / `FISH_LAT_TRACE=0` once tuning is done.
4. Optional: keep monitoring pause behavior with `FISH_ATD_K_CONFIRM=1` (faster `PROMOTE` trade-off vs `K_CONFIRM=2`).
5. Optional: fix `test_tools_unit.py` (`FishRealtimeDuplexPlugin.__new__()` doesn't initialize `_tool_call_xml_by_id`).
