import asyncio, base64, json, time
import numpy as np, soundfile as sf, soxr, websockets

URL = "ws://127.0.0.1:8091/v1/realtime?duplex=1&autostart=0&model=/staging/models/realtime1-mini-thinker-mxfp4-moe"

async def trace(wav_path, label):
    audio, sr = sf.read(wav_path, dtype="float32", always_2d=False)
    if audio.ndim > 1: audio = audio.mean(axis=1)
    if sr != 16000: audio = soxr.resample(audio, sr, 16000)
    dur = len(audio) / 16000
    full = np.concatenate([audio, np.zeros(int(16000 * 2.5), dtype=np.float32)])
    pcm16 = np.clip(full * 32767.0, -32768, 32767).astype(np.int16)

    async with websockets.connect(URL, max_size=64*1024*1024) as ws:
        await ws.send(json.dumps({
            "type": "session.update",
            "session": {
                "modalities": ["audio", "text"],
                "overlap_policy": "turn_controller",
                "instructions": "You are a concise, helpful full-duplex voice assistant. Answer in one short spoken sentence without markdown.",
                "audio": {"input": {"format": {"type": "audio/pcm", "rate": 16000}}, "output": {"format": {"type": "audio/pcm", "rate": 24000}}},
                "extra_body": {"auto_response": True},
            },
        }))
        while json.loads(await asyncio.wait_for(ws.recv(), timeout=15)).get("type") != "session.updated":
            pass
        print(f"\n=== TRACE {label} (speech_dur={dur:.2f}s) ===")
        t0 = time.monotonic(); t_se = None; done = asyncio.Event(); audio_chunks = 0

        async def send():
            nonlocal t_se
            i = k = 0
            while i < len(pcm16) and not done.is_set():
                c = pcm16[i:i+3200]; i += 3200; k += 1
                await ws.send(json.dumps({"type": "input_audio_buffer.append", "audio": base64.b64encode(c.tobytes()).decode()}))
                if t_se is None and i/16000 >= dur:
                    t_se = time.monotonic()
                    print(f"  [+{(t_se-t0)*1000:6.0f}ms] >>> END OF SPEECH SENT", flush=True)
                w = (t0 + k * 0.20) - time.monotonic()
                if w > 0: await asyncio.sleep(w)

        async def recv():
            nonlocal audio_chunks
            while True:
                ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=45))
                et = ev.get("type", ""); now = time.monotonic()
                rel_se = f"{(now-t_se)*1000:+6.0f}ms" if t_se else "  pre "
                if et == "overlap.decision":
                    meta = ev.get("metadata", {})
                    if (t_se and now >= t_se - 0.5) or ev.get("decision") != "listen":
                        print(f"  [+{(now-t0)*1000:6.0f}ms | se {rel_se}] overlap={ev.get('decision')} raw={meta.get('turn_controller_event', ev.get('event',''))} reason={ev.get('reason','')}", flush=True)
                elif et in ("response.created", "response.done"):
                    print(f"  [+{(now-t0)*1000:6.0f}ms | se {rel_se}] {et}", flush=True)
                    if et == "response.done": done.set(); break
                elif et in ("response.output_text.delta", "response.output_audio_transcript.delta"):
                    print(f"  [+{(now-t0)*1000:6.0f}ms | se {rel_se}] TEXT: {ev.get('delta','')!r}", flush=True)
                elif et == "response.output_audio.delta":
                    audio_chunks += 1
                    ad = ev.get("metadata", {}).get("audio_duration_ms")
                    if audio_chunks <= 5:
                        print(f"  [+{(now-t0)*1000:6.0f}ms | se {rel_se}] AUDIO#{audio_chunks}: dur={ad}ms bytes={len(base64.b64decode(ev['delta']))}", flush=True)
        await asyncio.gather(send(), recv())

async def main():
    await trace("/staging/repos/vllm-omni/tests/assets/minicpmo_4_5/response_required_16k.wav", "response_required_16k")
    await trace("/staging/repos/vllm-omni/tests/assets/semantic_vad/complete.wav", "complete.wav")

asyncio.run(main())
