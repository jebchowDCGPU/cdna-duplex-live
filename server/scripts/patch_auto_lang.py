from pathlib import Path

# 1. Patch voice_registry.py
vr_path = Path("/staging/repos/vllm-omni/vllm_omni/model_executor/models/fish_realtime/duplex/voice_registry.py")
vr = vr_path.read_text(encoding="utf-8")

# Backup once
vr_bak = vr_path.with_suffix(".py.bak_pre_autolang")
if not vr_bak.exists():
    vr_bak.write_text(vr, encoding="utf-8")

assert "def detect_tts_language(" not in vr, "voice_registry.py already patched"

vr_anchor_const = 'DEFAULT_VOICE_ID = "default"\n_RESERVED_NAMES = frozenset({"default", "vivian"})\n'
vr_new_const = '''DEFAULT_VOICE_ID = "default"
_RESERVED_NAMES = frozenset({"default", "vivian"})

_AUTO_LANG_ENV_KEYS: dict[str, tuple[str, str, str]] = {
    "yue": ("FISH_TTS_REF_AUDIO_YUE", "FISH_TTS_REF_TEXT_YUE", "FISH_TTS_REF_TEXT_FILE_YUE"),
    "zh": ("FISH_TTS_REF_AUDIO_ZH", "FISH_TTS_REF_TEXT_ZH", "FISH_TTS_REF_TEXT_FILE_ZH"),
    "en": ("FISH_TTS_REF_AUDIO_EN", "FISH_TTS_REF_TEXT_EN", "FISH_TTS_REF_TEXT_FILE_EN"),
}
_BRACKET_TAG_RE = re.compile(r"\\[[^\\]]*\\]")
_OTHER_SCRIPT_RE = re.compile(
    r"[\\u3040-\\u309f\\u30a0-\\u30ff\\u31f0-\\u31ff\\uff66-\\uff9d"  # Japanese Kana
    r"\\uac00-\\ud7af\\u1100-\\u11ff\\u3130-\\u318f"                  # Korean Hangul
    r"\\u0400-\\u04ff"                                                 # Cyrillic
    r"\\u0600-\\u06ff"                                                 # Arabic
    r"\\u0900-\\u097f"                                                 # Devanagari
    r"\\u0e00-\\u0e7f]"                                                # Thai
)
_CJK_RE = re.compile(r"[\\u4e00-\\u9fff\\u3400-\\u4dbf]")
_YUE_MARKERS_RE = re.compile(r"[嘅唔係喺咗啲冇佢嚟咩噉咁嗰睇畀搵講傾啱諗嘢啩囉喎嘞]")
_LATIN_ASCII_RE = re.compile(r"[A-Za-z]")
_LATIN_EXT_RE = re.compile(r"[\\u00c0-\\u024f¿¡]")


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
'''
assert vr_anchor_const in vr, "anchor const missing in voice_registry.py"
vr = vr.replace(vr_anchor_const, vr_new_const, 1)

vr_anchor_init = """        self._default_cache_key: tuple[str, float, float, str] | None = None
        self._default_voice: ResolvedVoice | None = None"""
vr_new_init = """        self._default_cache_key: tuple[str, float, float, str] | None = None
        self._default_voice: ResolvedVoice | None = None
        self._auto_lang_cache: dict[str, tuple[tuple[str, float, float, str], ResolvedVoice]] = {}"""
assert vr_anchor_init in vr, "anchor init missing in voice_registry.py"
vr = vr.replace(vr_anchor_init, vr_new_init, 1)

vr_anchor_def = """    def resolve_default_voice(self) -> ResolvedVoice | None:
        ref_path = os.environ.get("FISH_TTS_REF_AUDIO", "").strip()
        if not ref_path or not os.path.isfile(ref_path):
            return None
        env_rt = os.environ.get("FISH_TTS_REF_TEXT", "").strip()
        env_rtf = os.environ.get("FISH_TTS_REF_TEXT_FILE", "").strip()
        ref_text: str | None = env_rt or None
        rtf_mtime = 0.0
        if not ref_text and env_rtf and os.path.isfile(env_rtf):
            rtf_mtime = os.path.getmtime(env_rtf)
            ref_text = Path(env_rtf).read_text(encoding="utf-8").strip() or None
        wav_mtime = os.path.getmtime(ref_path)
        key = (ref_path, wav_mtime, rtf_mtime, ref_text or "")
        with self._lock:
            if self._default_cache_key == key and self._default_voice is not None:
                return self._default_voice
            arr, sr = sf.read(ref_path, dtype="float32", always_2d=False)
            if arr.ndim > 1:
                arr = arr.mean(axis=1)
            arr = np.ascontiguousarray(arr, dtype=np.float32)
            sha = hashlib.sha256(Path(ref_path).read_bytes()).hexdigest()[:12]
            resolved = ResolvedVoice(
                voice_name=f"default-{sha}",
                voice_created_at=int(wav_mtime * 1000),
                wav=torch.from_numpy(arr),
                sample_rate=int(sr),
                ref_text=ref_text,
            )
            self._default_cache_key = key
            self._default_voice = resolved
            return resolved"""

vr_new_def = """    def _resolve_env_voice(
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
        return langs"""

assert vr_anchor_def in vr, "anchor resolve_default_voice missing in voice_registry.py"
vr = vr.replace(vr_anchor_def, vr_new_def, 1)

# Expose auto_lang_voices in list_voices return dict
vr_anchor_list = '        return {\n            "speakers": speakers,\n            "voices": uploaded,\n        }'
vr_new_list = '        return {\n            "speakers": speakers,\n            "voices": uploaded,\n            "auto_lang_voices": self.auto_voice_pack_langs(),\n        }'
if vr_anchor_list in vr:
    vr = vr.replace(vr_anchor_list, vr_new_list, 1)

vr_path.write_text(vr, encoding="utf-8")
print("PATCHED voice_registry.py")

# 2. Patch plugin.py
pl_path = Path("/staging/repos/vllm-omni/vllm_omni/model_executor/models/fish_realtime/duplex/plugin.py")
pl = pl_path.read_text(encoding="utf-8")
pl_bak = pl_path.with_suffix(".py.bak_pre_autolang")
if not pl_bak.exists():
    pl_bak.write_text(pl, encoding="utf-8")

assert "fish_auto_lang" not in pl, "plugin.py already patched"

pl_anchor_cfg = """        elif ref_text_str:
            cfg["ref_text"] = ref_text_str"""
pl_new_cfg = """        else:
            if voice_name and voice_name.lower() == "vivian":
                cfg.pop("_resolved_voice", None)
                cfg.pop("voice_name", None)
                cfg.pop("voice_created_at", None)
                if not ref_text_str:
                    cfg.pop("ref_text", None)
            if ref_text_str:
                cfg["ref_text"] = ref_text_str"""
assert pl_anchor_cfg in pl, "anchor cfg missing in plugin.py"
pl = pl.replace(pl_anchor_cfg, pl_new_cfg, 1)

pl_anchor_append = """        resolved_voice = runtime_config.get("_resolved_voice")
        if resolved_voice is None:
            from vllm_omni.model_executor.models.fish_realtime.duplex.voice_registry import (
                get_fish_voice_registry,
            )

            resolved_voice = get_fish_voice_registry().resolve_default_voice()
        if resolved_voice is not None:
            addl["ref_audio_wav"] = resolved_voice.wav
            addl["ref_audio_sr"] = int(resolved_voice.sample_rate)
            addl["voice_name"] = resolved_voice.voice_name
            addl["voice_created_at"] = int(resolved_voice.voice_created_at)
            eff_rt = runtime_config.get("ref_text") or resolved_voice.ref_text
            if isinstance(eff_rt, str) and eff_rt.strip():
                addl["ref_text"] = eff_rt.strip()"""
pl_new_append = """        resolved_voice = runtime_config.get("_resolved_voice")
        if resolved_voice is not None:
            addl["ref_audio_wav"] = resolved_voice.wav
            addl["ref_audio_sr"] = int(resolved_voice.sample_rate)
            addl["voice_name"] = resolved_voice.voice_name
            addl["voice_created_at"] = int(resolved_voice.voice_created_at)
            eff_rt = runtime_config.get("ref_text") or resolved_voice.ref_text
            if isinstance(eff_rt, str) and eff_rt.strip():
                addl["ref_text"] = eff_rt.strip()
            addl["fish_auto_lang"] = False
        else:
            from vllm_omni.model_executor.models.fish_realtime.duplex.voice_registry import (
                get_fish_voice_registry,
            )

            reg = get_fish_voice_registry()
            if reg.has_auto_voice_pack():
                addl["fish_auto_lang"] = True
            else:
                resolved_voice = reg.resolve_default_voice()
                if resolved_voice is not None:
                    addl["ref_audio_wav"] = resolved_voice.wav
                    addl["ref_audio_sr"] = int(resolved_voice.sample_rate)
                    addl["voice_name"] = resolved_voice.voice_name
                    addl["voice_created_at"] = int(resolved_voice.voice_created_at)
                    eff_rt = runtime_config.get("ref_text") or resolved_voice.ref_text
                    if isinstance(eff_rt, str) and eff_rt.strip():
                        addl["ref_text"] = eff_rt.strip()"""
assert pl_anchor_append in pl, "anchor append missing in plugin.py"
pl = pl.replace(pl_anchor_append, pl_new_append, 1)

pl_path.write_text(pl, encoding="utf-8")
print("PATCHED plugin.py")

# 3. Patch stage_input_processors/fish_realtime.py
sip_path = Path("/staging/repos/vllm-omni/vllm_omni/model_executor/stage_input_processors/fish_realtime.py")
sip = sip_path.read_text(encoding="utf-8")
sip_bak = sip_path.with_suffix(".py.bak_pre_autolang")
if not sip_bak.exists():
    sip_bak.write_text(sip, encoding="utf-8")

assert "fish_auto_lang" not in sip, "fish_realtime.py already patched"

sip_anchor_s2 = """        max_new_tokens = _unwrap_scalar(info.get("tts_max_new_tokens"))
        ref_audio = _extract_ref_audio_wav_sr(info)
        ref_text = _unwrap_scalar(info.get("ref_text", info.get("tts_ref_text")))
        if ref_audio is None or not isinstance(ref_text, str) or not ref_text.strip():"""

sip_new_s2 = """        max_new_tokens = _unwrap_scalar(info.get("tts_max_new_tokens"))
        ref_audio = _extract_ref_audio_wav_sr(info)
        ref_text = _unwrap_scalar(info.get("ref_text", info.get("tts_ref_text")))
        voice_name_val = _unwrap_scalar(info.get("voice_name"))
        voice_created_at_val = _unwrap_scalar(info.get("voice_created_at"))
        if (ref_audio is None or not isinstance(ref_text, str) or not ref_text.strip()) and bool(
            _unwrap_scalar(info.get("fish_auto_lang", False))
        ):
            import logging as _lg
            from vllm_omni.model_executor.models.fish_realtime.duplex.voice_registry import (
                detect_tts_language,
                get_fish_voice_registry,
                strip_tts_inline_tags,
            )

            sess_key = str(_unwrap_scalar(info.get("session_id")) or "")
            detected_lang = detect_tts_language(spoken)
            if detected_lang is None:
                stripped_no_tags = strip_tts_inline_tags(spoken)
                has_letters = any(ch.isalpha() for ch in stripped_no_tags)
                if not has_letters and sess_key:
                    detected_lang = _auto_lang_by_session.get(sess_key)
                elif sess_key:
                    _auto_lang_by_session[sess_key] = None
            elif sess_key:
                if len(_auto_lang_by_session) > 256:
                    _auto_lang_by_session.clear()
                _auto_lang_by_session[sess_key] = detected_lang

            auto_rv = get_fish_voice_registry().resolve_auto_voice_for_lang(detected_lang)
            if auto_rv is not None and auto_rv.ref_text:
                ref_audio = (auto_rv.wav, int(auto_rv.sample_rate))
                ref_text = auto_rv.ref_text
                voice_name_val = auto_rv.voice_name
                voice_created_at_val = int(auto_rv.voice_created_at)
                _lg.getLogger(__name__).info(
                    "[AUTO-VOICE] req=%s lang=%s voice=%s",
                    getattr(source_output, "request_id", "?"),
                    detected_lang,
                    voice_name_val,
                )
            else:
                ref_audio = None
                ref_text = None
                _lg.getLogger(__name__).info(
                    "[AUTO-VOICE] req=%s lang=%s voice=text-only",
                    getattr(source_output, "request_id", "?"),
                    detected_lang,
                )
        if ref_audio is None or not isinstance(ref_text, str) or not ref_text.strip():"""

assert sip_anchor_s2 in sip, "anchor s2 missing in fish_realtime.py"
sip = sip.replace(sip_anchor_s2, sip_new_s2, 1)

sip_anchor_dict = """        for key in ("voice_name", "voice_created_at"):
            val = _unwrap_scalar(info.get(key))
            if val is not None:
                s2_clone_info[key] = val"""
sip_new_dict = """        if voice_name_val is not None:
            s2_clone_info["voice_name"] = voice_name_val
        if voice_created_at_val is not None:
            s2_clone_info["voice_created_at"] = voice_created_at_val"""
assert sip_anchor_dict in sip, "anchor dict missing in fish_realtime.py"
sip = sip.replace(sip_anchor_dict, sip_new_dict, 1)

sip_anchor_fn = "\ndef thinker2s2pro("
sip_new_fn = "\n_auto_lang_by_session: dict[str, str | None] = {}\n\n\ndef thinker2s2pro("
assert sip_anchor_fn in sip, "anchor fn missing in fish_realtime.py"
sip = sip.replace(sip_anchor_fn, sip_new_fn, 1)

sip_path.write_text(sip, encoding="utf-8")
print("PATCHED fish_realtime.py")
