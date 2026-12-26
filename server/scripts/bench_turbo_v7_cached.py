import asyncio, base64, json, os, time
import numpy as np, soundfile as sf, websockets

URL = "ws://127.0.0.1:8091/v1/realtime?duplex=1&autostart=0&model=/staging/models/realtime1-mini-thinker-mxfp4-moe"
INPUT_WAV = "/staging/repos/vllm-omni/tests/assets/semantic_vad/complete.wav"

def load_16k(p):
    a, sr = sf.read(p, dtype="float32", always_2d=False)
    if a.ndim > 1:
        a = a.mean(axis=1)
    assert sr == 16000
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
        done = asyncio.Event(); txt = []; t0 = time.monotonic(); fa = None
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
                ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=30))
                et = ev.get("type","")
                if et in ("response.output_text.delta","response.text.delta","response.audio_transcript.delta","response.output_audio_transcript.delta"):
                    if ev.get("delta"): txt.append(ev["delta"])
                elif et in ("response.output_audio.delta","response.audio.delta"):
                    if ev.get("delta") and fa is None: fa = time.monotonic()
                elif et == "response.done":
                    done.set(); break
        await asyncio.gather(send(), recv())
        print(f"[{label}] e2e_ttfa={((fa - (t0+speech_dur))*1000 if fa else -1):.0f}ms text={''.join(txt)!r}", flush=True)

async def main():
    await run_case("en_cached", "Reply in one short natural English sentence.")
    await asyncio.sleep(0.3)
    await run_case("yue_cached", "无论用户讲咩，只用一句简短广东话答（用嘅、唔、係、喺）。")
    await asyncio.sleep(0.3)
    await run_case("zh_cached", "无论用户说什么，只用一句简短普通话回答。")
    await asyncio.sleep(0.3)
    await run_case("ja_textonly", "必ず短い日本語で一文だけ答えてください。")

asyncio.run(main())
