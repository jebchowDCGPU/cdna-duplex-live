import asyncio, base64, json, time
import numpy as np, soundfile as sf, websockets

URL = "ws://127.0.0.1:8091/v1/realtime?duplex=1&autostart=0&model=/staging/models/realtime1-mini-thinker-mxfp4-moe"
WAV = "/staging/logs/_tool_weather.wav"

def load_16k(p):
    a, sr = sf.read(p, dtype="float32", always_2d=False)
    if a.ndim > 1: a = a.mean(axis=1)
    full = np.concatenate([a, np.zeros(int(16000 * 2.5), dtype=np.float32)])
    return np.clip(full * 32767.0, -32768, 32767).astype(np.int16)

async def one_run(idx):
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
        pcm16 = load_16k(WAV); done = asyncio.Event(); cid = None; args = None; txt = []; abytes = 0; t0 = time.monotonic()
        async def send():
            i = k = 0
            while i < len(pcm16) and not done.is_set():
                c = pcm16[i:i+3200]; i += 3200; k += 1
                await ws.send(json.dumps({"type": "input_audio_buffer.append", "audio": base64.b64encode(c.tobytes()).decode()}))
                w = (t0 + k*0.20) - time.monotonic()
                if w > 0: await asyncio.sleep(w)
        async def recv():
            nonlocal cid, args, abytes
            while True:
                ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=20))
                et = ev.get("type","")
                if et == "response.function_call_arguments.done":
                    cid = ev["call_id"]; args = ev["arguments"]
                elif et in ("response.output_text.delta","response.text.delta","response.audio_transcript.delta","response.output_audio_transcript.delta"):
                    if ev.get("delta"): txt.append(ev["delta"])
                elif et in ("response.output_audio.delta","response.audio.delta"):
                    if ev.get("delta"): abytes += len(base64.b64decode(ev["delta"]))
                elif et == "response.done":
                    done.set(); break
                elif et == "error":
                    print(f"[RUN {idx}] ERROR: {ev}", flush=True)
                    done.set(); break
        await asyncio.gather(send(), recv())
        print(f"[RUN {idx}] PASS call_id={cid} args={args} spoken={''.join(txt)!r} audio_bytes={abytes}", flush=True)
        assert cid and cid != "call_0" and abytes == 0
        # Test function_call_output ack
        await ws.send(json.dumps({
            "type": "conversation.item.create",
            "item": {
                "type": "function_call_output",
                "call_id": cid,
                "output": json.dumps({"city": "Hong Kong", "temp_c": 24, "condition": "cloudy"}),
            },
        }))
        ack = json.loads(await asyncio.wait_for(ws.recv(), timeout=10))
        assert ack.get("type") == "conversation.item.added" and ack.get("item", {}).get("call_id") == cid
        print(f"[RUN {idx}] ACK_OK call_id={cid}", flush=True)
        return cid

async def main():
    cids = []
    for i in (1, 2, 3):
        cids.append(await one_run(i))
        await asyncio.sleep(0.3)
    assert len(set(cids)) == 3, f"duplicate call_ids: {cids}"
    print("ALL_3_TOOL_CALL_RUNS_PASSED_UNIQUE_IDS:", cids)

asyncio.run(main())
