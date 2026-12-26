from pathlib import Path

path = Path("/staging/repos/vllm-omni/vllm_omni/model_executor/models/fish_realtime/duplex/plugin.py")
src = path.read_text(encoding="utf-8")

assert "_held_tool_call" not in src, "already patched"

# 1. Init _held_tool_call on FishRealtimeDuplexSession
a1 = "        self._eager_pending_pcm: list[np.ndarray] = []"
r1 = "        self._eager_pending_pcm: list[np.ndarray] = []\n        self._held_tool_call: str | None = None"
assert a1 in src, "a1 missing"
src = src.replace(a1, r1, 1)

# 2. Clear _held_tool_call on barge_in, start_draft, rollback
a2 = "                self.eager_gate.discard()\n                self._eager_pending_pcm.clear()"
r2 = "                self.eager_gate.discard()\n                self._eager_pending_pcm.clear()\n                self._held_tool_call = None"
assert a2 in src, "a2 missing"
src = src.replace(a2, r2, 1)

a3 = "                    self.eager_gate.start_draft(draft_id=draft_id, epoch=self.epoch)\n                    self._eager_pending_pcm.clear()"
r3 = "                    self.eager_gate.start_draft(draft_id=draft_id, epoch=self.epoch)\n                    self._eager_pending_pcm.clear()\n                    self._held_tool_call = None"
assert a3 in src, "a3 missing"
src = src.replace(a3, r3, 1)

a4 = "                    dropped = self.eager_gate.discard()\n                    self._reset_playback_marks()"
r4 = "                    dropped = self.eager_gate.discard()\n                    self._held_tool_call = None\n                    self._reset_playback_marks()"
assert a4 in src, "a4 missing"
src = src.replace(a4, r4, 1)

# 3. Capture held tool_call on TURN_END promote and attach to promote_eager_draft metadata
a5 = """                    release = self.eager_gate.promote()
                    self.turn_state = DuplexTurnState.ASSISTANT_GENERATING
                    tail_pcm = self._user_pcm_buf.copy()
                    self._user_pcm_buf = np.zeros(0, dtype=np.float32)
                    actions.append(
                        FishRealtimeDuplexAction(
                            kind="promote_eager_draft",
                            epoch=self.epoch,
                            pcm=tail_pcm,
                            advance_encoder_cache=True,
                            promoted_release=release,
                        )
                    )"""
r5 = """                    release = self.eager_gate.promote()
                    held_tc = self._held_tool_call
                    self._held_tool_call = None
                    self.turn_state = DuplexTurnState.ASSISTANT_GENERATING
                    tail_pcm = self._user_pcm_buf.copy()
                    self._user_pcm_buf = np.zeros(0, dtype=np.float32)
                    promote_meta = {"tool_call": held_tc} if held_tc else {}
                    actions.append(
                        FishRealtimeDuplexAction(
                            kind="promote_eager_draft",
                            epoch=self.epoch,
                            pcm=tail_pcm,
                            advance_encoder_cache=True,
                            promoted_release=release,
                            metadata=promote_meta,
                        )
                    )"""
assert a5 in src, "a5 missing"
src = src.replace(a5, r5, 1)

# 4. Save routed.tool_calls when held in EagerDraftGate
a6 = """        if self.eager_gate.is_holding:
            held = True
            if routed.spoken_delta:
                self.eager_gate.push_text(routed.spoken_delta)
            if token_ids:
                self.eager_gate.push_tokens(token_ids)"""
r6 = """        if self.eager_gate.is_holding:
            held = True
            if routed.spoken_delta:
                self.eager_gate.push_text(routed.spoken_delta)
            if routed.tool_calls:
                self._held_tool_call = routed.tool_calls[-1]
            if token_ids:
                self.eager_gate.push_tokens(token_ids)"""
assert a6 in src, "a6 missing"
src = src.replace(a6, r6, 1)

# 5. Clear _held_tool_call on assistant_turn_complete
a7 = "        self.eager_gate.finish()"
r7 = "        self.eager_gate.finish()\n        self._held_tool_call = None"
assert a7 in src, "a7 missing"
src = src.replace(a7, r7, 1)

# 6. Support tool_call in _pending_promoted_releases queue + build_promoted_release_event
a8 = "        self._pending_promoted_releases: dict[str, list[EagerDraftRelease]] = {}"
r8 = "        self._pending_promoted_releases: dict[str, list[tuple[EagerDraftRelease, str | None]]] = {}"
assert a8 in src, "a8 missing"
src = src.replace(a8, r8, 1)

a9 = """    def queue_promoted_release(self, session_id: str, release: EagerDraftRelease) -> None:
        self._pending_promoted_releases.setdefault(session_id, []).append(release)"""
r9 = """    def queue_promoted_release(self, session_id: str, release: EagerDraftRelease, tool_call: str | None = None) -> None:
        self._pending_promoted_releases.setdefault(session_id, []).append((release, tool_call))"""
assert a9 in src, "a9 missing"
src = src.replace(a9, r9, 1)

a10 = """    def build_promoted_release_event(
        self,
        release: EagerDraftRelease,
        *,
        request_id: str,
        model_turn_id: int | None = None,
        response_format: str = "pcm",
        speed: float | None = None,
        modalities: Iterable[object] = ("text", "audio"),
    ) -> dict[str, object] | None:"""
r10 = """    def build_promoted_release_event(
        self,
        release: EagerDraftRelease,
        *,
        request_id: str,
        model_turn_id: int | None = None,
        response_format: str = "pcm",
        speed: float | None = None,
        modalities: Iterable[object] = ("text", "audio"),
        tool_call: str | None = None,
    ) -> dict[str, object] | None:"""
assert a10 in src, "a10 missing"
src = src.replace(a10, r10, 1)

a11 = """        if not joined_text and not joined_audio_b64 and not release.is_complete:
            return None
        return self._build_channel_event(
            request_id=request_id,
            model_turn_id=model_turn_id,
            text=joined_text,
            audio_data=joined_audio_b64,
            audio_format=norm_fmt,
            audio_duration_ms=dur_ms,
            sample_rate_hz=sr,
            end_of_turn=bool(release.is_complete),
            audio_complete=bool(release.is_complete and "audio" in set(mods)),
            modalities=mods,
            model_context_text=joined_text if (release.is_complete and joined_text) else None,
        )"""
r11 = """        if not joined_text and not joined_audio_b64 and not tool_call and not release.is_complete:
            return None
        effective_eot = bool(release.is_complete or tool_call)
        return self._build_channel_event(
            request_id=request_id,
            model_turn_id=model_turn_id,
            text=joined_text,
            audio_data=joined_audio_b64,
            audio_format=norm_fmt,
            audio_duration_ms=dur_ms,
            sample_rate_hz=sr,
            end_of_turn=effective_eot,
            audio_complete=bool(release.is_complete and "audio" in set(mods)),
            modalities=mods,
            tool_call=tool_call,
            model_context_text=joined_text if (effective_eot and joined_text) else None,
        )"""
assert a11 in src, "a11 missing"
src = src.replace(a11, r11, 1)

a12 = """                    for rel in self._pending_promoted_releases.pop(session_id):
                        promoted_ev = self.build_promoted_release_event(
                            rel,
                            request_id=rid,
                            model_turn_id=model_turn_id,
                            response_format=response_format,
                            speed=speed,
                            modalities=modalities,
                        )"""
r12 = """                    for rel, rel_tc in self._pending_promoted_releases.pop(session_id):
                        promoted_ev = self.build_promoted_release_event(
                            rel,
                            request_id=rid,
                            model_turn_id=model_turn_id,
                            response_format=response_format,
                            speed=speed,
                            modalities=modalities,
                            tool_call=rel_tc,
                        )"""
assert a12 in src, "a12 missing"
src = src.replace(a12, r12, 1)

a13 = """                elif act.kind == "promote_eager_draft" and act.promoted_release is not None:
                    if isinstance(active_req_id, str) and active_req_id:
                        ev = self._fish_data_plane.build_promoted_release_event(
                            act.promoted_release,
                            request_id=active_req_id,
                            model_turn_id=int(active_turn_id) if isinstance(active_turn_id, int) else None,
                            response_format=sess_fmt,
                            speed=float(sess_speed) if isinstance(sess_speed, (int, float)) else None,
                            modalities=sess_mods,
                        )
                        if ev is not None:
                            promoted_model_events.append(ev)
                    else:
                        self._fish_data_plane.queue_promoted_release(session_id, act.promoted_release)"""
r13 = """                elif act.kind == "promote_eager_draft" and act.promoted_release is not None:
                    _ptc = act.metadata.get("tool_call") if isinstance(act.metadata, Mapping) else None
                    _ptc_str = _ptc if isinstance(_ptc, str) and _ptc else None
                    if isinstance(active_req_id, str) and active_req_id:
                        ev = self._fish_data_plane.build_promoted_release_event(
                            act.promoted_release,
                            request_id=active_req_id,
                            model_turn_id=int(active_turn_id) if isinstance(active_turn_id, int) else None,
                            response_format=sess_fmt,
                            speed=float(sess_speed) if isinstance(sess_speed, (int, float)) else None,
                            modalities=sess_mods,
                            tool_call=_ptc_str,
                        )
                        if ev is not None:
                            promoted_model_events.append(ev)
                    else:
                        self._fish_data_plane.queue_promoted_release(session_id, act.promoted_release, tool_call=_ptc_str)"""
assert a13 in src, "a13 missing"
src = src.replace(a13, r13, 1)

path.write_text(src, encoding="utf-8")
print("PATCHED held_tool_call in plugin.py")
