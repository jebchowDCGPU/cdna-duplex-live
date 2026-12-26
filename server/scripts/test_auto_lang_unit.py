import os
os.environ["FISH_TTS_REF_AUDIO_YUE"] = "/staging/assets/yue_ref_short_24k.wav"
os.environ["FISH_TTS_REF_TEXT_FILE_YUE"] = "/staging/assets/yue_ref_short_text.txt"
os.environ["FISH_TTS_REF_AUDIO_ZH"] = "/staging/assets/zh_ref_short_24k.wav"
os.environ["FISH_TTS_REF_TEXT_FILE_ZH"] = "/staging/assets/zh_ref_short_text.txt"
os.environ["FISH_TTS_REF_AUDIO_EN"] = "/staging/assets/en_ref_short_24k.wav"
os.environ["FISH_TTS_REF_TEXT_FILE_EN"] = "/staging/assets/en_ref_short_text.txt"

from vllm_omni.model_executor.models.fish_realtime.duplex.voice_registry import (
    detect_tts_language,
    get_fish_voice_registry,
)

cases = [
    ("[soft, calm] 你好，今天天气真不错。", "zh"),
    ("好啦，我明白了。", "zh"),
    ("[warm, friendly] 唔该你啊，我哋听日再倾啦。", "yue"),
    ("你嘅 API key 係 ABC123。", "yue"),
    ("[cheerful, energetic] Hello! Your secret code word is blue mango.", "en"),
    ("Welcome to 香港, have a great day!", "en"),
    ("[gentle] こんにちは、お元気ですか？", None),
    ("안녕하세요, 반갑습니다.", None),
    ("Привет, как дела?", None),
    ("مرحبا كيف حالك", None),
    ("¡Hola! ¿Cómo estás?", None),
    ("Bonjour, comment ça va? Très bien!", None),
    ("12345!", None),
    ("[laugh]", None),
]

for text, expected in cases:
    got = detect_tts_language(text)
    assert got == expected, f"FAIL {text!r}: expected {expected!r}, got {got!r}"
    print(f"OK {got!s:4s} <- {text}")

reg = get_fish_voice_registry()
assert reg.has_auto_voice_pack() is True
assert reg.auto_voice_pack_langs() == ["yue", "zh", "en"]
for lang in ("yue", "zh", "en"):
    rv1 = reg.resolve_auto_voice_for_lang(lang)
    rv2 = reg.resolve_auto_voice_for_lang(lang)
    assert rv1 is not None and rv1 is rv2, f"cache miss for {lang}"
    assert rv1.voice_name.startswith(f"auto-{lang}-")
    assert rv1.ref_text and rv1.wav.numel() > 0 and rv1.sample_rate == 24000
    print(f"PACK {lang}: name={rv1.voice_name} sr={rv1.sample_rate} dur={rv1.wav.numel()/rv1.sample_rate:.2f}s ref_text={rv1.ref_text!r}")

assert reg.resolve_auto_voice_for_lang("ja") is None
assert reg.resolve_auto_voice_for_lang(None) is None
print("ALL_AUTO_LANG_UNIT_TESTS_PASSED")
