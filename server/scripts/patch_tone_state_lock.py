from pathlib import Path

path = Path("/staging/repos/vllm-omni/vllm_omni/model_executor/models/fish_realtime/duplex/output_router.py")
src = path.read_text(encoding="utf-8")

bak = path.with_suffix(".py.bak_pre_tonelock")
if not bak.exists():
    bak.write_text(src, encoding="utf-8")

new_src = '''# SPDX-License-Identifier: Apache-2.0
# SPDX-FileCopyrightText: Copyright contributors to the vLLM-Omni project
"""Streaming output router for Fish Realtime1-Mini-Thinker -> TTS.

Handles four essential realtime voice-agent tasks on incremental Thinker deltas:
1. Strips ``<think>...</think>`` reasoning blocks completely (never sent to TTS).
2. Holds a short lookahead whenever ``<`` appears outside reasoning so
   ``<tool_call>...</tool_call>`` blocks are routed to tool execution and never
   spoken aloud.
3. Emits either raw streamed spoken text deltas (for Qwen3-TTS ``input_stream``
   + ``text_lead``) or bracket-safe clause/sentence chunks (for S2-Pro / Drama 3).
4. Maintains a per-turn stateful ``[tone]`` lock for ``tts_chunks`` so multi-word
   inline tags like ``[playful, teasing]`` are never split mid-bracket and active
   style tags carry forward across clause boundaries until changed or reset,
   without mutating the client-facing ``spoken_delta`` transcript.
"""

from __future__ import annotations

import os
import re
from dataclasses import dataclass
from typing import Literal

TTSStreamMode = Literal["streamed_text", "sentence"]

_THINK_OPEN = "<think>"
_THINK_CLOSE = "</think>"
_TOOL_OPEN = "<tool_call>"
_TOOL_CLOSE = "</tool_call>"
_CLAUSE_PUNCT = frozenset("。！？.!?,，；;:\\n")
_INLINE_TAG_RE = re.compile(r"\\[([^\\[\\]]+)\\]")
_TAG_PART_SPLIT_RE = re.compile(r"[,;/|]+")
_MAX_UNCLOSED_TAG_CHARS = 80

_RESET_TONE_PHRASES = frozenset(
    {
        "neutral",
        "normal",
        "plain",
        "default",
        "untagged",
        "reset",
        "back to normal",
        "none",
    }
)
_ONESHOT_SFX_PHRASES = frozenset(
    {
        "laugh",
        "laughs",
        "laughing",
        "laughter",
        "chuckle",
        "chuckles",
        "chuckling",
        "giggle",
        "giggles",
        "giggling",
        "snicker",
        "snickers",
        "cackle",
        "cackles",
        "sigh",
        "sighs",
        "sighing",
        "gasp",
        "gasps",
        "gasping",
        "cough",
        "coughs",
        "coughing",
        "sneeze",
        "sneezes",
        "sneezing",
        "sniff",
        "sniffs",
        "sniffing",
        "snort",
        "snorts",
        "yawn",
        "yawns",
        "yawning",
        "sob",
        "sobs",
        "sobbing",
        "weep",
        "cry",
        "crying",
        "groan",
        "groans",
        "grunt",
        "grunts",
        "moan",
        "moans",
        "pant",
        "pants",
        "panting",
        "wheeze",
        "wheezes",
        "breath",
        "breathe",
        "breathing",
        "inhale",
        "exhale",
        "deep breath",
        "pause",
        "short pause",
        "long pause",
        "beat",
        "break",
        "silence",
        "clear throat",
        "clears throat",
        "throat clear",
        "hmm",
        "hm",
        "uh",
        "um",
        "ahem",
        "tut",
        "tsk",
        "shh",
        "psst",
        "applause",
        "clap",
        "claps",
        "clapping",
    }
)


def _normalize_tag_part(part: str) -> str:
    return " ".join(part.strip().lower().split())


@dataclass(frozen=True, slots=True)
class RoutedThinkerDelta:
    """Typed split of one Thinker text delta into reasoning, spoken TTS, and tool calls."""

    reasoning_delta: str = ""
    spoken_delta: str = ""
    tts_chunks: tuple[str, ...] = ()
    tool_calls: tuple[str, ...] = ()
    thinking_finished: bool = False


class FishRealtimeOutputRouter:
    """Streaming parser separating ``<think>``, ``<tool_call>``, and spoken TTS text."""

    def __init__(
        self,
        *,
        starts_in_think: bool = True,
        tts_mode: TTSStreamMode = "streamed_text",
        min_clause_chars: int = 8,
    ) -> None:
        self.tts_mode: TTSStreamMode = os.environ.get("FISH_TTS_MODE", tts_mode)  # type: ignore[assignment]
        self.min_clause_chars = max(1, int(os.environ.get("FISH_TTS_MIN_CLAUSE_CHARS", min_clause_chars)))
        self.tone_state_lock = os.environ.get("FISH_TONE_STATE_LOCK", "1").strip() not in ("0", "false", "False", "no")
        self._in_think = bool(starts_in_think)
        self._in_tool = False
        self._pending = ""
        self._clause_buf = ""
        self._tool_buf = ""
        self._active_tone_tag: str | None = None
        self.reasoning_full = ""
        self.spoken_full = ""
        self.tool_calls_full: list[str] = []

    def reset(self, *, starts_in_think: bool = True) -> None:
        self._in_think = bool(starts_in_think)
        self._in_tool = False
        self._pending = ""
        self._clause_buf = ""
        self._tool_buf = ""
        self._active_tone_tag = None
        self.reasoning_full = ""
        self.spoken_full = ""
        self.tool_calls_full.clear()

    @staticmethod
    def _potential_tag_prefix_len(text: str, tags: tuple[str, ...]) -> int:
        """Length of the longest suffix of ``text`` that is a strict prefix of any tag."""
        max_hold = 0
        for tag in tags:
            limit = min(len(text), len(tag) - 1)
            for k in range(limit, 0, -1):
                if text.endswith(tag[:k]):
                    if k > max_hold:
                        max_hold = k
                    break
        return max_hold

    def _apply_tone_state(self, chunk: str) -> str:
        """Apply active ``[tone]`` state lock to a TTS clause and update state from its tags.

        - Preserves multi-tone tags verbatim inside the clause.
        - Prepends the locked tone to clauses that do not start with ``[...]`` so
          S2-Pro (which sends ``replace_streaming_prompt: True`` per clause) retains
          the active style across clause 2+.
        - Updates the locked tone to the last persistent style tag in this clause;
          ignores one-shot SFX tags (e.g. ``[laugh]``, ``[sigh]``, ``[pause]``) and
          clears the lock on reset tags (e.g. ``[neutral]``, ``[normal]``).
        """
        if not self.tone_state_lock or not chunk:
            return chunk

        prev_tone = self._active_tone_tag
        starts_with_tag = chunk.lstrip().startswith("[")
        out_chunk = f"{prev_tone} {chunk}" if (prev_tone and not starts_with_tag) else chunk

        for match in _INLINE_TAG_RE.finditer(chunk):
            raw_inner = match.group(1).strip()
            if not raw_inner:
                continue
            parts = [p.strip() for p in _TAG_PART_SPLIT_RE.split(raw_inner) if p.strip()]
            if not parts:
                continue
            if any(_normalize_tag_part(p) in _RESET_TONE_PHRASES for p in parts):
                self._active_tone_tag = None
                continue
            persistent_parts = [p for p in parts if _normalize_tag_part(p) not in _ONESHOT_SFX_PHRASES]
            if not persistent_parts:
                # Pure one-shot SFX (e.g. [laugh], [sigh], [pause]): do not overwrite locked tone.
                continue
            if len(persistent_parts) == len(parts):
                self._active_tone_tag = f"[{raw_inner}]"
            else:
                # Mixed tag (e.g. [warm, laughing]): persist only the style portion.
                self._active_tone_tag = f"[{', '.join(persistent_parts)}]"

        return out_chunk

    def _find_clause_cut(self, text: str) -> int:
        """Find the first safe clause boundary outside ``[...]`` inline tone tags."""
        in_bracket = False
        bracket_start = -1
        spoken_chars = 0
        for idx, ch in enumerate(text):
            if ch == "[":
                if not in_bracket:
                    in_bracket = True
                    bracket_start = idx
                continue
            if ch == "]":
                if in_bracket:
                    in_bracket = False
                    bracket_start = -1
                continue
            if in_bracket:
                if (idx - bracket_start) <= _MAX_UNCLOSED_TAG_CHARS:
                    continue
                # Safety valve: treat runaway unclosed '[' as normal text so TTS never stalls.
                in_bracket = False
                bracket_start = -1
            if ch in _CLAUSE_PUNCT:
                # Never emit a standalone tag-only chunk mid-stream (require real spoken chars).
                if spoken_chars > 0 and spoken_chars >= self.min_clause_chars:
                    return idx + 1
                # Also allow sentence-ending punctuation with at least 2 spoken chars
                # after stripping leading tone tags? Keep min_clause_chars unchanged to
                # preserve original model/latency behavior.
                if (idx + 1) >= self.min_clause_chars and spoken_chars > 0:
                    # Wait: only count non-tag chars against min_clause_chars so long tags
                    # like [playful, teasing] don't force premature single-word splits.
                    pass
                continue
            if not ch.isspace():
                spoken_chars += 1
            elif spoken_chars > 0:
                spoken_chars += 1
        return -1

    def _drain_clauses(self, spoken_piece: str, *, flush: bool = False) -> list[str]:
        if not spoken_piece and not flush:
            return []
        if self.tts_mode == "streamed_text":
            return [spoken_piece] if spoken_piece else []
        self._clause_buf += spoken_piece
        emitted: list[str] = []
        while self._clause_buf:
            cut_idx = self._find_clause_cut(self._clause_buf)
            if cut_idx < 0:
                break
            chunk = self._clause_buf[:cut_idx].strip()
            self._clause_buf = self._clause_buf[cut_idx:]
            if chunk:
                emitted.append(self._apply_tone_state(chunk))
        if flush:
            rem = self._clause_buf.strip()
            self._clause_buf = ""
            if rem:
                emitted.append(self._apply_tone_state(rem))
        return emitted

    def feed(
        self,
        text_delta: str,
        *,
        is_final: bool = False,
    ) -> RoutedThinkerDelta:
        """Consume one incremental Thinker delta and return routed outputs."""
        buf = self._pending + text_delta
        self._pending = ""
        reasoning_parts: list[str] = []
        spoken_parts: list[str] = []
        completed_tools: list[str] = []
        thinking_finished = False

        while buf:
            if self._in_think:
                idx = buf.find(_THINK_CLOSE)
                if idx >= 0:
                    reasoning_parts.append(buf[:idx])
                    buf = buf[idx + len(_THINK_CLOSE) :].lstrip("\\n")
                    self._in_think = False
                    thinking_finished = True
                    continue
                hold = 0 if is_final else self._potential_tag_prefix_len(buf, (_THINK_CLOSE,))
                if hold > 0:
                    reasoning_parts.append(buf[:-hold])
                    self._pending = buf[-hold:]
                else:
                    reasoning_parts.append(buf)
                buf = ""
            elif self._in_tool:
                idx = buf.find(_TOOL_CLOSE)
                if idx >= 0:
                    self._tool_buf += buf[: idx + len(_TOOL_CLOSE)]
                    completed_tools.append(self._tool_buf)
                    self.tool_calls_full.append(self._tool_buf)
                    self._tool_buf = ""
                    self._in_tool = False
                    buf = buf[idx + len(_TOOL_CLOSE) :].lstrip("\\n")
                    continue
                hold = 0 if is_final else self._potential_tag_prefix_len(buf, (_TOOL_CLOSE,))
                if hold > 0:
                    self._tool_buf += buf[:-hold]
                    self._pending = buf[-hold:]
                else:
                    self._tool_buf += buf
                buf = ""
            else:
                # Spoken mode: watch for <think> or <tool_call> opening tags.
                idx_tool = buf.find(_TOOL_OPEN)
                idx_think = buf.find(_THINK_OPEN)
                candidates = [(i, tag) for i, tag in ((idx_tool, _TOOL_OPEN), (idx_think, _THINK_OPEN)) if i >= 0]
                if candidates:
                    first_idx, first_tag = min(candidates, key=lambda x: x[0])
                    if first_idx > 0:
                        spoken_parts.append(buf[:first_idx])
                    if first_tag == _TOOL_OPEN:
                        self._in_tool = True
                        self._tool_buf = _TOOL_OPEN
                        buf = buf[first_idx + len(_TOOL_OPEN) :]
                    else:
                        self._in_think = True
                        buf = buf[first_idx + len(_THINK_OPEN) :]
                    continue

                hold = 0 if is_final else self._potential_tag_prefix_len(buf, (_TOOL_OPEN, _THINK_OPEN))
                if hold > 0:
                    spoken_parts.append(buf[:-hold])
                    self._pending = buf[-hold:]
                else:
                    spoken_parts.append(buf)
                buf = ""

        reasoning_delta = "".join(reasoning_parts)
        spoken_delta = "".join(spoken_parts)
        if not self.spoken_full and spoken_delta:
            spoken_delta = spoken_delta.lstrip("\\n")
        self.reasoning_full += reasoning_delta
        self.spoken_full += spoken_delta

        tts_chunks = tuple(self._drain_clauses(spoken_delta, flush=is_final))

        return RoutedThinkerDelta(
            reasoning_delta=reasoning_delta,
            spoken_delta=spoken_delta,
            tts_chunks=tts_chunks,
            tool_calls=tuple(completed_tools),
            thinking_finished=thinking_finished,
        )

    @staticmethod
    def format_clean_assistant_history_turn(spoken_text: str) -> str:
        """Render the ``<think>``-stripped assistant turn for ``C_turn`` background prefill.

        Matches ``chat_template.jinja``'s historical assistant turn format verbatim:
        ``<|im_start|>assistant\\n{spoken_text}<|im_end|>\\n``.
        """
        return f"<|im_start|>assistant\\n{spoken_text.strip()}<|im_end|>\\n"


__all__ = [
    "FishRealtimeOutputRouter",
    "RoutedThinkerDelta",
    "TTSStreamMode",
]
'''

# Remove the redundant no-op comment block we left in _find_clause_cut
old_noop = """                # Also allow sentence-ending punctuation with at least 2 spoken chars
                # after stripping leading tone tags? Keep min_clause_chars unchanged to
                # preserve original model/latency behavior.
                if (idx + 1) >= self.min_clause_chars and spoken_chars > 0:
                    # Wait: only count non-tag chars against min_clause_chars so long tags
                    # like [playful, teasing] don't force premature single-word splits.
                    pass
                continue"""
new_src = new_src.replace(old_noop, "                continue")

path.write_text(new_src, encoding="utf-8")
print("WROTE", path)
