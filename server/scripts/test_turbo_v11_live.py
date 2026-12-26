import asyncio, base64, json, os, time
import numpy as np, soundfile as sf, websockets

URL = "ws://127.0.0.1:8091/v1/realtime?duplex=1&autostart=0&model=/staging/models/realtime1-mini-thinker-mxfp4-moe"
WAV = "/staging/logs/_tool_weather.wav"
OUT_DIR = "/staging/out_audio"
os.makedirs(OUT_DIR, exist_ok=True)

def load_16k(p):
    a, sr = sf.read(p, dtype="float32", always_2d=False)
    if a.ndim > 1: a = a.mean(axis=1)
    full = np.concatenate([a, np.zeros(int(16000 * 2.5), dtype=np.float32)])
    return np.clip(full * 32767.0, -32768, 32767).astype(np.int16)

async def test_text_only():
    async with websockets.connect(URL, max_size=64*1024*1024) as ws:
        await ws.send(json.dumps({
            "type": "session.update",
            "session": {
                "modalities": ["audio", "text"],
                "overlap_policy": "turn_controller",
                "instructions": "You are a helpful voice assistant. Reply concisely in English.",
                "audio": {
                    "input": {"format": {"type": "audio/pcm", "rate": 16000}},
                    "output": {"format": {"type": "audio/pcm", "rate": 24000}},
                },
                "extra_body": {"auto_response": False},
            },
        }))
        while json.loads(await asyncio.wait_for(ws.recv(), timeout=15)).get("type") != "session.updated":
            pass
        await ws.send(json.dumps({
            "type": "conversation.item.create",
            "item": {
                "type": "message",
                "role": "user",
                "content": [{"type": "input_text", "text": "What is 12 times 12? Answer in one short sentence."}],
            },
        }))
        await ws.send(json.dumps({"type": "response.create"}))
        txt = []; chunks = []
        while True:
            ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=30))
            et = ev.get("type","")
            if et in ("response.output_text.delta","response.text.delta","response.audio_transcript.delta","response.output_audio_transcript.delta"):
                if ev.get("delta"): txt.append(ev["delta"])
            elif et in ("response.output_audio.delta","response.audio.delta"):
                if ev.get("delta"): chunks.append(np.frombuffer(base64.b64decode(ev["delta"]), dtype=np.int16))
            elif et == "error":
                raise RuntimeError(f"TEXT_ONLY ERROR: {ev}")
            elif et == "response.done":
                break
        ans = "".join(txt)
        wav = np.concatenate(chunks).astype(np.float32)/32768.0 if chunks else np.zeros(0)
        if wav.size:
            sf.write(f"{OUT_DIR}/turbo_v11_text_only.wav", wav, 24000, subtype="PCM_16")
        print(f"[TEXT_ONLY] dur={wav.size/24000:.2f}s text={ans!r}", flush=True)
        assert "144" in ans or "one hundred forty-four" in ans.lower() or "hundred and forty" in ans.lower(), ans
        assert wav.size > 0, "Expected audio output for text-only turn!"

async def test_tool_roundtrip():
    async with websockets.connect(URL, max_size=64*1024*1024) as ws:
        await ws.send(json.dumps({
            "type": "session.update",
            "session": {
                "modalities": ["audio", "text"],
                "overlap_policy": "turn_controller",
                "instructions": "You are a helpful voice assistant. Always use tools for live weather, and read the tool result clearly in English.",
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
        pcm16 = load_16k(WAV); done = asyncio.Event(); cid = None; t0 = time.monotonic()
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
                et = ev.get("type","")
                if et == "response.function_call_arguments.done":
                    cid = ev["call_id"]
                    print(f"[TOOL_TURN1] call_id={cid} args={ev['arguments']}", flush=True)
                elif et == "response.done":
                    done.set(); break
                elif et == "error":
                    raise RuntimeError(f"TOOL_TURN1 ERROR: {ev}")
        await asyncio.gather(send(), recv())
        assert cid, "No tool call emitted on Turn 1!"

        await ws.send(json.dumps({
            "type": "conversation.item.create",
            "item": {
                "type": "function_call_output",
                "call_id": cid,
                "output": json.dumps({"city": "Hong Kong", "temp_c": 24, "condition": "cloudy"}),
            },
        }))
        await ws.send(json.dumps({"type": "response.create"}))

        txt = []; chunks = []
        while True:
            ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=30))
            et = ev.get("type","")
            if et in ("response.output_text.delta","response.text.delta","response.audio_transcript.delta","response.output_audio_transcript.delta"):
                if ev.get("delta"): txt.append(ev["delta"])
            elif et in ("response.output_audio.delta","response.audio.delta"):
                if ev.get("delta"): chunks.append(np.frombuffer(base64.b64decode(ev["delta"]), dtype=np.int16))
            elif et == "error":
                raise RuntimeError(f"TOOL_READBACK ERROR: {ev}")
            elif et == "response.done":
                break
        ans = "".join(txt)
        wav = np.concatenate(chunks).astype(np.float32)/32768.0 if chunks else np.zeros(0)
        if wav.size:
            sf.write(f"{OUT_DIR}/turbo_v11_tool_readback.wav", wav, 24000, subtype="PCM_16")
        print(f"[TOOL_READBACK] dur={wav.size/24000:.2f}s text={ans!r}", flush=True)
        assert ("24" in ans or "twenty-four" in ans.lower() or "twenty four" in ans.lower()) and "cloud" in ans.lower(), ans
        assert wav.size > 0, "Expected audio output for tool readback!"

async def main():
    await test_text_only()
    await asyncio.sleep(0.5)
    await test_tool_roundtrip()
    print("ALL_LIVE_V11_TESTS_PASSED")

asyncio.run(main())
