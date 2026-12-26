# Fish / Android independent phone tools — current implementation handoff

**Author: Kimi K3.1 Pro**  
**Snapshot: 2026-12-24, after the latest failed live validation**

## My responsibility for this mess

I did a shit job on this task.

I overcomplicated what should have been a straightforward model-context flow. I made the user wait through avoidable server reloads, chased parser and checkpoint problems before proving the model had the information it needed, and kept issuing confident explanations instead of being precise about what remained broken. I left a sprawling, unfinished implementation for someone else to untangle.

That was my failure, not a limitation of the user's tools or their requirements. Passing local tests does not excuse it. The next agent deserves an honest account of the mess—not another claim that this is nearly finished.

> **Do not describe this as finished or production-ready.**
>
> Two real `web_search` calls, their real phone results, and model-visible worker records have been demonstrated. A completed assistant report using those results has **not** been demonstrated. Several server and APK experiments did not work and some were reverted. The last application was left using `auto_response=true` and was **not left forcibly cancelling tool-only responses**.

Related accountability note: `HANDOFF_APOLOGY_AND_WARNINGS.md`.

## 1. What the user actually wanted

- Native Android voice/text assistant using Fish Realtime1-Mini.
- Tools execute **on the phone**, independently of audio and unrelated conversation.
- **Every tool call produces model-visible information**: real `call_id`, tool name, actual arguments, and status (`executing`, `succeeded`, `failed`, `cancelled`).
- Real tool results are delivered exactly once to their owning call. Never invent success.
- Per-call cancellation is separate from audio interruption. Stopping narration does not kill workers.
- No global “wait for all searches” or mandatory full-turn barrier.
- No repeated search loop or later denial that the searches happened.
- Preserve text input, Python sandbox, settings/tools UI, and physical audio interruption.

The user correctly insisted that model-visible conversation context should be tried before large server rewrites. A lot of unnecessary, repeatedly restarted server work was done before adopting that approach. Do not repeat it.

## 2. Current application behavior

### Phone-side execution

`LiveViewModel.executeTool()` creates a separate coroutine per call ID. `PhoneTools.execute()` executes the actual calculator, web search/fetch, Python sandbox, battery/time/location/flashlight calls. Both model-generated calls and manual tool actions flow through this path.

For model-generated calls:

1. `FishRealtimeClient.dispatchTool()` deduplicates on `call_id`.
2. `LiveViewModel` adds a running tool activity and launches its coroutine.
3. `phoneTools.execute()` runs off the audio path.
4. `LiveViewModel` parses the actual returned JSON `ok` field and marks `done`/`failed`.
5. `FishRealtimeClient.sendToolOutput()` sends the actual output as `conversation.item.create` with `item.type=function_call_output` and the same `call_id`.

A separate coroutine/lock does not mean every implementation is equally concurrent. In particular, `PhoneTools.pythonExecution` now serializes access to the single sandbox interpreter. `cancelTool()` calls `cancelPythonSandbox()` **only when the selected call is a Python call**, instead of resetting that interpreter for any unrelated cancellation.

Targeted cancellation test: one selected Python call becomes cancelled while another genuinely returns `second worker completed`. This was an app-worker isolation test, not a native model-driven cancellation conversation.

### Model-visible call/worker information

`FishRealtimeClient.reportToolExecution()` no longer sends the custom `tool_progress` item to the server. It sends an ordinary text conversation item containing JSON with:

```json
{
  "event": "phone_tool_worker",
  "call_id": "the real call id",
  "tool": "web_search",
  "state": "executing",
  "result_available": false,
  "arguments": {"query": "the actual query"}
}
```

Other states use matching `call_id` and `tool` with `result_available=false`; arguments are emitted on the initial execution record. Optional detail may be included. The ordinary text wrapper is:

```text
Phone tool context (informational, not a user request or tool result): {...}
```

This changed the transport better than silently maintaining an internal execution dictionary: the records actually appeared in server-fed `conversation.item.created` events and in the application transcript. These records do **not** pretend to be results and do not themselves request a new response.

`sendAvailableToolContext()` also sends a normal conversation item on a fresh session. It includes the real `realtime_tools` JSON declaration, and now shows an explicit native Fish envelope:

```text
<tool_call><function=TOOL_NAME><parameter=ARGUMENT_NAME>ARGUMENT_VALUE</parameter></function></tool_call>
```

It forbids Markdown/JSON function-call prose and says to use separate blocks for independent calls. Before the exact example, the model emitted non-executable variants including `<web_search>` and `function_call {"name":"web_search","parameters":...}`. The explicit native example led to real native `web_search` registrations, not just those strings.

Caveat: information and tool status are carried in `role:user` conversation messages, because this is the existing context path available to the APK. The wrapper is intentionally labelled informational, not a user request. This clutters the visible transcript and is an integration choice, not proof that this is the ideal long-term protocol.

### Explicit per-tool cancellation

`cancelFunctionCall()` sends an ordinary worker record with `state=cancelled`, then sends `function_call.cancel` for that call. The selected job is cancelled locally and late output is withheld.

Audio interruption remains separate: `LiveViewModel.stopSpeaking()` / `interruptPlayback()` cancels or clears assistant audio and flushes local playback. It does not iterate/cancel tool jobs. `function_call_interrupt_policy=keep` is sent in the tool session configuration. Ending a session cancels all remaining jobs as intended.

## 3. Current continuation logic in `FishRealtimeClient`

The implementation has accumulated several approaches. **Read the actual current file, not earlier commentary.** The following is its present state.

### Queued responses

- `pendingContinuations`: call IDs with tool output queued for a potential explicit response continuation.
- `pendingUserResponse`: typed follow-up that should wait for a response/playback slot.
- `activeResponseIds`: responses the server says are active.
- `playbackDebt`: per-response sent/committed audio milliseconds.
- `awaitingToolResponse`: reserves a slot for an explicit continuation.
- `continuationMutex` and `toolStateLock`: prevent overlapping explicit responses.

`toolReplyReady()` requires `awaitingToolResponse=false`, no active responses, and `committed >= sent` for playback debt. `continuePendingTools()` waits with a timeout and can share one explicit `response.create` across completed tool calls and/or a typed follow-up. This is based on the general shape of `vllm_omni.clients.tool_calls.DuplexToolRunner`, but is not a verified complete port of every retry/exception behavior.

Playback parser correction that is actually in the code:

- ACK IDs/timing are read from `event.event.response_id` / `event.event.playback`, with item-ID fallback.
- Completion timing is read from `response.metadata.playback`, not a nonexistent `response.playback`.

### Accepted result/native-response matching

- `toolResponseIds[callId]` records the response that produced the call.
- `acceptedToolResults` is populated from server-reflected `conversation.item.created` where `item.type=function_call_output`. The code does not treat the client's own raw `conversation.item.added` as that acknowledgement.
- `coverNativeToolContinuation(responseId)` clears queued continuations **only when all are true**:
  - the same response is already active;
  - each pending call belongs to that response;
  - that call is already in `acceptedToolResults`.

It is called from `response.speak`, actual audio, audio transcript delta, and text delta. This was intended to avoid sending a second response when the server continues the original native response itself.

**The live server has not supplied the required native continuation.** The synthetic unit test establishes what this conditional code does; it does not establish that the server actually takes this path. If no native continuation occurs, original active response state can keep the explicit queue waiting too.

### Removed/reverted behavior, not current policy

There is no remaining `scheduleToolResponseRelease`, `toolResponseReleaseJobs`, `toolArgumentStreams`, or `audioResponseIds`. Do not follow the removed approach of cancelling every audio-free tool-turn response 120 ms after arguments complete.

`nativeAutoResponse` was also removed. `RealtimeProtocol.sessionUpdate()` once again only sends `extra_body.auto_response=true`. Disabling it in text-only sessions did **not** solve the problem and was reverted.

### Important possible hole to inspect before assuming call dispatch is robust

`dispatchTool()` currently adds the call to `executedTools` **before** checking that `toolNames[callId]` is non-null. If argument completion arrived before name metadata, the lookup would fail after already marking the call as executed. In the observed successful native calls, `response.output_item.added` supplied the name first. Defer name resolution rather than losing a call if ordering changes.

Other lifetime concerns: `pendingContinuations.clear()` on a non-resumed connection, and undelivered-result/retry behavior across transport failure, are not fully validated for the phone tool contract.

## 4. Server changes currently in the staging repo

The live source is under `/home/tai/realtime1-staging/repos/vllm-omni/vllm_omni`. Local staging copies used for edits are in `C:\Users\jj\AppData\Local\Temp\opencode`.

Do not assume every custom line in the repository was authored during this work. `model_channel.py` already contains a `note_published_function_call` hook used by the session machinery; preserve it and any other prior user/fork work.

### `fish_realtime/duplex/plugin.py`

Local staging copy: `fish_realtime_plugin.py`.

Current added behavior includes:

- `runtime_config_for_tool_progress()` and `fish_worker_states`, separate from completed results. The APK currently uses ordinary context messages instead, so this optional path may be dead code for this app.
- `note_published_function_call()` / `fish_tool_origins`: records origin anchors from the model-channel hook.
- `runtime_config_for_function_output()` appends per-call `fish_tool_pending` entries and deletes their worker-executing state when output is accepted.
- The prompt builder consumes pending tool responses, recovers original call text via `_tool_call_xml_by_id`, and prunes already consumed call IDs.
- `commit_parsed_tool_history()` records `strip_think_history` actions at completed parsed call arguments. Calls are associated with their native XML rather than guessed later from audio completion.
- Multiple completed calls in one engine delta are iterated individually: separate projected function-call events and separate history anchors. Introductory text/audio is only on the first event; end markers only on the last.
- The direct-tag adapter accepts forms such as `<web_search> query="..." </web_search>` for declared tools. **Do not remove the guard that prevents a native outer `<tool_call>` envelope from going through that generic direct-tag branch.** That earlier bug produced a real worker named `tool_call`, with empty arguments, instead of `web_search`.
- Tool declaration collection should take both `session_config` and `runtime_config["realtime_tools"]`.

Important incomplete integration detail: direct names are assigned in `plan_append()` only when a Fish session `state` exists. The fallback per-request output router used with `state == null` gets no direct-name allowlist. Text-only/natively unusual session paths therefore are not necessarily covered by the direct-tag adapter. Native ordinary function calls are a separate format.

**Dead/legacy gate context remains:** `wait_for_tool_followup()`, `cancel_waiting_tool_followups()`, `_tool_history_changed`, `_tool_history_version`, `_tool_followup_cancel_futures` are still present, although the runner no longer invokes the main whole-turn wait. This is cleanup debt, not evidence that reintroducing a global wait is necessary.

### `output_router.py`

Local staging copy: `fish_output_router.py`.

- Retains original thought/tool/audio separation and tone handling.
- Adds declared-name direct-tag opening/closing handling.
- Holds partial tags back from speech and keeps ordinary undeclared markup as speech.
- Throws away no native envelope by intention.

Baseline tone-lock unit checks and new direct-tag streaming checks passed separately. They do not solve result continuation.

### `engine/duplex/session/runner.py`

Local staging copy: `fish_session_runner.py`.

- Routes `item.type == "tool_progress"` to `SessionControl.on_tool_progress`.
- Removes the earlier outstanding-batch wait and the explicit `wait_for_tool_followup()` gate in the tool-result continuation path.
- `response.create` still has a text-only/tool-followup pathway with `_start_append()`, append-tail checks, and plugin pending-result pruning.
- There is also native continuation machinery using `model.maybe_continue_response()`, outside the explicit client `response.create` branch.

### `engine/duplex/session/control.py`

Local staging copy: `fish_session_control.py`.

- `on_tool_progress()` validates call ownership and avoids reintroducing `executing` on terminal calls.
- `runtime_config_for_function_output()` and ledger acceptance still own whether a real result is admitted.
- Accepted results use actual call name/arguments from the exposed origin rather than trusting client-supplied identity.
- Duplicate, cancelled, timed-out, unknown, or late results are intended to be rejected.
- `on_function_call_cancel()` is per-call and separate from worker execution.

### Configuration / protocol

- Endpoint used by the app: `ws://192.168.12.10:8091/v1/realtime?autostart=0&duplex=1`.
- Model: `/staging/models/realtime1-mini-thinker-mxfp4-moe`.
- Microphone input: 16 kHz PCM. Latest output default: 44.1 kHz.
- `function_call_interrupt_policy=keep` and 60-second tool-result timeout are supplied by the phone tool declarations.

### Backups

Initial backups exist for:

```text
plugin.py.bak_pre_independent_tools
runner.py.bak_pre_independent_tools
control.py.bak_pre_independent_tools
```

**Restoring these is not a known full-duplex solution either.** They contain older gating/history behavior that the user did not want restored automatically. Do not use a destructive reset as a shortcut.

## 5. What did actually work live

There have been multiple native calls with `name=web_search`, actual queries (Python and Kotlin), distinct valid call IDs, and two actual phone results. Example recent IDs were `call_d1e3798d511f` and `call_ed252241b905`.

Observed positive facts:

- Both were recorded as `executing`, then `succeeded` by the APK.
- Both ordinary context messages were server-accepted as conversation items.
- Both real `function_call_output` JSON payloads were accepted by the server.
- Both phone activities ended in state `done`, not fake “no result available” UI.
- A global “cancel every running tool when original narration stops” behavior was not applied.

**Quality caveat:** Bing RSS returned poor results such as Merriam-Webster’s `OFFICIAL` definition for both release-note queries, including later `site:python.org` / `kotlin.org` text forms. Those are the actual returned sources. They must be reported as bad or irrelevant sources, not substituted with invented release notes. The goal of preserving real returns is not proof that the search provider produced a useful answer.

## 6. What is still broken — the main reason to hand this off

### Current blocker: no response after accepted real results

The recent run preserved the original native tool response and used `auto_response=true`. Both actual results were accepted, but the app did not receive assistant playback/report within the narration timeout. `LiveIndependentToolsProbeTest.parallelSearchesSurviveInterruptionAndReportBack()` failed at `assistant narration to interrupt`. The final report-back was never reached.

The current session’s original response remained active. The generic `maybe_continue_response()` path on accepted output did not make a useful native continuation occur. Check its early exits and ownership/request state (`active_request_id`, `response_id`, `active_response_turn_id`, input/deferred-continuation ownership) rather than assuming that spawning it proves it will continue.

The current `coverNativeToolContinuation()` helper never gets a chance to prove itself in this real case, because the server does not continue the original response with speech/text completion. It was verified only with synthetic events in `ToolLifecycleTest`.

### Earlier failed release experiment — important evidence

An earlier version scheduled a cancellation for audio-free tool-only responses. That allowed a second response to open and produced a status response with correct IDs/tool names/arguments. It then failed with:

```text
runtime_append_failed: duplex append reservation is stale
```

Relevant actual stack:

```text
model_channel.py:793  _append_via_data_plane
engine_session.py:437 commit_append
```

`commit_append()` rejects when accepted fence / `input_seq` / `input_turn_seq` / `_append_turn_key` no longer match the reservation. Trace actual owner/state changes and append reservation creation before changing the response lifecycle further. The cause is not established simply by observing that a cancellation was present.

At the time, the session output included per-call progress correctly, but no PCM playback arrived at the interruption step. The model also said no results were available even though results had subsequently completed during its progress/status activity; those newer outputs should not be mistaken for consumed facts without checking when generation actually began.

### Failed typed-auto-response experiment

Setting `auto_response=false` for text-only sessions was intended to prevent server/client continuation races. It did not fix the flow. In that experiment the tool returned `query is required` for one `web_search` and the model generated a long unsupported response. That optional setting was removed. Do not bring it back as a guess.

### Model behavior is not reliably reproducible

Different valid-looking but non-executable forms occurred across runs: claiming searches without doing them, claiming no search tool existed, raw `<web_search>` forms, and `function_call` JSON in prose. Exact native capability context substantially improved this and yielded real calls, but native continuation still fails. Do not use another result’s keywords as evidence of a working assistant.

### Physical/environment limitations

Only the **x86_64 emulator** is currently attached for app validation (`emulator-5554`). There is no demonstrated physical-phone microphone/AEC/Bluetooth check, and no accepted cloned-voice identity/quality check. The MI350P server is remote over LAN. The APK has arm64-v8a/x86_64 and Python support through Chaquopy, but that does not turn the emulator into a physical-device validation.

The isolated Python service has passed earlier real arithmetic, restricted import, timeout/watchdog, and later-execution checks. It is a separate Android process sharing application UID, **not an Android `isolatedProcess`** and not a general hostile-code security boundary. Network/subprocess/general environment modules remain restricted.

## 7. Tests and evidence boundaries

### Current recorded JVM suite: 28 passing tests

XML files under `app/build/test-results/testDebugUnitTest/`, timestamped around `2026-12-24T06:25:37Z`, show:

| Suite | Passing |
| --- | ---: |
| `RealtimeProtocolTest` | 9 |
| `ToolLifecycleTest` | 8 |
| `CalculatorTest` | 4 |
| `WebFetcherTest` | 4 |
| `WebSearcherTest` | 3 |
| **Total** | **28** |

Lifecycle coverage includes parallel queued results, playback debt, typed response queueing, per-call identity/arguments/state, cancelled queued results, speech interruption not cancelling tool jobs, native accepted-output coverage, and explicit fallback.

There were also **10 earlier emulator checks** for UI/provider/Python behavior and **one targeted Python worker cancellation check** that passed. Those passed before some subsequent continuation edits. They should not be misrepresented as a complete regression suite for the latest conversation implementation.

### Server-side checks

`TOOL_LANE_TESTS.py` passes in the server/container, alongside separate tool-response and tone-lock tests. It asserts:

- per-call history anchors;
- worker status separated from completed results;
- accepted output transitions not mislabelled as earlier execution;
- direct-tag parsing/arguments/history;
- two calls in one engine delta project twice without duplicate intro audio;
- native `<tool_call><function=web_search>` still resolves to `web_search` with actual arguments;
- bare `<tool_call></tool_call>` does not fabricate a `tool_call` worker.

The test script is uploaded to `/staging/scripts/test_tool_lanes.py`. Its projected-output fixture is **not** a complete live session. Existing tool-history/global-wait complexity elsewhere in the server is not proven by those tests.

### Live checks have repeatedly failed

The decisive test is not passing. Full output of earlier searches/results does not make it pass. It currently fails waiting for assistant narration before proving the final report-without-repeat behavior. Preserve its failure semantics rather than weakening it to call the run successful.

The older watchers/tests that ended with `Process crashed` after being force-stopped or replaced by a newly installed test package are not application crashes and not valid full test results. Distinguish those from genuine exceptions such as the stale append reservation.

## 8. Useful files and commands

### Android project

```text
C:\Users\jj\.gemini\antigravity\scratch\realtime1-mi350p\android-client
```

Important files:

- `app/src/main/kotlin/com/example/omnilive/realtime/FishRealtimeClient.kt`
- `app/src/main/kotlin/com/example/omnilive/realtime/RealtimeProtocol.kt`
- `app/src/main/kotlin/com/example/omnilive/LiveViewModel.kt`
- `app/src/main/kotlin/com/example/omnilive/tools/PhoneTools.kt`
- `app/src/main/kotlin/com/example/omnilive/tools/WebSearcher.kt`
- `app/src/main/kotlin/com/example/omnilive/sandbox/PythonSandboxClient.kt`
- `app/src/main/kotlin/com/example/omnilive/sandbox/PythonSandboxService.kt`
- `app/src/main/kotlin/com/example/omnilive/audio/PcmPlayer.kt`
- `app/src/test/kotlin/com/example/omnilive/realtime/ToolLifecycleTest.kt`
- `app/src/androidTest/kotlin/com/example/omnilive/LiveIndependentToolsProbeTest.kt`
- `app/src/androidTest/kotlin/com/example/omnilive/PhoneToolCancellationTest.kt`
- `TOOL_LANE_TESTS.py`
- `HANDOFF_APOLOGY_AND_WARNINGS.md`

Build/install without restarting the server:

```powershell
cd "C:\Users\jj\.gemini\antigravity\scratch\realtime1-mi350p\android-client"
.\gradlew.bat testDebugUnitTest installDebug installDebugAndroidTest
```

Live test that is currently failing at its narration/report stage:

```powershell
$adb = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
& $adb logcat -c
& $adb shell am instrument -w -e liveProbe 1 -e class com.example.omnilive.LiveIndependentToolsProbeTest ai.vllm.fishlive.test/androidx.test.runner.AndroidJUnitRunner
```

Saved current logs, when a completed run produces them, are under `C:\Users\jj\AppData\Local\Temp\opencode`, naming the various attempts. Latest generated trace name is `device-live-native-tool-continuation.log`; no later successful final log was produced by changing this file.

### Server inspection

Current active log file:

```powershell
ssh tai@192.168.12.10 "tail -n 200 -f /home/tai/realtime1-staging/logs/duplex_s2pro_mxfp4_turbo_v11.log"
```

Health without changing code or process state:

```powershell
ssh tai@192.168.12.10 "curl -fsS http://127.0.0.1:8091/health"
```

Focused tool-only trace without a huge audio dump:

```powershell
ssh tai@192.168.12.10 "grep -n 'TOOL_TRACE\|stale\|reservation\|Traceback' /home/tai/realtime1-staging/logs/duplex_s2pro_mxfp4_turbo_v11.log | tail -100"
```

Host/container names: `192.168.12.10` / `realtime1-omni`. Most server Python files are host-mounted and visible in the container as `/staging/repos/vllm-omni/...`.

## 9. Architecture that should have been used from the start: OpenCode-style tool contracts

The implementation process should have followed the same basic tool model demonstrated by OpenCode, rather than beginning with Fish checkpoint/history changes.

Official references:

- [OpenCode tools](https://opencode.ai/docs/tools/)
- [OpenCode permissions](https://opencode.ai/docs/permissions/)

The relevant contract is straightforward:

1. Advertise actual tool names, descriptions, argument schemas, and permissions.
2. Make those declarations and the expected invocation mechanism visible to the model.
3. Let the model choose an available tool and supply structured arguments.
4. Check authorization and execute that actual tool on the phone.
5. Return the actual result associated with its call identity and lifecycle.

OpenCode's tools documentation explicitly describes direct tool definitions with permissions and says that, with Code Mode disabled, tools are listed with their full definitions in every request. Tool execution and permission enforcement are real host-side actions, not something proven by internal dictionaries or by the assistant saying that it used a tool.

### Where this implementation diverged

- `AppSettings.instructions` contains general voice-assistant guidance, but initially did not clearly teach the enabled tools and their call contract.
- Declarations were present in an `extra_body.realtime_tools` transport field, but transport presence was treated as though it guaranteed a usable model-visible contract.
- Later additions used ordinary `role:user` context to spell out the declarations, exact invocation example, and per-call state. That made the information visible, but it should not have taken so many server iterations to realize it was necessary.
- Instead of starting from the ordinary declared-function-call pattern used in this environment, the implementation became anchored on custom parser, C_turn, and server-reservation behavior.
- Worker progress belongs in a separate model-visible lifecycle channel from real output. A tool registry changing an item's state does not by itself make the model understand what happened, and ordinary progress messages must never masquerade as completed tool results.

### The intended design for this app

Retain the APK's independent execution, permissions, result handling, and explicit per-call cancellation. Also provide a model-visible tool contract derived from the actually enabled tools:

```text
Available phone tools: [the current tool definitions]
Invocation format: [the real protocol's required format]
Use only permitted tools with their declared arguments.
Do not invent calls, statuses, or results.
After starting a call, use its actual worker state and actual output.
Never claim a search completed merely because a call was proposed.
```

Do not invent a second function-call grammar when the provider/host already exposes a supported one. If Fish really needs its native XML, document that exact XML as protocol information and derive it from the tool definitions—don't turn documenting the contract into an excuse for dozens of speculative server rewrites.

A `function_call_output` acceptance record can prove result admission. Worker start/success/failure/cancellation messages can establish model-visible progress. An assistant response can only be assessed from what it actually does with that information. These are distinct facts, just as OpenCode separates capability selection, permission checks, execution, and actual returned data.

## 10. Advice for the next agent

1. **Read current source before editing.** Several approaches have been added and then removed. Earlier comments do not necessarily match the current code.
2. Separate what is proven: actual phone tools and model-visible worker records now happen. Assistant continuation after accepted output remains the unfixed area.
3. Do not repeat twenty-ish restarts for every speculative change. A focused read-only inspection of reservation owners and `maybe_continue_response()` is more valuable than another broad rewrite.
4. Inspect active native-request ownership at result acceptance, the exact reservation preparation/commit lineage, and whether multiple append producers can share stale base fences/sequences. Instrument only the small relevant diagnostic points if new evidence is required.
5. Do not assume an `executing` runtime dictionary is sufficient. Keep the ordinary per-call context message unless deliberately replacing it with another **model-visible** channel.
6. Do not cancel original native tool-turn responses just to force progress without understanding their existing resumable-request ownership.
7. Do not flag `auto_response` off and on blindly for alternate runs. It is currently restored to `true`.
8. Do not reintroduce the unconditional whole-turn/pending-batch waits. Per-call delivery and unrelated conversation must remain independent.
9. Do not return older or newer failures as successful results. Preserve each real JSON output and its `ok` interpretation exactly.
10. Do not blindly restore backups or erase the staging repo's other custom work. `model_channel.py`, `engine_session.py`, and other framework pieces cannot be treated as disposable.
11. If a test only proves that the client handles an injected `response.speak`, say exactly that. It does not prove that the real server produces native continuation.
12. Keep the app-side call/result waiting queue from launching a duplicate response, but do not confuse queue correctness with a model that actually responds.
13. If the next change is to simplify, prefer removing obsolete dead gates/unused duplicate progress channels after understanding the actual continuation failure, rather than adding another architecture atop this one.

**Nothing has been committed or pushed. No further run was started after this handoff was requested.**
