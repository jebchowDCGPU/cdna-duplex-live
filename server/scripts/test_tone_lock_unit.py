import os
os.environ["FISH_TONE_STATE_LOCK"] = "1"
from vllm_omni.model_executor.models.fish_realtime.duplex.output_router import FishRealtimeOutputRouter

def stream_chunks(tokens, *, starts_in_think=False):
    r = FishRealtimeOutputRouter(starts_in_think=starts_in_think, tts_mode="sentence", min_clause_chars=8)
    out = []
    spoken = []
    for i, t in enumerate(tokens):
        res = r.feed(t, is_final=(i == len(tokens) - 1))
        out.extend(res.tts_chunks)
        spoken.append(res.spoken_delta)
    return out, "".join(spoken), r

# 1. Multi-word tag with comma streamed token-by-token -> NEVER splits inside [...]
chunks, transcript, _ = stream_chunks(["[play", "ful, ", "teasing] ", "Hey there, ", "you really ", "thought so? ", "Come on now, ", "tell me more."])
print("1. comma tag:", chunks)
assert chunks == [
    "[playful, teasing] Hey there,",
    "[playful, teasing] you really thought so?",
    "[playful, teasing] Come on now,",
    "[playful, teasing] tell me more.",
], chunks
assert transcript == "[playful, teasing] Hey there, you really thought so? Come on now, tell me more.", transcript

# 2. Multiple tones shifting in one turn
chunks, _, _ = stream_chunks([
    "[soft] Good morning my friend. ",
    "How did you sleep? ",
    "[excited] Guess what happened today! ",
    "We finally finished it! ",
    "[neutral] Anyway, back to work. ",
    "What is next on the list?",
])
print("2. multi-tone shift:", chunks)
assert chunks == [
    "[soft] Good morning my friend.",
    "[soft] How did you sleep?",
    "[excited] Guess what happened today!",
    "[excited] We finally finished it!",
    "[neutral] Anyway, back to work.",
    "What is next on the list?",
], chunks

# 3. One-shot SFX does NOT overwrite locked tone and does NOT repeat
chunks, _, _ = stream_chunks([
    "[warm, calm] That is really funny. ",
    "[laugh] I did not expect that. ",
    "Tell me the whole story.",
])
print("3. oneshot sfx:", chunks)
assert chunks == [
    "[warm, calm] That is really funny.",
    "[laugh] I did not expect that.",
    "[warm, calm] Tell me the whole story.",
], chunks

# 4. Mixed style + SFX persists only style portion
chunks, _, _ = stream_chunks([
    "[warm, laughing] Oh my goodness! ",
    "That actually worked out.",
])
print("4. mixed style+sfx:", chunks)
assert chunks == [
    "[warm, laughing] Oh my goodness!",
    "[warm] That actually worked out.",
], chunks

# 5a. Comma-separated tone switch
chunks, _, _ = stream_chunks([
    "[excited] Wait for this. ",
    "Come closer, [whispering] it is a secret. ",
    "Do not tell anyone else.",
])
print("5a. comma tone switch:", chunks)
assert chunks == [
    "[excited] Wait for this.",
    "[excited] Come closer,",
    "[whispering] it is a secret.",
    "[whispering] Do not tell anyone else.",
], chunks

# 5b. True mid-clause tone switch (no comma before new tag)
chunks, _, _ = stream_chunks([
    "[excited] Wait for this. ",
    "Come closer [whispering] it is a secret. ",
    "Do not tell anyone else.",
])
print("5b. mid-clause switch:", chunks)
assert chunks == [
    "[excited] Wait for this.",
    "[excited] Come closer [whispering] it is a secret.",
    "[whispering] Do not tell anyone else.",
], chunks

# 6. Pure tag-only chunk stays attached until real words arrive
chunks, _, _ = stream_chunks(["[playful, ", "teasing, ", "soft]", " ", "こんにちは、", "今日もいい天気ですね！"])
print("6. tag-only wait:", chunks)
assert len(chunks) >= 1 and chunks[0].startswith("[playful, teasing, soft] こんにちは"), chunks
assert all(not c.strip().startswith("teasing") for c in chunks), chunks

# 7. Pure SFX final turn still flushes cleanly
chunks, _, _ = stream_chunks(["[sigh]"])
print("7. pure sfx final:", chunks)
assert chunks == ["[sigh]"], chunks

# 8. Turn reset clears active tone lock
r = FishRealtimeOutputRouter(starts_in_think=False, tts_mode="sentence", min_clause_chars=8)
r.feed("[excited] Hello everyone today!", is_final=True)
assert r._active_tone_tag == "[excited]"
r.reset(starts_in_think=False)
assert r._active_tone_tag is None
res = r.feed("Plain next turn here.", is_final=True)
assert res.tts_chunks == ("Plain next turn here.",), res.tts_chunks

# 9. Safety valve for runaway unclosed bracket (>80 chars)
unclosed = "[" + "a" * 90 + ", done now."
chunks, _, _ = stream_chunks([unclosed])
print("9. unclosed valve:", len(chunks), chunks[0][:20])
assert len(chunks) >= 1

print("ALL_TONE_LOCK_UNIT_TESTS_PASSED")
