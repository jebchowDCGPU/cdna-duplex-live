import asyncio, base64, json, os, time
import numpy as np, soundfile as sf, websockets

URL = "ws://127.0.0.1:8091/v1/realtime?duplex=1&autostart=0&model=/staging/models/realtime1-mini-thinker-mxfp4-moe"
INPUT_WAV = "/staging/repos/vllm-omni/tests/assets/semantic_vad/complete.wav"
OUT_DIR = "/staging/out_audio"
os.makedirs(OUT_DIR, exist_ok=True)

def load_16k(p):
    a, sr = sf.read(p, dtype="float32", always_2d=False)
    if a.ndim > 1:
        a = a.mean(axis=1)
    assert sr == 16000
    full = np.concatenate([a, np.zeros(int(16000 * 2.5), dtype=np.float32)])
    return np.clip(full * 32767.0, -32768, 32767).astype(np.int16), len(a) / 16000.0

async def run_case(label, instructions, voice=None, wav_path=INPUT_WAV, warmup_only=False):
    pcm16, speech_dur = load_16k(wav_path)
    sess = {
        "modalities": ["audio", "text"],
        "overlap_policy": "turn_controller",
        "instructions": instructions,
        "audio": {
            "input": {"format": {"type": "audio/pcm", "rate": 16000}},
            "output": {"format": {"type": "audio/pcm", "rate": 24000}},
        },
        "extra_body": {"auto_response": True},
    }
    if voice:
        sess["voice"] = voice
    async with websockets.connect(URL, max_size=64*1024*1024) as ws:
        await ws.send(json.dumps({"type": "session.update", "session": sess}))
        while True:
            ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=15))
            if ev.get("type") == "session.updated":
                break
            if ev.get("type") == "error":
                raise RuntimeError(f"[{label}] session error: {ev}")

        done = asyncio.Event()
        txt = []
        audio_chunks = []
        t0 = time.monotonic()
        first_audio_t = None
        first_text_t = None

        async def send():
            i = k = 0
            while i < len(pcm16) and not done.is_set():
                c = pcm16[i:i+3200]
                i += 3200
                k += 1
                await ws.send(json.dumps({"type": "input_audio_buffer.append", "audio": base64.b64encode(c.tobytes()).decode()}))
                w = (t0 + k * 0.20) - time.monotonic()
                if w > 0:
                    await asyncio.sleep(w)

        async def recv():
            nonlocal first_audio_t, first_text_t
            while True:
                ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=45))
                et = ev.get("type", "")
                if et in ("response.output_text.delta", "response.text.delta", "response.audio_transcript.delta", "response.output_audio_transcript.delta"):
                    if ev.get("delta"):
                        if first_text_t is None:
                            first_text_t = time.monotonic()
                        txt.append(ev["delta"])
                elif et in ("response.output_audio.delta", "response.audio.delta"):
                    b64 = ev.get("delta") or ""
                    if b64:
                        if first_audio_t is None:
                            first_audio_t = time.monotonic()
                        audio_chunks.append(np.frombuffer(base64.b64decode(b64), dtype=np.int16))
                elif et == "response.done":
                    done.set()
                    break
                elif et == "error":
                    print(f"[{label}] ERR: {ev}", flush=True)
                    done.set()
                    break

        await asyncio.gather(send(), recv())
        out_text = "".join(txt)
        eos_t = t0 + speech_dur
        e2e_ttfa = (first_audio_t - eos_t) * 1000 if first_audio_t else -1
        e2e_ttft = (first_text_t - eos_t) * 1000 if first_text_t else -1
        if audio_chunks:
            wav = np.concatenate(audio_chunks).astype(np.float32) / 32768.0
            dur = len(wav) / 24000.0
            rms = float(np.sqrt(np.mean(wav**2)))
            if not warmup_only:
                sf.write(f"{OUT_DIR}/turbo_v7_{label}.wav", wav, 24000, subtype="PCM_16")
        else:
            dur, rms = 0.0, 0.0
        print(f"[{label}] e2e_ttft={e2e_ttft:.0f}ms e2e_ttfa={e2e_ttfa:.0f}ms dur={dur:.2f}s rms={rms:.4f} text={out_text!r}", flush=True)

async def main():
    # Cold warmup turn for ATD _topk_log_softmax_kernel
    await run_case("warmup", "Reply in one very short English sentence.", warmup_only=True)
    await asyncio.sleep(0.5)
    # 1. English (default auto-voice)
    await run_case("en1", "You are a friendly assistant. ALWAYS reply in natural English in one short sentence.")
    await asyncio.sleep(0.5)
    # 2. Mandarin (default auto-voice)
    await run_case("zh", "你是一个友好的语音助手。不管用户说什么语言，你必须只用简短自然的普通话简体中文回答一句话。")
    await asyncio.sleep(0.5)
    # 3. Cantonese (default auto-voice)
    await run_case("yue", "你係一個親切嘅助手。無論用戶講咩語言，你必須只用簡短自然嘅廣東話白話（用嘅、唔、係、喺、啲）答一句。")
    await asyncio.sleep(0.5)
    # 4. Japanese (default auto-voice -> text-only S2-Pro)
    await run_case("ja", "あなたは親切なアシスタントです。ユーザーが何語を話しても、必ず短い自然な日本語（ひらがな・カタカナを含む）で一文だけ答えてください。")
    await asyncio.sleep(0.5)
    # 5. English repeat (should hit cached auto-en DAC codes!)
    await run_case("en2_cached", "You are a friendly assistant. ALWAYS reply in natural English in one short sentence.")
    await asyncio.sleep(0.5)
    # 6. Custom voice lock test (my_yue_demo speaking English -> MUST stay locked, no [AUTO-VOICE])
    await run_case("custom_lock_en", "You are a friendly assistant. ALWAYS reply in natural English in one short sentence.", voice="my_yue_demo")

asyncio.run(main())
