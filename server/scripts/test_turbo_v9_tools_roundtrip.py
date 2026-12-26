import asyncio, base64, json, time
import numpy as np, soundfile as sf, websockets

URL = "ws://127.0.0.1:8091/v1/realtime?duplex=1&autostart=0&model=/staging/models/realtime1-mini-thinker-mxfp4-moe"
WAV = "/staging/logs/_tool_weather.wav"

def load_16k(p):
    a, sr = sf.read(p, dtype="float32", always_2d=False)
    if a.ndim > 1: a = a.mean(axis=1)
    full = np.concatenate([a, np.zeros(int(16000 * 2.5), dtype=np.float32)])
    return np.clip(full * 32767.0, -32768, 32767).astype(np.int16)

async def main():
    async with websockets.connect(URL, max_size=64*1024*1024) as ws:
        await ws.send(json.dumps({
            "type": "session.update",
            "session": {
                "modalities": ["audio", "text"],
                "overlap_policy": "turn_controller",
                "instructions": "You are a helpful voice assistant. Use tools when asked about live weather.",
                "tools": [{
                    "type": "function",
                    "function": {
                        "name": "get_weather",
                        "description": "Get the current weather for a city.",
                        "parameters": {
                            "type": "object",
                            "properties": {"city": {"type": "string"}},
                            "required": ["city"],
                        },
                    },
                }],
                "audio": {
                    "input": {"format": {"type": "audio/pcm", "rate": 16000}},
                    "output": {"format": {"type": "audio/pcm", "rate": 24000}},
                },
                "extra_body": {"auto_response": True},
            },
        }))
        while json.loads(await asyncio.wait_for(ws.recv(), timeout=15)).get("type") != "session.updated":
            pass

        pcm16 = load_16k(WAV)
        done = asyncio.Event(); cid = None; t0 = time.monotonic()
        async def send():
            i = k = 0
            while i < len(pcm16) and not done.is_set():
                c = pcm16[i:i+3200]; i += 3200; k += 1
                await ws.send(json.dumps({"type": "input_audio_buffer.append", "audio": base64.b64encode(c.tobytes()).decode()}))
                w = (t0 + k*0.20) - time.monotonic()
                if w > 0: await asyncio.sleep(w)
        async def recv():
            nonlocal cid
            while True:
                ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=30))
                if ev.get("type") == "response.function_call_arguments.done":
                    cid = ev["call_id"]
                    print("TURN1_CALL:", cid, ev["arguments"], flush=True)
                elif ev.get("type") == "response.done":
                    done.set(); break
        await asyncio.gather(send(), recv())
        assert cid and cid != "call_0"

        await ws.send(json.dumps({
            "type": "conversation.item.create",
            "item": {
                "type": "function_call_output",
                "call_id": cid,
                "output": json.dumps({"city": "Hong Kong", "temp_c": 24, "condition": "cloudy"}),
            },
        }))
        await ws.send(json.dumps({"type": "response.create"}))

        txt = []; abytes = 0
        while True:
            try:
                ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=20))
            except asyncio.TimeoutError:
                print("AFTER_RESPONSE_CREATE: TIMEOUT")
                break
            et = ev.get("type", "")
            if et in ("response.output_text.delta","response.text.delta","response.audio_transcript.delta","response.output_audio_transcript.delta"):
                if ev.get("delta"): txt.append(ev["delta"])
            elif et in ("response.output_audio.delta","response.audio.delta"):
                if ev.get("delta"): abytes += len(base64.b64decode(ev["delta"]))
            elif et == "error":
                print("AFTER_RESPONSE_CREATE ERROR:", ev, flush=True)
                break
            elif et == "response.done":
                print(f"AFTER_RESPONSE_CREATE DONE text={''.join(txt)!r} audio_bytes={abytes}", flush=True)
                break
            else:
                print("EV:", et, flush=True)

asyncio.run(main())
