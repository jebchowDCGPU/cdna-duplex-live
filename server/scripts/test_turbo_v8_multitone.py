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
    full = np.concatenate([a, np.zeros(int(16000 * 2.5), dtype=np.float32)])
    return np.clip(full * 32767.0, -32768, 32767).astype(np.int16), len(a) / 16000.0

async def run_case(label, instructions):
    pcm16, speech_dur = load_16k(INPUT_WAV)
    async with websockets.connect(URL, max_size=64*1024*1024) as ws:
        await ws.send(json.dumps({
            "type": "session.update",
            "session": {
                "modalities": ["audio", "text"],
                "overlap_policy": "turn_controller",
                "instructions": instructions,
                "audio": {
                    "input": {"format": {"type": "audio/pcm", "rate": 16000}},
                    "output": {"format": {"type": "audio/pcm", "rate": 24000}},
                },
                "extra_body": {"auto_response": True},
            },
        }))
        while json.loads(await asyncio.wait_for(ws.recv(), timeout=15)).get("type") != "session.updated":
            pass
        done = asyncio.Event(); txt = []; chunks = []; t0 = time.monotonic(); fa = None
        async def send():
            i = k = 0
            while i < len(pcm16) and not done.is_set():
                c = pcm16[i:i+3200]; i += 3200; k += 1
                await ws.send(json.dumps({"type": "input_audio_buffer.append", "audio": base64.b64encode(c.tobytes()).decode()}))
                w = (t0 + k*0.20) - time.monotonic()
                if w > 0: await asyncio.sleep(w)
        async def recv():
            nonlocal fa
            while True:
                ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=45))
                et = ev.get("type","")
                if et in ("response.output_text.delta","response.text.delta","response.audio_transcript.delta","response.output_audio_transcript.delta"):
                    if ev.get("delta"): txt.append(ev["delta"])
                elif et in ("response.output_audio.delta","response.audio.delta"):
                    b64 = ev.get("delta") or ""
                    if b64:
                        if fa is None: fa = time.monotonic()
                        chunks.append(np.frombuffer(base64.b64decode(b64), dtype=np.int16))
                elif et == "response.done":
                    done.set(); break
                elif et == "error":
                    print(f"[{label}] ERR: {ev}", flush=True); done.set(); break
        await asyncio.gather(send(), recv())
        out_text = "".join(txt)
        if chunks:
            wav = np.concatenate(chunks).astype(np.float32) / 32768.0
            dur = len(wav)/24000.0; rms = float(np.sqrt(np.mean(wav**2)))
            sf.write(f"{OUT_DIR}/turbo_v8_{label}.wav", wav, 24000, subtype="PCM_16")
        else:
            dur, rms = 0.0, 0.0
        print(f"[{label}] dur={dur:.2f}s rms={rms:.4f} text={out_text!r}", flush=True)

async def main():
    # Cold warmup
    await run_case("warmup", "Reply briefly in English.")
    await asyncio.sleep(0.3)
    # Multi-tone with comma tags in English
    await run_case(
        "multitone_en",
        "Start your reply with '[playful, teasing] ' followed by one short cheerful English sentence, then add a second sentence starting with '[soft, warm] ' wishing them a safe trip home.",
    )
    await asyncio.sleep(0.3)
    # Multi-tone in Mandarin
    await run_case(
        "multitone_zh",
        "必须用普通话回答两句话：第一句用 '[playful, teasing] ' 开头，第二句用 '[soft, warm] ' 开头，祝对方一路平安。",
    )
    await asyncio.sleep(0.3)
    # Multi-tone in Cantonese
    await run_case(
        "multitone_yue",
        "必須用廣東話白話（嘅、唔、係、喺）答兩句：第一句用 '[playful, teasing] ' 開頭，第二句用 '[soft, warm] ' 開頭。",
    )

asyncio.run(main())
