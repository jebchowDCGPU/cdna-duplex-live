import asyncio, base64, json, time, wave
from pathlib import Path
import numpy as np, soundfile as sf, soxr, websockets

URL = "ws://127.0.0.1:8091/v1/realtime?duplex=1&model=/staging/models/realtime1-mini-thinker-mxfp4-moe"
RR = "/staging/repos/vllm-omni/tests/assets/minicpmo_4_5/response_required_16k.wav"
YUE_5S = "/staging/assets/yue_ref_5s_24k.wav"
YUE_5S_TXT = Path("/staging/assets/yue_ref_5s_text.txt").read_text(encoding="utf-8").strip()

async def recv_until_ack(ws):
    msgs = []
    for _ in range(5):
        ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=15))
        msgs.append(ev)
        if ev.get("type") in ("session.updated", "error"):
            return ev
    return msgs[-1]

async def test_guard(label, sess):
    async with websockets.connect(URL) as ws:
        await ws.send(json.dumps({"type": "session.update", "session": sess}))
        ev = await recv_until_ack(ws)
        print(f"[GUARD {label:16s}] type={ev.get('type')} code={ev.get('error',{}).get('code','')} msg={ev.get('error',{}).get('message','')}", flush=True)

async def test_inline():
    audio, sr = sf.read(RR, dtype="float32", always_2d=False)
    if audio.ndim > 1: audio = audio.mean(axis=1)
    if sr != 16000: audio = soxr.resample(audio, sr, 16000)
    dur = len(audio) / 16000
    full = np.concatenate([audio, np.zeros(int(16000 * 2.5), dtype=np.float32)])
    pcm16 = np.clip(full * 32767.0, -32768, 32767).astype(np.int16)
    b64 = base64.b64encode(Path(YUE_5S).read_bytes()).decode("ascii")
    sess = {
        "modalities": ["audio", "text"],
        "overlap_policy": "turn_controller",
        "instructions": "You are a concise, helpful full-duplex voice assistant. Answer in one short spoken sentence without markdown.",
        "audio": {"input": {"format": {"type": "audio/pcm", "rate": 16000}}, "output": {"format": {"type": "audio/pcm", "rate": 24000}}},
        "extra_body": {
            "auto_response": True,
            "ref_audio": f"data:audio/wav;base64,{b64}",
            "ref_text": YUE_5S_TXT,
        },
    }
    async with websockets.connect(URL, max_size=64 * 1024 * 1024) as ws:
        await ws.send(json.dumps({"type": "session.update", "session": sess}))
        ev = await recv_until_ack(ws)
        if ev.get("type") != "session.updated":
            print(f"[INLINE extra_body] ERR: {ev}", flush=True); return
        t_se = t_fa = t_dn = None; txt = []; ab = bytearray(); done = asyncio.Event(); t0 = time.monotonic()
        async def send():
            nonlocal t_se
            i = k = 0
            while i < len(pcm16) and not done.is_set():
                c = pcm16[i:i+3200]; i += 3200; k += 1
                await ws.send(json.dumps({"type": "input_audio_buffer.append", "audio": base64.b64encode(c.tobytes()).decode()}))
                if t_se is None and i/16000 >= dur: t_se = time.monotonic()
                w = (t0 + k * 0.20) - time.monotonic()
                if w > 0: await asyncio.sleep(w)
        async def recv():
            nonlocal t_fa, t_dn
            while True:
                ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=45))
                et = ev.get("type", ""); now = time.monotonic()
                if et in ("response.output_text.delta", "response.text.delta", "response.audio_transcript.delta", "response.output_audio_transcript.delta"):
                    if ev.get("delta"): txt.append(ev["delta"])
                elif et in ("response.output_audio.delta", "response.audio.delta"):
                    b = ev.get("delta") or ev.get("audio") or ""
                    if b:
                        if t_fa is None: t_fa = now
                        ab.extend(base64.b64decode(b))
                elif et == "response.done": t_dn = now; done.set(); break
                elif et == "error": print(f"[INLINE] ERR: {ev}", flush=True); done.set(); break
        await asyncio.gather(send(), recv())
        arr = np.frombuffer(bytes(ab), dtype=np.int16) if ab else np.zeros(0, np.int16)
        rms = float(np.sqrt(np.mean((arr.astype(np.float32) / 32768.0) ** 2))) if arr.size else 0.0
        if ab:
            with wave.open("/staging/logs/turbo_v3_inline.wav", "wb") as wf: wf.setnchannels(1); wf.setsampwidth(2); wf.setframerate(24000); wf.writeframes(bytes(ab))
        print(f"[INLINE extra_body] OK dur={len(arr)/24000:.2f}s rms={rms:.4f} e2e_ttfa={(t_fa-t_se)*1000:.0f}ms done={(t_dn-t_se)*1000:.0f}ms text={''.join(txt)!r}", flush=True)

async def main():
    await test_guard("missing_voice", {"modalities": ["audio", "text"], "voice": "nonexistent_xyz"})
    await test_guard("raw_path_blocked", {"modalities": ["audio", "text"], "extra_body": {"ref_audio": "/etc/passwd"}})
    await test_inline()

asyncio.run(main())
