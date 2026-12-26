import asyncio, base64, json, time
import numpy as np, soundfile as sf, websockets

URL = "ws://127.0.0.1:8091/v1/realtime?duplex=1&autostart=0&model=/staging/models/realtime1-mini-thinker-mxfp4-moe"

def load(p):
    a, sr = sf.read(p, dtype="float32", always_2d=False)
    if a.ndim > 1: a = a.mean(axis=1)
    assert sr == 16000
    full = np.concatenate([a, np.zeros(int(16000 * 2.5), dtype=np.float32)])
    return np.clip(full * 32767.0, -32768, 32767).astype(np.int16), len(a)/16000

async def do_turn(ws, wav, label):
    pcm16, dur = load(wav)
    done = asyncio.Event(); txt = []; t0 = time.monotonic()
    async def send():
        i = k = 0
        while i < len(pcm16) and not done.is_set():
            c = pcm16[i:i+3200]; i += 3200; k += 1
            await ws.send(json.dumps({"type": "input_audio_buffer.append", "audio": base64.b64encode(c.tobytes()).decode()}))
            w = (t0 + k*0.20) - time.monotonic()
            if w > 0: await asyncio.sleep(w)
    async def recv():
        while True:
            ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=45))
            et = ev.get("type","")
            if et in ("response.output_text.delta","response.text.delta","response.audio_transcript.delta","response.output_audio_transcript.delta"):
                if ev.get("delta"): txt.append(ev["delta"])
            elif et == "response.done":
                done.set(); break
            elif et == "error":
                print(f"[{label}] ERR: {ev}"); done.set(); break
    await asyncio.gather(send(), recv())
    ans = "".join(txt)
    print(f"[{label}] {ans!r}", flush=True)
    return ans

async def main():
    async with websockets.connect(URL, max_size=64*1024*1024) as ws:
        await ws.send(json.dumps({
            "type": "session.update",
            "session": {
                "modalities": ["audio", "text"],
                "overlap_policy": "turn_controller",
                "instructions": "You are a helpful voice assistant. Reply concisely in English.",
                "audio": {"input": {"format": {"type": "audio/pcm", "rate": 16000}}, "output": {"format": {"type": "audio/pcm", "rate": 24000}}},
                "extra_body": {"auto_response": True},
            },
        }))
        while json.loads(await asyncio.wait_for(ws.recv(), timeout=15)).get("type") != "session.updated":
            pass
        await do_turn(ws, "/staging/logs/_mem_t1.wav", "T1_SET_CODE")
        await asyncio.sleep(1.5)
        ans2 = await do_turn(ws, "/staging/logs/_mem_t2.wav", "T2_ASK_CODE")
        ok = ("blue" in ans2.lower() and "mango" in ans2.lower()) or ("74" in ans2.lower()) or ("seventy" in ans2.lower())
        print("MEMORY CHECK (after 1.5s pause):", "PASS" if ok else "FAIL!")

    # Now test with 0.05s quick follow-up (like real conversation / barge-in right after response.done!)
    async with websockets.connect(URL, max_size=64*1024*1024) as ws:
        await ws.send(json.dumps({
            "type": "session.update",
            "session": {
                "modalities": ["audio", "text"],
                "overlap_policy": "turn_controller",
                "instructions": "You are a helpful voice assistant. Reply concisely in English.",
                "audio": {"input": {"format": {"type": "audio/pcm", "rate": 16000}}, "output": {"format": {"type": "audio/pcm", "rate": 24000}}},
                "extra_body": {"auto_response": True},
            },
        }))
        while json.loads(await asyncio.wait_for(ws.recv(), timeout=15)).get("type") != "session.updated":
            pass
        await do_turn(ws, "/staging/logs/_mem_t1.wav", "Q_T1_SET_CODE")
        ans2 = await do_turn(ws, "/staging/logs/_mem_t2.wav", "Q_T2_ASK_CODE")
        ok = ("blue" in ans2.lower() and "mango" in ans2.lower()) or ("74" in ans2.lower()) or ("seventy" in ans2.lower())
        print("MEMORY CHECK (immediate follow-up):", "PASS" if ok else "FAIL!")

asyncio.run(main())
