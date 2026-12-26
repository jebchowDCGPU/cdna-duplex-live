# Offline audit: why accepted tool results never produce a report

**Date:** 2026-12-24  
**Scope:** offline only. The MI350P host (`192.168.12.10`) was unreachable
(`No route to host`), so nothing here is live-validated. Everything below is
either (a) read from the device logs and the local staging copies, or (b)
executed locally against the real staging plugin/router source.

**Working assumption (per user):** Realtime1-Mini understands context and acts
on it. The audit therefore looked for a reason the model never *receives* the
result, not for a prompting problem.

## 1. Root cause

The model is never shown the tool result on the path the server uses after
accepting it. The deadlock has two locked halves.

### Server half: native continuation cannot carry a result

`control.py::_on_function_call_output` admits the result into
`runtime_config["fish_tool_pending"]`, then spawns
`model.maybe_continue_response(...)`. That appends a **silence unit** to the
active request to keep the model generating. But in `plugin.py::plan_append`
the pending results are rendered into the prompt only inside

```python
if public_payload.get("type") == "conversation" and len(public_payload) == 1:
    ...
    raw_pending = runtime_config.get("fish_tool_pending")
```

and the silence unit is `{"type": "audio", "audio": <pcm>, "format":
"pcm_f32le", ...}` (the base-class default; the Fish plugin does not override
`silence_unit_payload`). So the native continuation never renders the result.
Executed offline against the real staging plugin with an accepted result
`{"ok":true,"value":"GPT-5"}` for call `call_A`:

| Append payload | Prompt the model sees |
| --- | --- |
| `{"type": "conversation"}` (explicit `response.create`) | `...<\|im_start\|>assistant\n```\n<function=web_search>...</function>\n```<\|im_end\|>\n<\|im_start\|>user\n```\n{"ok":true,"value":"GPT-5"}\n```<\|im_end\|>\n<\|im_start\|>assistant\n` |
| silence unit (native continuation) | `<\|im_start\|>user\n<\|audio_start\|><\|audio_pad\|><\|audio_end\|><\|im_end\|>\n<\|im_start\|>assistant\n\n` |

The plugin's own capability declaration already says which path is the real
one: `function_call_output_continuation="client_response_create"`.

### Server half: the original response cannot finish by itself

A tool-only turn produces no spoken text, so the TTS/DAC stages produce no
output. In `FishRealtimeDataPlane.project`, `end_of_turn` is
`finished and is_final_stage`, where `is_final_stage` means the **audio stage**.
No audio stage output → `end_of_turn` never fires → `response.done` is never
emitted for the response that issued the calls. The fallback that should bound
this (`_finish_bounded_auto_response` after 64 silence units ≈ 20 s) did not
fire in the failing run, which waited 45 s. The runner's silence scheduler
offers a concrete way for that chain to die: when a real input append (the
client's "phone tool context" message) supersedes a pending silence task, the
task returns `False`, and the **next** `_schedule_silence_continuation` awaits
that task, gets `False`, and returns without rescheduling
(`fish_session_runner.py` lines 3053–3069). With two results interleaved
with two context messages, the second result's continuation is dropped and
nothing re-arms it.

### Client half: the explicit path waits for a slot that never frees

`FishRealtimeClient.toolReplyReady()` requires `activeResponseIds.isEmpty()`.
Because the original response never receives `response.done`, the queued
`pendingContinuations` never drain and no `response.create` is ever sent.
Device log `device-live-native-tool-continuation.log`: both
`function_call_output` items are accepted (`conversation.item.created`,
seq 39–41 and 45–47), then "queued for a free response slot", then nothing —
no `response.done`, no second `response.created`, zero audio deltas.

### Why the earlier "response-release" experiment failed

That experiment forced `response.cancel` on the tool-only response and then
`response.create`. It was the right idea: the log shows the model started
answering (36 transcript deltas). It died at seq 94 with
`runtime_append_failed: duplex append reservation is stale`.
`engine_session.commit_append` rejects when any of `(accepted_fence,
input_seq, input_turn_seq, _append_turn_key)` changed between
`prepare_append` and `commit_append`. In `model_channel._append_via_data_plane`
there are two `await`s in that window (`prepare_append_plan`, `stage_port.submit`).
The native silence continuation spawned on result acceptance is a second
append producer racing inside that window (and `complete_model_turn` /
cancel-fence updates move the fence there too). The cancellation did not cause
the error; the concurrent producer the server itself spawned did.

## 2. Changes made

### Android client (`FishRealtimeClient.kt`) — tested offline, 31/31 JVM tests

1. **Release the audio-free tool-only response after result acceptance.**
   When the server admits a `function_call_output` (`conversation.item.created`
   for the output), and the owning response is still active and has produced
   **no audio and no transcript**, the client waits a 1.5 s grace period for a
   native continuation and then sends `response.cancel` for that response
   once. The existing queue then sends `response.create` on `response.done`,
   which is the path that renders the result. This replaces the removed
   "cancel 120 ms after arguments complete" approach: it triggers on proven
   acceptance rather than on a timer after arguments, so the result is in
   `fish_tool_pending` before the explicit continuation is opened.
   Native continuation is still honoured: if the owning response produces
   audio or a transcript first, `coverNativeToolContinuation` runs as before
   and nothing is cancelled.
2. **`dispatchTool()` name-ordering hole (handoff §3).** The call is no longer
   marked executed before its name is known, an empty name is never stored,
   and a late name-bearing `output_item` event dispatches the call.

### Server staging copy (`C:\Users\jj\AppData\Local\Temp\opencode\fish_session_control.py`)

`_on_function_call_output` now spawns the native continuation only when the
plugin's contract is **not** `client_response_create` (checked with
`getattr(..., None)` so an older capabilities object is unaffected). For this
plugin the client owns the continuation, which also removes the second append
producer behind the stale-reservation error. Syntax-checked only; **not
live-validated**.

### Tests

- `ToolLifecycleTest.kt` +3: the live failure (accepted result, server never
  completes the response → exactly one cancel, then one `response.create`, no
  `function_call.cancel`, never cancelled twice); a response that already spoke
  is kept; arguments-before-name is deferred, not lost. Mutation-checked:
  disabling the release trigger makes the new test fail.
- `audit/server_harness/` (in `/home/jebc/Full-dup`): a stub `vllm_omni`
  package that lets the **real** staging `plugin.py` / `output_router.py`
  import and run offline. `test_tool_lanes.py` ports `TOOL_LANE_TESTS.py`
  1:1 (passes) and adds 4 checks pinning the contract above.

## 3. Evidence

| Check | Result |
| --- | --- |
| JVM `testDebugUnitTest` (Windows Gradle, offline) | **31 tests, 0 failures** (was 28) |
| Python harness: `TOOL_LANE_TESTS.py` logic on real staging plugin | pass |
| Python harness: explicit conversation payload renders result; silence payload does not; each result once; capability is `client_response_create` | 4/4 pass |
| Live probe `LiveIndependentToolsProbeTest` | **pass** — 2 consecutive runs after the thinking change (9.232 s, 10.158 s) |
| Instrumentation `PhoneToolCancellationTest` | pass (3.179 s) |

### Live validation (2026-12-24 evening, server restarted)

The host had been shut down at 01:33 and the container was `Exited (137)`
18 h later. It was started again with `docker start realtime1-omni` +
`scripts/launch_turbo_v11.sh` (after the control.py guard was applied). The
host then crashed ~19:14 during the first model load (journal ends abruptly;
no OOM/panic logged) and came back at 19:44; the second launch succeeded.

Observed after the client release change, with the server guard in place:

- Server trace shows the explicit continuation working:
  `RESPONSE_CREATE_COMMAND active_response=None` → `TOOL_CONTINUATION_DISPATCH`
  → `MODEL_PROMPT … calls=['call_…','call_…'] prompt_chars=6165`, and the
  prompt contains the assistant's two `<tool_call>` blocks plus both
  `<tool_response>` blocks with the real results.
- Client: `Released audio-free tool response … cancel_sent=true` →
  `response.done(cancelled)` → `Continuation sent=true for 2 completed
  call(s), user=true`.
- **Thinking was the remaining blocker.** With `FISH_ENABLE_THINKING=1`
  (server default), 3 of 4 probe runs spent ~43 s decoding inside `<think>`
  (stage 0 `max_tokens: 2048`; no transcript) and the probe's 45 s
  "assistant narration" gate expired. One run (prompt 6165 vs 6243 chars)
  answered in 6.49 s. This is stochastic model behaviour, not a plumbing
  bug.
- Setting `enable_thinking=false` in the app's session `extra_body`
  (supported by `_apply_voice_and_thinking_to_cfg`) made the model answer
  directly: both subsequent probe runs passed end to end.
- Passing run report: the model correctly reported that both Bing RSS
  searches returned the same five dictionary pages for "official" and said
  no official Python/Kotlin release notes came back — no invented results,
  no extra searches, interruption did not cancel the workers.
- The run-3-only failure was the probe's final assertions losing evidence:
  `LiveViewModel` kept only the last 120 diagnostics, and a successful turn
  emits ~600 (mostly transcript/audio deltas). Buffer raised to 2000.

## 4. Not proven — do not read this as "fixed"

- The end-to-end report-back is now demonstrated live on the **emulator**
  (`emulator-5554`) over the LAN server. Still no physical-phone
  microphone/AEC/Bluetooth validation or cloned-voice check.
- The report-back succeeded with thinking **disabled**. Whether the user
  wants that trade-off (less reasoning, faster speech) is a product decision;
  with thinking on, the 45 s probe gate fails intermittently (~43 s
  `<think>`).
- The 1.5 s release grace period is a heuristic; with thinking enabled the
  owning response produced no output at all, so a real native continuation
  was never observed live. The passing runs had no native continuation either
  (the client's cancel is what freed the slot).
- Framework reading used the October `vllm_omni` copy under
  `/home/jebc/paiton-vllm-plugin/.scratch/` because the December framework is
  only on the unreachable host. The live `maybe_continue_response` was checked
  and adds an early exit for `finished_segment`; the client now owns the
  continuation so that path is not used for this plugin.
- The control.py guard is live on the server now; its backup is
  `control.py.bak_pre_client_response_create_guard`.

## 5. Recommended follow-ups

1. Decide the thinking policy. Options: keep `enable_thinking=false` for this
   app (current), or restore thinking and raise the probe's narration budget
   / accept ~40 s think turns. Do not leave both unstated.
2. Decide the long-term contract. Either keep `client_response_create` and
   remove the native spawn for this plugin (as staged), or make native
   continuation real by rendering `fish_tool_pending` for silence payloads
   too. Do not keep both half-implemented.
3. `coverNativeToolContinuation` assumes that any output on the owning
   response after acceptance means the result was consumed. Given the prompt
   evidence above, that assumption is false for this plugin today; it was left
   in place deliberately (minimal change) but should be revisited after step 1.
4. The stale-reservation race itself is a framework defect independent of
   tools: `prepare_append` → two `await`s → `commit_append` is not atomic
   against fence mutations. Worth a focused fix in `model_channel.py`.
5. Handoff gap still open: direct tool names are only applied in `plan_append`
   when a Fish session `state` exists; the fallback per-request router in
   `project()` has no `direct_tool_names`. Not the live blocker; documented.
6. The host crashed once during model load (19:14, journal abrupt, no OOM).
   Worth checking `journalctl`/hardware if it recurs.

## 6. Files

```text
android-client/app/src/main/kotlin/com/example/omnilive/realtime/FishRealtimeClient.kt   (modified)
android-client/app/src/main/kotlin/com/example/omnilive/realtime/RealtimeProtocol.kt      (enable_thinking=false)
android-client/app/src/main/kotlin/com/example/omnilive/LiveViewModel.kt                 (diagnostics cap 2000)
android-client/app/src/test/kotlin/com/example/omnilive/realtime/ToolLifecycleTest.kt    (modified, +3 tests)
android-client/OFFLINE_AUDIT_2026-12-24.md                                              (this file)
/home/tai/realtime1-staging/repos/vllm-omni/vllm_omni/engine/duplex/session/control.py      (live, guard applied)
/home/tai/realtime1-staging/repos/vllm-omni/vllm_omni/engine/duplex/session/control.py.bak_pre_client_response_create_guard (backup)
/home/jebc/Full-dup/audit/server_harness/                                              (new: offline Python harness)
/home/jebc/Full-dup/audit/logs/                                                        (device logs converted from UTF-16)
/home/jebc/Full-dup/audit/live/                                                        (probe logcats, incl. the two passing runs)
```

Nothing has been committed or pushed.

---

## 7. Resolution update (2026-12-24 night — see [HANDOFF_6.md](../HANDOFF_6.md))

Live root-cause debugging after the PSU repair corrected two findings above:

1. **The `~43 s` hangs with `enable_thinking=true` were NOT `<think>` hitting `max_tokens: 2048`.** They were caused by:
   - `model_channel.py:1317-1324` (`stale_turn`) silently dropping all Turn 2 outputs (`result_turn 0 <= interrupted_through_turn 0`) when a follow-up `response.create` was queued before the in-band `interruption_completed` barrier on `.e.0.r.stage0`.
   - `WebSearcher.kt` returning Merriam-Webster/Cambridge dictionary definitions for Bing RSS queries containing `"official"`, causing the thinking model to smartly emit retry `<tool_call>` queries instead of reporting garbage.
   - `LiveViewModel.kt` doing non-atomic `_state.value = _state.value.change()` across threads, leaving `sendingText = true` and dropping follow-up `sendText()` calls.
   - A Dec 24 01:11 server regression calling `self._tool_history_version` / `self._tool_history_changed` on `FishRealtimeDuplexSession` instead of `FishRealtimeSessionState` (fixed in `plugin.py`).
2. **`enable_thinking=false` in `RealtimeProtocol.kt` has been reverted to `true`** and `FISH_ATD_K_CONFIRM=1` restored on the server. With the fixes in [HANDOFF_6.md](../HANDOFF_6.md), `LiveIndependentToolsProbeTest` passed **3/3 consecutive runs** (`6.748 s`, `10.717 s`, `6.637 s`) with thinking ON, `PROMOTE = 200–219 ms`, and best `FIRST_AUDIO = +264 ms`.
3. **Tool-result reporting:** returning tool results (success or failure) do **not** interrupt active speech; the client waits for active playback to drain (`toolReplyReady()`), then automatically sends `response.create` (`modalities: ["audio", "text"]`) to speak the result. See `HANDOFF_6.md` for the `coverNativeToolContinuation()` same-response edge case.
