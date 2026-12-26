import asyncio, base64, json, time
import numpy as np, soundfile as sf, websockets

URL = "ws://127.0.0.1:8091/v1/realtime?duplex=1&autostart=0&model=/staging/models/realtime1-mini-thinker-mxfp4-moe"
WAV = "/staging/logs/_tool_weather.wav"

def load_16k(p):
    a, sr = sf.read(p, dtype="float32", always_2d=False)
    if a.ndim > 1:
        a = a.mean(axis=1)
    assert sr == 16000
    full = np.concatenate([a, np.zeros(int(16000 * 2.5), dtype=np.float32)])
    return np.clip(full * 32767.0, -32768, 32767).astype(np.int16)

async def run_turn(ws, label):
    pcm16 = load_16k(WAV)
    done = asyncio.Event()
    txt = []
    fn_events = []
    audio_bytes = 0
    t0 = time.monotonic()

    async def send():
        i = k = 0
        while i < len(pcm16) and not done.is_set():
            c = pcm16[i:i+3200]; i += 3200; k += 1
            await ws.send(json.dumps({"type": "input_audio_buffer.append", "audio": base64.b64encode(c.tobytes()).decode()}))
            w = (t0 + k*0.20) - time.monotonic()
            if w > 0: await asyncio.sleep(w)

    async def recv():
        nonlocal audio_bytes
        while True:
            ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=45))
            et = ev.get("type", "")
            if et in ("response.output_text.delta","response.text.delta","response.audio_transcript.delta","response.output_audio_transcript.delta"):
                if ev.get("delta"): txt.append(ev["delta"])
            elif et in ("response.output_audio.delta","response.audio.delta"):
                b64 = ev.get("delta") or ""
                if b64: audio_bytes += len(base64.b64decode(b64))
            elif et in ("response.function_call_arguments.done", "response.output_item.done", "response.output_item.added"):
                if et == "response.function_call_arguments.done":
                    fn_events.append(ev)
                    print(f"[{label}] FN_ARGS_DONE: {ev}", flush=True)
                elif ev.get("item", {}).get("type") == "function_call":
                    print(f"[{label}] {et}: {ev['item']}", flush=True)
            elif et == "conversation.item.created":
                print(f"[{label}] ITEM_CREATED: {ev.get('item', {}).get('type')} call_id={ev.get('item', {}).get('call_id')}", flush=True)
            elif et == "response.done":
                print(f"[{label}] RESPONSE_DONE output_types={[o.get('type') for o in ev.get('response', {}).get('output', [])]}", flush=True)
                done.set()
                break
            elif et == "error":
                print(f"[{label}] ERROR: {ev}", flush=True)
                done.set()
                break

    await asyncio.gather(send(), recv())
    print(f"[{label}] spoken_text={''.join(txt)!r} audio_bytes={audio_bytes} fn_count={len(fn_events)}", flush=True)
    return fn_events

async def main():
    async with websockets.connect(URL, max_size=64*1024*1024) as ws:
        await ws.send(json.dumps({
            "type": "session.update",
            "session": {
                "modalities": ["audio", "text"],
                "overlap_policy": "turn_controller",
                "instructions": "You are a helpful voice assistant. Use available tools when asked about live weather.",
                "tools": [
                    {
                        "type": "function",
                        "function": {
                            "name": "get_weather",
                            "description": "Get the current weather for a city.",
                            "parameters": {
                                "type": "object",
                                "properties": {"city": {"type": "string", "description": "City name"}},
                                "required": ["city"],
                            },
                        },
                    }
                ],
                "audio": {
                    "input": {"format": {"type": "audio/pcm", "rate": 16000}},
                    "output": {"format": {"type": "audio/pcm", "rate": 24000}},
                },
                "extra_body": {"auto_response": True},
            },
        }))
        while True:
            ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=15))
            if ev.get("type") == "session.updated":
                print("SESSION_UPDATED ok")
                break
            if ev.get("type") == "error":
                raise RuntimeError(f"session error: {ev}")

        fn1 = await run_turn(ws, "TURN1_WEATHER")
        assert fn1, "Expected a function_call on TURN1!"
        cid1 = fn1[0]["call_id"]
        assert cid1.startswith("call_") and cid1 != "call_0", f"Expected unique call_id, got {cid1}"

        # Return function_call_output to verify ToolCallLedger accepts our unique call_id!
        await ws.send(json.dumps({
            "type": "conversation.item.create",
            "item": {
                "type": "function_call_output",
                "call_id": cid1,
                "output": json.dumps({"city": "Hong Kong", "temp_c": 24, "condition": "cloudy"}),
            },
        }))
        ack = json.loads(await asyncio.wait_for(ws.recv(), timeout=10))
        print("TOOL_RESULT_ACK:", ack)

        # Second weather turn to verify distinct call_id!
        await asyncio.sleep(0.5)
        fn2 = await run_turn(ws, "TURN2_WEATHER")
        if fn2:
            cid2 = fn2[0]["call_id"]
            assert cid2 != cid1, f"Expected distinct call_ids, got {cid1} == {cid2}"
            print(f"DISTINCT_CALL_IDS_OK: {cid1} != {cid2}")

asyncio.run(main())
