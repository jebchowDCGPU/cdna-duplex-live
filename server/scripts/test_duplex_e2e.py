import asyncio, base64, json, sys, time, wave
import numpy as np
import soundfile as sf
import soxr
import websockets

URL = sys.argv[1] if len(sys.argv) > 1 else "ws://127.0.0.1:8091/v1/realtime?duplex=1&model=/staging/models/realtime1-mini-thinker"
WAV = sys.argv[2] if len(sys.argv) > 2 else "/staging/repos/vllm-omni/tests/assets/minicpmo_4_5/response_required_16k.wav"
OUT = sys.argv[3] if len(sys.argv) > 3 else "/staging/logs/e2e_reply.wav"
SR_IN = 16000
CHUNK_MS = 320
CHUNK_SAMPLES = SR_IN * CHUNK_MS // 1000

async def run_turn(ws, pcm16, speech_dur_s, turn_idx, out_path):
    t0 = time.perf_counter()
    t_speech_end = None
    t_resp_created = None
    t_first_text = None
    t_first_audio = None
    t_done = None
    text_parts = []
    audio_bytes = bytearray()
    out_sr = 24000
    audio_fmt = None
    events_seen = {}
    sample_audio_keys = None
    overlap_log = []

    stop_send = asyncio.Event()
    done_recv = asyncio.Event()

    async def sender():
        nonlocal t_speech_end
        t_send_start = time.perf_counter()
        n_chunks = (len(pcm16) + CHUNK_SAMPLES - 1) // CHUNK_SAMPLES
        speech_end_chunk = int(np.ceil(speech_dur_s * 1000 / CHUNK_MS))
        for i in range(n_chunks):
            if stop_send.is_set():
                break
            chunk = pcm16[i * CHUNK_SAMPLES:(i + 1) * CHUNK_SAMPLES]
            if len(chunk) < CHUNK_SAMPLES:
                chunk = np.pad(chunk, (0, CHUNK_SAMPLES - len(chunk)))
            await ws.send(json.dumps({
                "type": "input_audio_buffer.append",
                "audio": base64.b64encode(chunk.tobytes()).decode("ascii"),
                "format": "pcm16",
                "sample_rate_hz": SR_IN,
            }))
            if i + 1 == speech_end_chunk:
                t_speech_end = time.perf_counter()
                print(f"  [T{turn_idx} +{t_speech_end-t0:5.2f}s] -- end of speech sent")
            delay = (t_send_start + (i + 1) * (CHUNK_MS / 1000.0)) - time.perf_counter()
            if delay > 0:
                await asyncio.sleep(delay)
        sil_b64 = base64.b64encode(np.zeros(CHUNK_SAMPLES, dtype=np.int16).tobytes()).decode("ascii")
        for _ in range(45):
            if stop_send.is_set() or done_recv.is_set():
                break
            await ws.send(json.dumps({
                "type": "input_audio_buffer.append",
                "audio": sil_b64,
                "format": "pcm16",
                "sample_rate_hz": SR_IN,
            }))
            await asyncio.sleep(CHUNK_MS / 1000.0)

    async def receiver():
        nonlocal t_resp_created, t_first_text, t_first_audio, t_done, out_sr, audio_fmt, sample_audio_keys
        deadline = time.perf_counter() + 35.0
        while time.perf_counter() < deadline:
            try:
                raw = await asyncio.wait_for(ws.recv(), timeout=max(0.5, deadline - time.perf_counter()))
            except asyncio.TimeoutError:
                break
            now = time.perf_counter()
            ev = json.loads(raw)
            et = ev.get("type", "?")
            events_seen[et] = events_seen.get(et, 0) + 1
            if et == "overlap.decision":
                dec = ev.get("decision") or ev.get("action") or ev.get("state") or ev.get("label") or ev
                if len(overlap_log) < 25:
                    overlap_log.append((round(now - t0, 2), str(dec)[:60]))
            elif et == "response.created":
                t_resp_created = now
                print(f"  [T{turn_idx} +{now-t0:5.2f}s] <- response.created")
            elif et in ("response.output_text.delta", "response.output_audio_transcript.delta"):
                d = ev.get("delta", "")
                if t_first_text is None and d:
                    t_first_text = now
                    print(f"  [T{turn_idx} +{now-t0:5.2f}s] <- FIRST TEXT ({et}): {d!r}")
                text_parts.append(d)
            elif et in ("response.output_audio.delta", "response.audio.delta"):
                if sample_audio_keys is None:
                    sample_audio_keys = {k: (v if k not in ("delta", "audio") else f"<{len(v)} b64 chars>") for k, v in ev.items()}
                b64 = ev.get("delta") or ev.get("audio") or ""
                if b64:
                    cb = base64.b64decode(b64)
                    if t_first_audio is None:
                        t_first_audio = now
                        sr_ev = ev.get("sample_rate_hz") or ev.get("sample_rate")
                        if sr_ev:
                            out_sr = int(sr_ev)
                        audio_fmt = ev.get("format") or ev.get("audio_format")
                        print(f"  [T{turn_idx} +{now-t0:5.2f}s] <- FIRST AUDIO: {len(cb)} bytes (sr={out_sr}, fmt={audio_fmt})")
                    audio_bytes.extend(cb)
            elif et == "response.done":
                t_done = now
                print(f"  [T{turn_idx} +{now-t0:5.2f}s] <- response.done status={ev.get('response',{}).get('status')}")
                done_recv.set()
                stop_send.set()
                break
            elif et == "error":
                print(f"  [T{turn_idx} +{now-t0:5.2f}s] <- ERROR: {ev}")
                done_recv.set()
                stop_send.set()
                break

    await asyncio.gather(sender(), receiver())
    text = "".join(text_parts)
    if sample_audio_keys:
        print(f"  [T{turn_idx}] Sample audio event keys: {sample_audio_keys}")
    # Check float32 vs int16
    out_dur = 0.0
    rms = 0.0
    if audio_bytes:
        arr_i16 = np.frombuffer(bytes(audio_bytes), dtype=np.int16)
        rms = float(np.sqrt(np.mean((arr_i16.astype(np.float32) / 32768.0) ** 2)))
        out_dur = len(arr_i16) / out_sr
        with wave.open(out_path, "wb") as wf:
            wf.setnchannels(1)
            wf.setsampwidth(2)
            wf.setframerate(out_sr)
            wf.writeframes(bytes(audio_bytes))
    print(f"  [T{turn_idx}] Assistant text: {text!r}")
    print(f"  [T{turn_idx}] Audio: {len(audio_bytes)} bytes ({out_dur:.2f}s as i16@{out_sr}Hz), RMS={rms:.4f}")
    if t_speech_end:
        if t_resp_created:
            print(f"  [T{turn_idx}] Turn-detect (response.created - end_of_speech): {(t_resp_created - t_speech_end)*1000:.0f} ms")
        if t_first_text:
            print(f"  [T{turn_idx}] Thinker TTFT (first_text - end_of_speech):     {(t_first_text - t_speech_end)*1000:.0f} ms")
        if t_first_audio:
            print(f"  [T{turn_idx}] E2E TTFA (first_audio - end_of_speech):        {(t_first_audio - t_speech_end)*1000:.0f} ms")
        if t_first_text and t_first_audio:
            print(f"  [T{turn_idx}] TTS TTFA (first_audio - first_text):           {(t_first_audio - t_first_text)*1000:.0f} ms")
        if t_done:
            print(f"  [T{turn_idx}] Total done (response.done - end_of_speech):    {(t_done - t_speech_end)*1000:.0f} ms")
    print(f"  [T{turn_idx}] Last 4 overlap decisions: {overlap_log[-4:]}")
    return bool(text and audio_bytes and rms > 0.001)

async def main():
    audio, sr = sf.read(WAV, dtype="float32", always_2d=False)
    if audio.ndim > 1:
        audio = audio.mean(axis=1)
    if sr != SR_IN:
        audio = soxr.resample(audio, sr, SR_IN)
    speech_dur_s = len(audio) / SR_IN
    full = np.concatenate([audio, np.zeros(int(SR_IN * 2.5), dtype=np.float32)])
    pcm16 = np.clip(full * 32767.0, -32768, 32767).astype(np.int16)
    print(f"WAV: {WAV} ({speech_dur_s:.2f}s speech)")

    async with websockets.connect(URL, max_size=64 * 1024 * 1024) as ws:
        await ws.send(json.dumps({
            "type": "session.update",
            "session": {
                "modalities": ["audio", "text"],
                "overlap_policy": "turn_controller",
                "instructions": "You are a concise, helpful full-duplex voice assistant. Answer in one short spoken sentence without markdown.",
                "audio": {
                    "input": {"format": {"type": "audio/pcm", "rate": SR_IN}},
                    "output": {"format": {"type": "audio/pcm", "rate": 24000}},
                },
                "extra_body": {"auto_response": True},
            },
        }))
        while True:
            ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=30))
            if ev.get("type") == "session.updated":
                break
        print("\n--- Turn 1 (warm-up) ---")
        ok1 = await run_turn(ws, pcm16, speech_dur_s, 1, OUT)
        await asyncio.sleep(1.0)
        print("\n--- Turn 2 (steady-state latency) ---")
        ok2 = await run_turn(ws, pcm16, speech_dur_s, 2, OUT.replace(".wav", "_t2.wav"))
    return 0 if (ok1 and ok2) else 2

raise SystemExit(asyncio.run(main()))
