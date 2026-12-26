from pathlib import Path

path = Path("/staging/repos/vllm-omni/vllm_omni/model_executor/models/fish_realtime/duplex/plugin.py")
src = path.read_text(encoding="utf-8")

bak = path.with_suffix(".py.bak_pre_toolresp")
if not bak.exists():
    bak.write_text(src, encoding="utf-8")

assert "def runtime_config_for_function_output(" not in src, "already patched"

# 1. Track _last_tool_call_xml on FishRealtimeDuplexSession for clean C_turn history after tool calls
a1 = "        self._held_tool_call: str | None = None"
r1 = "        self._held_tool_call: str | None = None\n        self._last_tool_call_xml: str | None = None"
assert a1 in src, "a1 missing"
src = src.replace(a1, r1, 1)

a2 = """            if routed.tool_calls:
                self._held_tool_call = routed.tool_calls[-1]"""
r2 = """            if routed.tool_calls:
                self._held_tool_call = routed.tool_calls[-1]
                self._last_tool_call_xml = routed.tool_calls[-1]"""
assert a2 in src, "a2 missing"
src = src.replace(a2, r2, 1)

a3 = """        if self.eager_gate.is_holding:"""
r3 = """        if routed.tool_calls:
            self._last_tool_call_xml = routed.tool_calls[-1]
        if self.eager_gate.is_holding:"""
assert a3 in src, "a3 missing"
src = src.replace(a3, r3, 1)

a4 = """    def on_assistant_turn_complete(self) -> FishRealtimeDuplexAction:
        \"\"\"Emit background ``C_turn`` rollback + clean ``<think>``-stripped assistant prefill.\"\"\"
        spoken = self.output_router.spoken_full
        self.eager_gate.finish()
        self._held_tool_call = None
        # Keep _generated_audio_ms / _audio_turn_complete / output_router.spoken_full
        # intact until the next user turn starts so post-completion barge-in during
        # client audio playback can accurately truncate Y_played via playback.ack.
        self.assistant_playing = False
        self.turn_state = DuplexTurnState.IDLE
        self._has_floor_checkpoint = False
        return FishRealtimeDuplexAction(
            kind="strip_think_history",
            epoch=self.epoch,
            checkpoint_directives={
                CHECKPOINT_RESTORE_TAG_KEY: "turn",
            },
            history_text=self.output_router.format_clean_assistant_history_turn(spoken),
        )"""
r4 = """    def on_assistant_turn_complete(self) -> FishRealtimeDuplexAction:
        \"\"\"Emit background ``C_turn`` rollback + clean ``<think>``-stripped assistant prefill.\"\"\"
        spoken = self.output_router.spoken_full
        tc_xml = self._last_tool_call_xml
        self._last_tool_call_xml = None
        clean_turn_text = spoken
        if tc_xml:
            clean_turn_text = f"{spoken.strip()}\\n\\n{tc_xml}" if spoken.strip() else tc_xml
        self.eager_gate.finish()
        self._held_tool_call = None
        # Keep _generated_audio_ms / _audio_turn_complete / output_router.spoken_full
        # intact until the next user turn starts so post-completion barge-in during
        # client audio playback can accurately truncate Y_played via playback.ack.
        self.assistant_playing = False
        self.turn_state = DuplexTurnState.IDLE
        self._has_floor_checkpoint = False
        return FishRealtimeDuplexAction(
            kind="strip_think_history",
            epoch=self.epoch,
            checkpoint_directives={
                CHECKPOINT_RESTORE_TAG_KEY: "turn",
            },
            history_text=self.output_router.format_clean_assistant_history_turn(clean_turn_text),
        )"""
assert a4 in src, "a4 missing"
src = src.replace(a4, r4, 1)

# 2. Init _consumed_tool_call_ids on FishRealtimeDuplexPlugin (inside __init__ where _tts_mode is set)
a5 = "        self._fish_data_plane = FishRealtimeDataPlane(encode_audio)"
r5 = "        self._fish_data_plane = FishRealtimeDataPlane(encode_audio)\n        self._consumed_tool_call_ids: set[str] = set()"
assert a5 in src, "a5 missing"
src = src.replace(a5, r5, 1)

# 3. Enable supports_text_only_turn=True
a6 = "            supports_text_only_turn=False,"
r6 = "            supports_text_only_turn=True,"
assert a6 in src, "a6 missing"
src = src.replace(a6, r6, 1)

# 4. Helper for extracting text from OpenAI Realtime / chat history user message
a7 = "def _format_tools_system_prompt("
helper = '''def _extract_history_message_text(message: Mapping[str, object]) -> str:
    content = message.get("content")
    if isinstance(content, str):
        return content.strip()
    if isinstance(content, list):
        parts: list[str] = []
        for part in content:
            if isinstance(part, Mapping):
                ptype = str(part.get("type") or "")
                if ptype in ("text", "input_text") and isinstance(part.get("text"), str):
                    t = part["text"].strip()
                    if t:
                        parts.append(t)
            elif isinstance(part, str) and part.strip():
                parts.append(part.strip())
        return "\\n".join(parts)
    return ""


def _format_tools_system_prompt('''
assert a7 in src, "a7 missing"
src = src.replace(a7, helper, 1)

# 5. Handle {"type": "conversation"} in plan_append (tool_response follow-up OR text-only user turn)
a8 = """        is_interruption = False
        has_pause_park = False
        turn_boundary_closed = False
        if isinstance(payload, Mapping):"""
r8 = """        is_interruption = False
        has_pause_park = False
        turn_boundary_closed = False
        if isinstance(payload, Mapping):
            public_payload = {k: v for k, v in payload.items() if not str(k).startswith("_")}
            if public_payload.get("type") == "conversation" and len(public_payload) == 1:
                raw_pending = runtime_config.get("fish_tool_pending")
                unconsumed = [
                    tr
                    for tr in (raw_pending if isinstance(raw_pending, list) else ())
                    if isinstance(tr, Mapping)
                    and isinstance(tr.get("call_id"), str)
                    and tr["call_id"] not in self._consumed_tool_call_ids
                ]
                if unconsumed:
                    if len(self._consumed_tool_call_ids) > 4096:
                        self._consumed_tool_call_ids.clear()
                    for tr in unconsumed:
                        self._consumed_tool_call_ids.add(str(tr["call_id"]))
                    # Match chat_template.jinja:131-142 verbatim:
                    # <|im_start|>user\\n<tool_response>\\n{output}\\n</tool_response><|im_end|>\\n
                    # Trailing <|im_end|>\\n is appended by the is_generating block below.
                    resp_blocks = "".join(f"\\n<tool_response>\\n{tr.get('output', '')}\\n</tool_response>" for tr in unconsumed)
                    prompt_text += "<|im_start|>user" + resp_blocks
                    if state is not None:
                        state._user_turn_open = True
                    is_generating = True
                else:
                    conv = session_config.get("conversation") if isinstance(session_config, Mapping) else None
                    user_texts: list[str] = []
                    if isinstance(conv, list):
                        for msg in reversed(conv):
                            if not isinstance(msg, Mapping):
                                continue
                            if msg.get("role") != "user":
                                break
                            t = _extract_history_message_text(msg)
                            if t:
                                user_texts.append(t)
                    user_texts.reverse()
                    if user_texts:
                        _ensure_user_turn_open()
                        prompt_text += "\\n".join(user_texts)
                        is_generating = True
"""
assert a8 in src, "a8 missing"
src = src.replace(a8, r8, 1)

# 6. Override runtime_config_for_function_output, prune_tool_followups, has_pending_tool_followup
a9 = "    def parse_function_call(self, model_result: Mapping[str, object]) -> dict[str, str] | None:"
r9 = '''    def runtime_config_for_function_output(
        self,
        config: DuplexSessionConfig,
        current: Mapping[str, object],
        item: Mapping[str, object],
        *,
        history_len: int | None = None,
    ) -> dict[str, object]:
        """Queue an accepted ``function_call_output`` for ``<tool_response>`` readback on ``response.create``."""
        del config, history_len
        from vllm_omni.engine.duplex.plugin import DuplexRuntimeConfigError

        call_id = item.get("call_id")
        output = item.get("output")
        if not isinstance(call_id, str) or not call_id:
            raise DuplexRuntimeConfigError(
                "function_call_output requires call_id",
                code="invalid_function_call_output",
            )
        if not isinstance(output, str):
            raise DuplexRuntimeConfigError(
                "function_call_output requires a string output",
                code="invalid_function_call_output",
            )
        updated = dict(current)
        existing = current.get("fish_tool_pending")
        pending_list = [
            tr
            for tr in (existing if isinstance(existing, list) else ())
            if isinstance(tr, Mapping)
            and isinstance(tr.get("call_id"), str)
            and tr["call_id"] not in self._consumed_tool_call_ids
        ]
        pending_list.append(
            {
                "call_id": call_id,
                "name": str(item.get("name") or ""),
                "arguments": str(item.get("arguments") or ""),
                "output": output,
            }
        )
        updated["fish_tool_pending"] = pending_list
        return updated

    def has_pending_tool_followup(self, runtime_config: Mapping[str, object]) -> bool:
        pending = runtime_config.get("fish_tool_pending")
        if not isinstance(pending, list) or not pending:
            return False
        return any(
            isinstance(tr, Mapping)
            and isinstance(tr.get("call_id"), str)
            and tr["call_id"] not in self._consumed_tool_call_ids
            for tr in pending
        )

    def prune_tool_followups(
        self,
        runtime_config: Mapping[str, object],
        *,
        history_source_ids: Any,
    ) -> Mapping[str, object] | None:
        del history_source_ids
        pending = runtime_config.get("fish_tool_pending")
        if not isinstance(pending, list) or not pending:
            return None
        kept = [
            tr
            for tr in pending
            if isinstance(tr, Mapping)
            and isinstance(tr.get("call_id"), str)
            and tr["call_id"] not in self._consumed_tool_call_ids
        ]
        if len(kept) == len(pending):
            return None
        updated = dict(runtime_config)
        updated["fish_tool_pending"] = kept
        return updated

    def parse_function_call(self, model_result: Mapping[str, object]) -> dict[str, str] | None:'''
assert a9 in src, "a9 missing"
src = src.replace(a9, r9, 1)

# 7. Also prevent plan_append's generic audio/text check from clobbering conversation turn
#    (payload["type"] == "conversation" has no "audio", no "text", no "control_plane_actions")
#    Wait: when is_interruption is False and has_actions_key is False, lines 2228-2241 simply skip cleanly!

path.write_text(src, encoding="utf-8")
print("PATCHED tool_response readback + text-only turns in plugin.py")
