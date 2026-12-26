# SPDX-License-Identifier: Apache-2.0
# SPDX-FileCopyrightText: Copyright contributors to the vLLM-Omni project
"""Persistent & in-memory custom voice registry for Fish Realtime duplex serving.

Allows users to:
1. Upload/list/delete their own reference voices via ``/v1/audio/voices``.
2. Select a registered voice by ``voice`` name in ``session.update``.
3. Pass an inline ``data:audio/...;base64,...`` clip in ``session.update``
   (``ref_audio`` + ``ref_text``) without exposing arbitrary server file paths.

All resolved voices carry a deterministic ``voice_name`` and ``voice_created_at``
so downstream ``fish_speech_slow_ar._speaker_cache`` encodes the DAC codes once
and hits cache on every subsequent clause and turn.
"""

from __future__ import annotations

import base64
import binascii
import hashlib
import io
import json
import os
import re
import subprocess
import tempfile
import threading
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import numpy as np
import soundfile as sf
import torch

_VOICE_NAME_RE = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
_DATA_URL_RE = re.compile(r"^data:([^;,]+)?;base64,(.+)$", re.DOTALL | re.IGNORECASE)

MAX_VOICE_UPLOAD_BYTES = int(os.environ.get("FISH_VOICE_MAX_BYTES", str(10 * 1024 * 1024)))
MAX_VOICE_DURATION_S = float(os.environ.get("FISH_VOICE_MAX_DURATION_S", "30.0"))
MIN_VOICE_DURATION_S = float(os.environ.get("FISH_VOICE_MIN_DURATION_S", "0.3"))
MAX_STORED_SR = 44100
DEFAULT_VOICE_ID = "default"
_RESERVED_NAMES = frozenset({"default", "vivian"})

_AUTO_LANG_ENV_KEYS: dict[str, tuple[str, str, str]] = {
    "yue": ("FISH_TTS_REF_AUDIO_YUE", "FISH_TTS_REF_TEXT_YUE", "FISH_TTS_REF_TEXT_FILE_YUE"),
    "zh": ("FISH_TTS_REF_AUDIO_ZH", "FISH_TTS_REF_TEXT_ZH", "FISH_TTS_REF_TEXT_FILE_ZH"),
    "en": ("FISH_TTS_REF_AUDIO_EN", "FISH_TTS_REF_TEXT_EN", "FISH_TTS_REF_TEXT_FILE_EN"),
}
_BRACKET_TAG_RE = re.compile(r"\[[^\]]*\]")
_OTHER_SCRIPT_RE = re.compile(
    r"[\u3040-\u309f\u30a0-\u30ff\u31f0-\u31ff\uff66-\uff9d"  # Japanese Kana
    r"\uac00-\ud7af\u1100-\u11ff\u3130-\u318f"                  # Korean Hangul
    r"\u0400-\u04ff"                                                 # Cyrillic
    r"\u0600-\u06ff"                                                 # Arabic
    r"\u0900-\u097f"                                                 # Devanagari
    r"\u0e00-\u0e7f]"                                                # Thai
)
_CJK_RE = re.compile(r"[\u4e00-\u9fff\u3400-\u4dbf]")
_YUE_MARKERS_RE = re.compile(r"[嘅唔係喺咗啲冇佢嚟咩噉咁嗰睇畀搵講傾啱諗嘢啩囉喎嘞]")
_LATIN_ASCII_RE = re.compile(r"[A-Za-z]")
_LATIN_EXT_RE = re.compile(r"[\u00c0-\u024f¿¡]")


def strip_tts_inline_tags(text: str) -> str:
    """Strip S2-Pro inline control tags like ``[soft, calm]`` before language detection."""
    return _BRACKET_TAG_RE.sub(" ", text or "")


def detect_tts_language(text: str) -> str | None:
    """Detect ``'yue'``, ``'zh'``, or ``'en'`` from spoken text.

    Returns ``None`` for other scripts (ja/ko/ru/ar/hi/th), accented Latin languages
    (fr/es/de/etc.), or text with no letters so S2-Pro falls back to text-only synthesis
    with zero wrong-language accent bleed.
    """
    cleaned = strip_tts_inline_tags(text)
    if not cleaned.strip():
        return None
    if _OTHER_SCRIPT_RE.search(cleaned):
        return None
    cjk_count = len(_CJK_RE.findall(cleaned))
    latin_count = len(_LATIN_ASCII_RE.findall(cleaned))
    if cjk_count > 0:
        has_yue = bool(_YUE_MARKERS_RE.search(cleaned))
        if has_yue or cjk_count > latin_count or (cjk_count >= 2 and cjk_count * 2 >= latin_count):
            return "yue" if has_yue else "zh"
    if latin_count > 0:
        if len(_LATIN_EXT_RE.findall(cleaned)) >= 2:
            return None
        return "en"
    return None


@dataclass(frozen=True)
class ResolvedVoice:
    voice_name: str
    voice_created_at: int
    wav: torch.Tensor  # float32 1-D mono CPU tensor
    sample_rate: int
    ref_text: str | None


class VoiceRegistryError(ValueError):
    """Raised on invalid voice name, format, size, or missing reference voice."""

    def __init__(self, message: str, *, status_code: int = 400) -> None:
        super().__init__(message)
        self.status_code = status_code


def _sanitize_voice_name(name: str) -> str:
    cleaned = (name or "").strip().lower()
    if not cleaned or not _VOICE_NAME_RE.match(cleaned) or ".." in cleaned:
        raise VoiceRegistryError(
            "Voice name must be 1-64 chars using only letters, digits, '.', '_', or '-'."
        )
    return cleaned


def _decode_audio_bytes_to_mono_f32(raw_bytes: bytes, *, mime_hint: str = "") -> tuple[np.ndarray, int]:
    """Decode WAV/FLAC/OGG via soundfile, falling back to ffmpeg for MP3/M4A/AAC/WebM."""
    if not raw_bytes:
        raise VoiceRegistryError("Empty audio payload.")
    if len(raw_bytes) > MAX_VOICE_UPLOAD_BYTES:
        raise VoiceRegistryError(
            f"Audio exceeds maximum allowed size of {MAX_VOICE_UPLOAD_BYTES // (1024 * 1024)} MB."
        )

    arr: np.ndarray | None = None
    sr: int = 0
    try:
        arr, sr = sf.read(io.BytesIO(raw_bytes), dtype="float32", always_2d=False)
    except Exception:
        arr = None
        sr = 0

    if arr is None or sr <= 0:
        suffix = ".bin"
        ml = mime_hint.lower()
        for ext, tok in (
            (".mp3", "mpeg"),
            (".mp3", "mp3"),
            (".m4a", "mp4"),
            (".m4a", "m4a"),
            (".aac", "aac"),
            (".webm", "webm"),
            (".ogg", "ogg"),
            (".opus", "opus"),
            (".flac", "flac"),
            (".wav", "wav"),
        ):
            if tok in ml:
                suffix = ext
                break
        with tempfile.NamedTemporaryFile(suffix=suffix, delete=True) as tmp_in:
            tmp_in.write(raw_bytes)
            tmp_in.flush()
            proc = subprocess.run(
                [
                    "ffmpeg",
                    "-hide_banner",
                    "-loglevel",
                    "error",
                    "-y",
                    "-i",
                    tmp_in.name,
                    "-ac",
                    "1",
                    "-ar",
                    "44100",
                    "-f",
                    "wav",
                    "pipe:1",
                ],
                capture_output=True,
                timeout=15,
            )
        if proc.returncode != 0 or not proc.stdout:
            stderr_msg = proc.stderr.decode("utf-8", errors="replace").strip()[:200]
            raise VoiceRegistryError(f"Unsupported or corrupt audio file. {stderr_msg}".strip())
        arr, sr = sf.read(io.BytesIO(proc.stdout), dtype="float32", always_2d=False)

    arr = np.asarray(arr, dtype=np.float32)
    if arr.ndim > 1:
        arr = arr.mean(axis=1)
    arr = np.ascontiguousarray(arr, dtype=np.float32)
    if arr.size == 0 or not np.isfinite(arr).all():
        raise VoiceRegistryError("Decoded audio is empty or contains non-finite samples.")
    dur_s = float(arr.size) / float(sr)
    if dur_s < MIN_VOICE_DURATION_S:
        raise VoiceRegistryError(
            f"Reference audio is too short ({dur_s:.2f}s); minimum is {MIN_VOICE_DURATION_S:.1f}s."
        )
    if dur_s > MAX_VOICE_DURATION_S:
        raise VoiceRegistryError(
            f"Reference audio is too long ({dur_s:.2f}s); maximum is {MAX_VOICE_DURATION_S:.1f}s."
        )
    if sr > MAX_STORED_SR:
        import soxr

        arr = np.ascontiguousarray(soxr.resample(arr, sr, MAX_STORED_SR), dtype=np.float32)
        sr = MAX_STORED_SR
    return arr, int(sr)


def is_inline_audio_data_url(value: object) -> bool:
    return isinstance(value, str) and value.strip().lower().startswith("data:") and ";base64," in value.lower()


def decode_inline_data_url(data_url: str, *, ref_text: str | None = None) -> ResolvedVoice:
    m = _DATA_URL_RE.match(data_url.strip())
    if not m:
        raise VoiceRegistryError("Inline ref_audio must be a valid base64 data URI (data:audio/...;base64,...).")
    mime = (m.group(1) or "audio/wav").strip().lower()
    b64_payload = "".join(m.group(2).split())
    if len(b64_payload) > (MAX_VOICE_UPLOAD_BYTES * 4 // 3) + 16:
        raise VoiceRegistryError("Inline ref_audio exceeds maximum allowed size.")
    try:
        raw = base64.b64decode(b64_payload, validate=True)
    except (binascii.Error, ValueError) as exc:
        raise VoiceRegistryError(f"Invalid base64 in inline ref_audio: {exc}") from exc

    sha = hashlib.sha256(raw).hexdigest()
    arr, sr = _decode_audio_bytes_to_mono_f32(raw, mime_hint=mime)
    wav_t = torch.from_numpy(arr)
    cleaned_ref_text = ref_text.strip() if isinstance(ref_text, str) and ref_text.strip() else None
    return ResolvedVoice(
        voice_name=f"inline-{sha[:16]}",
        voice_created_at=1,
        wav=wav_t,
        sample_rate=sr,
        ref_text=cleaned_ref_text,
    )


class FishVoiceRegistry:
    """Thread-safe persistent voice store backed by ``FISH_VOICES_DIR``."""

    def __init__(self, root_dir: str | None = None) -> None:
        self.root_dir = Path(root_dir or os.environ.get("FISH_VOICES_DIR", "/staging/voices"))
        self._lock = threading.RLock()
        self._wav_cache: dict[tuple[str, int], tuple[torch.Tensor, int]] = {}
        self._default_cache_key: tuple[str, float, float, str] | None = None
        self._default_voice: ResolvedVoice | None = None
        self._auto_lang_cache: dict[str, tuple[tuple[str, float, float, str], ResolvedVoice]] = {}
        try:
            self.root_dir.mkdir(parents=True, exist_ok=True)
        except OSError:
            pass

    def _wav_path(self, voice_id: str) -> Path:
        return self.root_dir / f"{voice_id}.wav"

    def _meta_path(self, voice_id: str) -> Path:
        return self.root_dir / f"{voice_id}.json"

    def _load_meta(self, voice_id: str) -> dict[str, Any] | None:
        mp = self._meta_path(voice_id)
        if not mp.is_file():
            return None
        try:
            data = json.loads(mp.read_text(encoding="utf-8"))
            return data if isinstance(data, dict) else None
        except Exception:
            return None

    def _resolve_env_voice(
        self,
        *,
        audio_env: str,
        text_env: str,
        text_file_env: str,
        name_prefix: str,
        cache_slot: str | None = None,
    ) -> ResolvedVoice | None:
        ref_path = os.environ.get(audio_env, "").strip()
        if not ref_path or not os.path.isfile(ref_path):
            if cache_slot is not None:
                with self._lock:
                    self._auto_lang_cache.pop(cache_slot, None)
            return None
        env_rt = os.environ.get(text_env, "").strip()
        env_rtf = os.environ.get(text_file_env, "").strip()
        ref_text: str | None = env_rt or None
        rtf_mtime = 0.0
        if not ref_text and env_rtf and os.path.isfile(env_rtf):
            rtf_mtime = os.path.getmtime(env_rtf)
            ref_text = Path(env_rtf).read_text(encoding="utf-8").strip() or None
        wav_mtime = os.path.getmtime(ref_path)
        key = (ref_path, wav_mtime, rtf_mtime, ref_text or "")
        with self._lock:
            if cache_slot is None:
                if self._default_cache_key == key and self._default_voice is not None:
                    return self._default_voice
            else:
                cached = self._auto_lang_cache.get(cache_slot)
                if cached is not None and cached[0] == key:
                    return cached[1]
            arr, sr = sf.read(ref_path, dtype="float32", always_2d=False)
            if arr.ndim > 1:
                arr = arr.mean(axis=1)
            arr = np.ascontiguousarray(arr, dtype=np.float32)
            sha = hashlib.sha256(Path(ref_path).read_bytes()).hexdigest()[:12]
            resolved = ResolvedVoice(
                voice_name=f"{name_prefix}-{sha}",
                voice_created_at=int(wav_mtime * 1000),
                wav=torch.from_numpy(arr),
                sample_rate=int(sr),
                ref_text=ref_text,
            )
            if cache_slot is None:
                self._default_cache_key = key
                self._default_voice = resolved
            else:
                self._auto_lang_cache[cache_slot] = (key, resolved)
            return resolved

    def resolve_default_voice(self) -> ResolvedVoice | None:
        return self._resolve_env_voice(
            audio_env="FISH_TTS_REF_AUDIO",
            text_env="FISH_TTS_REF_TEXT",
            text_file_env="FISH_TTS_REF_TEXT_FILE",
            name_prefix="default",
            cache_slot=None,
        )

    def has_auto_voice_pack(self) -> bool:
        for audio_env, _text_env, _rtf_env in _AUTO_LANG_ENV_KEYS.values():
            p = os.environ.get(audio_env, "").strip()
            if p and os.path.isfile(p):
                return True
        return False

    def resolve_auto_voice_for_lang(self, lang: str | None) -> ResolvedVoice | None:
        if not lang:
            return None
        envs = _AUTO_LANG_ENV_KEYS.get(lang.lower())
        if envs is None:
            return None
        audio_env, text_env, rtf_env = envs
        return self._resolve_env_voice(
            audio_env=audio_env,
            text_env=text_env,
            text_file_env=rtf_env,
            name_prefix=f"auto-{lang.lower()}",
            cache_slot=lang.lower(),
        )

    def auto_voice_pack_langs(self) -> list[str]:
        langs: list[str] = []
        for lang, (audio_env, _text_env, _rtf_env) in _AUTO_LANG_ENV_KEYS.items():
            p = os.environ.get(audio_env, "").strip()
            if p and os.path.isfile(p):
                langs.append(lang)
        return langs

    def list_voices(self) -> dict[str, Any]:
        speakers: list[str] = []
        uploaded: list[dict[str, Any]] = []
        default_voice = self.resolve_default_voice()
        if default_voice is not None:
            speakers.append(DEFAULT_VOICE_ID)
            uploaded.append(
                {
                    "id": DEFAULT_VOICE_ID,
                    "name": DEFAULT_VOICE_ID,
                    "is_default": True,
                    "created_at": default_voice.voice_created_at,
                    "sample_rate": default_voice.sample_rate,
                    "duration_s": round(default_voice.wav.numel() / float(default_voice.sample_rate), 2),
                    "ref_text": default_voice.ref_text or "",
                }
            )
        with self._lock:
            if self.root_dir.is_dir():
                for mp in sorted(self.root_dir.glob("*.json")):
                    vid = mp.stem
                    meta = self._load_meta(vid)
                    if not meta or not self._wav_path(vid).is_file():
                        continue
                    speakers.append(vid)
                    uploaded.append(meta)
        return {"voices": speakers, "uploaded_voices": uploaded}

    def save_voice(
        self,
        *,
        name: str,
        raw_bytes: bytes,
        ref_text: str | None = None,
        consent: str = "",
        speaker_description: str | None = None,
        mime_type: str = "audio/wav",
        overwrite: bool = True,
    ) -> dict[str, Any]:
        vid = _sanitize_voice_name(name)
        if vid in _RESERVED_NAMES:
            raise VoiceRegistryError(f"Voice name '{vid}' is reserved.", status_code=400)
        if not overwrite and self._meta_path(vid).exists():
            raise VoiceRegistryError(f"Voice '{vid}' already exists.", status_code=409)

        arr, sr = _decode_audio_bytes_to_mono_f32(raw_bytes, mime_hint=mime_type)
        # Encode canonical mono PCM16 WAV on disk so reloads are instant and lossless.
        buf = io.BytesIO()
        sf.write(buf, arr, sr, format="WAV", subtype="PCM_16")
        wav_bytes = buf.getvalue()
        sha = hashlib.sha256(wav_bytes).hexdigest()
        created_at = int(time.time() * 1000)
        duration_s = round(float(arr.size) / float(sr), 2)
        cleaned_ref_text = ref_text.strip() if isinstance(ref_text, str) and ref_text.strip() else ""

        meta: dict[str, Any] = {
            "id": vid,
            "name": name.strip() or vid,
            "consent": (consent or "").strip(),
            "created_at": created_at,
            "file_size": len(wav_bytes),
            "mime_type": "audio/wav",
            "original_mime_type": mime_type or "",
            "sample_rate": sr,
            "duration_s": duration_s,
            "sha256": sha,
            "ref_text": cleaned_ref_text,
            "embedding_source": "audio",
            "is_default": False,
        }
        if isinstance(speaker_description, str) and speaker_description.strip():
            meta["speaker_description"] = speaker_description.strip()

        with self._lock:
            self.root_dir.mkdir(parents=True, exist_ok=True)
            wav_tmp = self.root_dir / f".{vid}.{created_at}.wav.tmp"
            meta_tmp = self.root_dir / f".{vid}.{created_at}.json.tmp"
            wav_tmp.write_bytes(wav_bytes)
            meta_tmp.write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")
            os.replace(wav_tmp, self._wav_path(vid))
            os.replace(meta_tmp, self._meta_path(vid))
            # Evict old cached tensors for this voice id and warm the new one.
            for k in list(self._wav_cache.keys()):
                if k[0] == vid:
                    self._wav_cache.pop(k, None)
            self._wav_cache[(vid, created_at)] = (torch.from_numpy(arr), sr)
        return meta

    def get_voice(self, name: str) -> ResolvedVoice | None:
        raw = (name or "").strip().lower()
        if not raw:
            return None
        if raw in ("default",):
            return self.resolve_default_voice()
        if not _VOICE_NAME_RE.match(raw) or ".." in raw:
            return None
        with self._lock:
            meta = self._load_meta(raw)
            wp = self._wav_path(raw)
            if not meta or not wp.is_file():
                return None
            created_at = int(meta.get("created_at") or 0)
            cache_key = (raw, created_at)
            cached = self._wav_cache.get(cache_key)
            if cached is None:
                arr, sr = sf.read(str(wp), dtype="float32", always_2d=False)
                if arr.ndim > 1:
                    arr = arr.mean(axis=1)
                cached = (torch.from_numpy(np.ascontiguousarray(arr, dtype=np.float32)), int(sr))
                self._wav_cache[cache_key] = cached
            wav_t, sr = cached
            ref_text = str(meta.get("ref_text") or "").strip() or None
            return ResolvedVoice(
                voice_name=f"user-{raw}",
                voice_created_at=created_at,
                wav=wav_t,
                sample_rate=sr,
                ref_text=ref_text,
            )

    def delete_voice(self, name: str) -> bool:
        vid = _sanitize_voice_name(name)
        if vid in _RESERVED_NAMES:
            raise VoiceRegistryError(f"Built-in voice '{vid}' cannot be deleted.", status_code=403)
        with self._lock:
            wp = self._wav_path(vid)
            mp = self._meta_path(vid)
            existed = wp.exists() or mp.exists()
            if not existed:
                raise VoiceRegistryError(f"Voice '{vid}' not found.", status_code=404)
            wp.unlink(missing_ok=True)
            mp.unlink(missing_ok=True)
            for k in list(self._wav_cache.keys()):
                if k[0] == vid:
                    self._wav_cache.pop(k, None)
            return True


_GLOBAL_REGISTRY: FishVoiceRegistry | None = None
_GLOBAL_LOCK = threading.Lock()


def get_fish_voice_registry() -> FishVoiceRegistry:
    global _GLOBAL_REGISTRY
    if _GLOBAL_REGISTRY is None:
        with _GLOBAL_LOCK:
            if _GLOBAL_REGISTRY is None:
                _GLOBAL_REGISTRY = FishVoiceRegistry()
    return _GLOBAL_REGISTRY
