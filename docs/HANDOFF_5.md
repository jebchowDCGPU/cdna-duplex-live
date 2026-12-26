# Handoff 5 — `turbo_v11` Live (`<tool_response>` Readback + Text-Only Turns + `session.tools` + Held `tool_call` Fix + Tone State Lock + Auto-Language Voice Pack)

## Live Endpoint
- **WebSocket:** `ws://192.168.12.10:8091/v1/realtime?duplex=1&autostart=0` (`{"status":"healthy"}`)
- **Custom Voice API:** `http://192.168.12.10:8091/v1/audio/voices` (`GET` / `POST` / `DELETE`)
- **Log:** `/home/tai/realtime1-staging/logs/duplex_s2pro_mxfp4_turbo_v11.log`
- **Launch script:** `/home/tai/realtime1-staging/scripts/launch_turbo_v11.sh`
- **Deploy config:** `/home/tai/realtime1-staging/deploy/fish_realtime_duplex_s2_pro_mi350p_mxfp4_turbo_v5.yaml` (`MTP=2`, `initial_codec_chunk_frames: 1`, `connector_get_sleep_s: 0.001`)
- **GPU State:** `104,331 MB / 147,440 MB` VRAM, `106 W`, `57 °C` hotspot (MI350P, container `realtime1-omni` intact with GDN patch).

## What Changed in `turbo_v11` (on top of `turbo_v10`)
- **`<tool_response>` readback + `supports_text_only_turn=True` (`plugin.py`, backup `.py.bak_pre_toolresp`):**
  - Overrides `runtime_config_for_function_output`, `has_pending_tool_followup`, and `prune_tool_followups` (deduped via `_consumed_tool_call_ids`, supports single & batch tool results).
  - Tracks `_last_tool_call_xml` on `FishRealtimeDuplexSession` so `C_turn` preserves the `<tool_call>...</tool_call>` assistant turn before `<tool_response>`.
  - Handles `{"type": "conversation"}` in `plan_append`: injects `<|im_start|>user\n<tool_response>\n{output}\n</tool_response><|im_end|>\n<|im_start|>assistant\n<think>\n` (exact match to `chat_template.jinja:131-142`) for pending tool outputs, or the latest contiguous user text items from `session_config["conversation"]` for text-only turns (works even on Turn 0 before any audio is sent).
  - Enabled `supports_text_only_turn=True` in `capabilities()`.
  - Fixed `del session_config, turn_seq` -> `del turn_seq` at top of `plan_append`.
- **Verified live (`test_turbo_v11_live.py`):**
  - `[TEXT_ONLY]`: `dur=2.88s`, text=`'12 times 12 is 144.'` (`audio/turbo_v11_text_only.wav`).
  - `[TOOL_TURN1]`: `call_id=call_d2fbef808a48`, `args={"city": "Hong Kong"}`.
  - `[TOOL_READBACK]`: `dur=3.72s`, text=`"Right now in Hong Kong it's 24 degrees Celsius and cloudy."` (`audio/turbo_v11_tool_readback.wav`).

## What Changed in `turbo_v9` / `turbo_v10` (on top of `turbo_v8`)
- **`session.tools` auto-injection & unique `call_id` (`plugin.py`, backup `.py.bak_pre_tools`):**
  - `_format_tools_system_prompt()` matches `chat_template.jinja:45-60` byte-for-byte (`# Tools` / `<tools>` JSON lines / XML `<tool_call>` instructions) when `session.tools` is non-empty and `tool_choice != "none"`. Leaves `instructions` untouched otherwise.
  - `parse_function_call()` now generates unique `call_<12-hex>` IDs (XML and JSON fallback; honors an explicit `call_id` if present).
- **Fixed upstream `EagerDraftGate` held-`tool_call` drop bug (`turbo_v10`):**
  - When Thinker finished `<tool_call>...</tool_call>` while `EagerDraftGate` was still holding (before ATD confirmed `TURN_END`), `on_thinker_delta` returned `held_by_gate=True`, `plugin.py:1511` dropped `routed.tool_calls`, and `build_promoted_release_event()` returned `None` (silent hang).
  - Now `FishRealtimeDuplexSession` buffers `_held_tool_call`, passes it atomically on `promote_eager_draft` (with `end_of_turn=True`), queues it if `_pending_promoted_releases` is used, and clears it on barge-in, rollback, start_draft, and completion.
- **Verified live (`test_turbo_v10_tools_3x.py`):** 3/3 consecutive `get_weather` calls passed with unique IDs (`call_106a9661bfc5`, `call_f18aefb4a1b0`, `call_6bbe68709ccd`), `args={"city": "Hong Kong"}`, `spoken=''`, `audio_bytes=0`, and `ACK_OK` on `conversation.item.create` (`function_call_output`).
- **Note for clients:** `FishRealtimeDuplexPlugin` declares `function_call_output_continuation="client_response_create"` and inherits base `runtime_config_for_function_output` (no-op in Fish plugin right now); tool-result injection into Thinker KV context for spoken follow-up after `response.create` can be wired if needed.

## What Changed in `turbo_v8` (on top of `turbo_v7`)
- **Per-turn Stateful `[tone]` Lock + Bracket-Safe Clause Splitting (`output_router.py`, backup `.py.bak_pre_tonelock`, toggle `FISH_TONE_STATE_LOCK=1`):**
  - `_find_clause_cut()` tracks `[` / `]` depth so punctuation inside `[...]` (like `[playful, teasing]`) **never** splits a tag mid-bracket.
  - Only non-tag spoken characters count toward `min_clause_chars=8`, preventing tag-only premature flushes while keeping latency behavior intact (80-char unclosed-bracket safety valve).
  - `_apply_tone_state()` tracks the latest persistent style tag per turn and prepends it to subsequent `tts_chunks` that do not start with `[...]` (compensating for S2-Pro's per-clause `replace_streaming_prompt: True`).
  - Supports multiple tone shifts within a single turn (`[soft]` → `[excited]` → `[neutral]`), ignores one-shot SFX tags (`[laugh]`, `[sigh]`, `[pause]`, `[breath]`, etc.) so they never repeat or overwrite the active style, strips SFX words from mixed tags (`[warm, laughing]` → persists `[warm]`), clears lock on `[neutral]`/`[normal]`/`reset`, and resets cleanly at turn end.
  - Mutates **only** `tts_chunks`; client-facing `spoken_delta` transcript stays 100% verbatim.
  - Verified with 10/10 unit tests (`test_tone_lock_unit.py`) and live multi-tone runs (`test_turbo_v8_multitone.py`):
    - `multitone_en`: `dur=5.29s`, `rms=0.0460`, 3 clauses all `auto-en`
    - `multitone_zh`: `dur=7.43s`, `rms=0.0730`, 2 clauses all `auto-zh`
    - `multitone_yue`: `dur=12.82s`, `rms=0.0867`, 4 clauses all `auto-yue`
  - Audio saved locally in `audio/turbo_v8_{warmup,multitone_en,multitone_zh,multitone_yue}.wav`.

## What Changed in `turbo_v7`
1. **Option 2 — Auto-Language Default Voice Pack (`yue` / `zh` / `en` + text-only fallback):**
   - **Prepared reference clips** in `/home/tai/realtime1-staging/assets/` (24 kHz mono PCM16, trimmed excess silence):
     - `yue_ref_short_24k.wav` (`2.65 s`, `每周清洁两次空调滤网，`)
     - `zh_ref_short_24k.wav` (`2.96 s`, `希望你以后能够做的比我还好呦。` — from `cosyvoice3/zero_shot_prompt.wav`)
     - `en_ref_short_24k.wav` (`7.98 s`, `Okay. Yeah. I resent you. I love you. I respect you. But you know what? You blew it! And thanks to you.` — from `qwen3_tts/clone_2.wav`)
   - **Patched files** (backups saved as `.py.bak_pre_autolang`):
     - `vllm_omni/model_executor/models/fish_realtime/duplex/voice_registry.py`:
       - Added `strip_tts_inline_tags()` (strips `[...]` S2-Pro inline tags before detection) and `detect_tts_language()`.
       - Routes CJK + unambiguous Cantonese markers (`嘅唔係喺咗啲冇佢嚟咩噉咁嗰睇畀搵講傾啱諗嘢啩囉喎嘞`) -> `yue`; other CJK -> `zh`; plain Latin -> `en`; Kana/Hangul/Cyrillic/Arabic/Devanagari/Thai or accented Latin (`>= 2` extended Latin chars / `¿¡`) -> `None` (text-only S2-Pro, zero accent bleed).
       - Added `has_auto_voice_pack()`, `resolve_auto_voice_for_lang()`, `auto_voice_pack_langs()`, and shared `_resolve_env_voice()`.
     - `vllm_omni/model_executor/models/fish_realtime/duplex/plugin.py`:
       - Explicit uploaded voices, inline `data:audio/...;base64,...`, and `voice="default"` stay strictly locked (`addl["fish_auto_lang"] = False`).
       - Default / `Vivian` sessions set `addl["fish_auto_lang"] = True` when auto-language env vars are present; switching back to `voice="vivian"` clears `_resolved_voice` and restores auto-language mode.
     - `vllm_omni/model_executor/stage_input_processors/fish_realtime.py`:
       - `thinker2s2pro` resolves the language voice per clause, caches the last auto language per `session_id` for punctuation/digit-only clauses, resets cached lang to `None` when another script is detected, and passes deterministic `voice_name` (`auto-{lang}-{sha12}`) and `voice_created_at` to S2-Pro.
   - **Thinking preserved verbatim:** `FISH_ENABLE_THINKING=1` (`<think>\n` ON) and default `min_clause_chars=8`.
2. **ATD Pause Fix:**
   - Switched from `FISH_ATD_K_CONFIRM=1, FISH_ATD_CONFIRM_EXTRA_CHUNKS=0` (`turbo_v6`) to **`FISH_ATD_K_CONFIRM=2, FISH_ATD_CONFIRM_EXTRA_CHUNKS=0`** (`640 ms` confirm window).

## Verification Results
- **Unit tests (`test_auto_lang_unit.py`):** 14/14 passed (including `[soft, calm]` tag stripping, Cantonese/Mandarin/code-switch, `ja`/`ko`/`ru`/`ar`/`es`/`fr` -> `None`, pure digits/tags -> `None`, cache identity).
- **Live multilingual auto-voice (`test_turbo_v7_multilang.py` + `bench_turbo_v7_cached.py`):**
  - `en`: `[AUTO-VOICE] lang=en voice=auto-en-6e4b9780679a` (`dur=2.51s`, `rms=0.0754`)
  - `zh`: `[AUTO-VOICE] lang=zh voice=auto-zh-224058bfeb35` (`dur=4.92s`, `rms=0.0351`)
  - `yue`: `[AUTO-VOICE] lang=yue voice=auto-yue-39a9b5051504` (`dur=2.74s`, `rms=0.0886`)
  - `ja`: `[AUTO-VOICE] lang=None voice=text-only` (`dur=2.97s`, `rms=0.0257`, zero accent bleed)
  - `custom_lock_en` (`voice="my_yue_demo"`): no `[AUTO-VOICE]` log, strictly locked to `my_yue_demo` (`dur=2.28s`, `rms=0.0878`)
  - **Speaker cache:** `Encoded reference audio codes` fired exactly **4 times** across the entire run (`auto-en`, `auto-zh`, `auto-yue`, `my_yue_demo`) — zero re-encodes on subsequent turns.
- **Cached `[LAT]` compute TTFA (`EAGER_END -> FIRST_AUDIO`, `<think>` ON):**
  - `yue_cached`: `FIRST_RAW_TOK +92ms`, `FIRST_SPOKEN +205ms`, **`FIRST_AUDIO +282ms` (S2-Pro `+76ms`)**, `OmniTiming total=1.03s`
  - `en_cached`: `FIRST_RAW_TOK +93ms`, `FIRST_SPOKEN +219ms`, **`FIRST_AUDIO +324ms` (S2-Pro `+105ms`)**, `OmniTiming total=1.42s`
  - `zh_cached`: `FIRST_RAW_TOK +96ms`, `FIRST_SPOKEN +214ms`, **`FIRST_AUDIO +325ms` (S2-Pro `+111ms`)**, `OmniTiming total=1.33s`
  - `ja_textonly`: `FIRST_RAW_TOK +93ms`, `FIRST_SPOKEN +392ms`, **`FIRST_AUDIO +455ms` (S2-Pro `+63ms`)**, `OmniTiming total=1.74s`
- **Pause-memory check (`_mem_t1_500ms.wav`, `0.50 s` mid-sentence pause):**
  - Both T1 runs captured the full 2-sentence utterance (`'Got it — your secret code word is **blue mango seventy-four**.'` / `'blue mango 74.'`).
  - Immediate follow-up T2: **PASS** (`'Got it — your secret code word is **blue mango 74**.'`).
  - Delayed 1.5s T2 returned conversational acknowledgement `'Got it — I’ve noted your secret code word.'` (model behavior, not cutoff).
- **Audio clips saved locally** in `c:\Users\jj\.gemini\antigravity\scratch\realtime1-mi350p\audio\`: `turbo_v7_{en1,zh,yue,ja,en2_cached,custom_lock_en}.wav`.

## Remaining Follow-Ups
1. Optional: expose `auto_lang_voices` in `GET /v1/audio/voices` (currently `list_voices()` returns keys `"voices"` / `"uploaded_voices"`, so the patch's `"speakers"` check skipped adding the field).
2. Optional: replace `en_ref_short_24k.wav` (`clone_2.wav`, slightly dramatic tone) with a calm neutral English clip + exact transcript if desired.
3. Optional: merge/pipeline `save_turn_boundary` + `start_eager_draft` (`plugin.py:695-720`) to save `~40-50 ms` per turn (`FIRST_RAW_TOK` constant `+92–100 ms`).
4. Optional: add ATD `_topk_log_softmax_kernel` startup warmup so Turn 1 never hits cold `2.0 s` timeout.
5. Optional: remove temporary `[TTS-IN]` (`fish_realtime.py:366`), `[AUTO-VOICE]`, and `FISH_LAT_TRACE=1` when finished tuning.
