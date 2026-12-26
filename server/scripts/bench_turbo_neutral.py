import asyncio, base64, json, time, wave
from pathlib import Path
import numpy as np, soundfile as sf, soxr, websockets

URL = "ws://127.0.0.1:8091/v1/realtime?duplex=1&model=/staging/models/realtime1-mini-thinker-mxfp4-moe"
RR_WAV = "/staging/repos/vllm-omni/tests/assets/minicpmo_4_5/response_required_16k.wav"
COMP_WAV = "/staging/repos/vllm-omni/tests/assets/semantic_vad/complete.wav"
YUE_5S = "/staging/assets/yue_ref_5s_24k.wav"
YUE_5S_TXT = Path("/staging/assets/yue_ref_5s_text.txt").read_text(encoding="utf-8").strip()
SR_IN = 16000
CHUNK_SAMPLES = 3200  # 200ms

def load_pcm16(path):
    audio, sr = sf.read(path, dtype="float32", always_2d=False)
    if audio.ndim > 1: audio = audio.mean(axis=1)
    if sr != SR_IN: audio = soxr.resample(audio, sr, SR_IN)
    dur = len(audio) / SR_IN
    full = np.concatenate([audio, np.zeros(int(SR_IN * 2.5), dtype=np.float32)])
    return np.clip(full * 32767.0, -32768, 32767).astype(np.int16), dur

async def run_turn(ws, pcm16, speech_dur_s, label, out_path):
    t_se = t_cr = t_ft = t_fa = t_dn = None
    text_parts, audio_bytes = [], bytearray()
    out_sr = 44100
    done = asyncio.Event()
    t0 = time.monotonic()

    async def sender():
        nonlocal t_se
        idx = k = 0
        while idx < len(pcm16) and not done.is_set():
            chunk = pcm16[idx:idx + CHUNK_SAMPLES]
            idx += CHUNK_SAMPLES; k += 1
            await ws.send(json.dumps({
                "type": "input_audio_buffer.append",
                "audio": base64.b64encode(chunk.tobytes()).decode("ascii"),
            }))
            if t_se is None and (idx / SR_IN) >= speech_dur_s:
                t_se = time.monotonic()
            w = (t0 + k * 0.20) - time.monotonic()
            if w > 0: await asyncio.sleep(w)

    async def receiver():
        nonlocal t_cr, t_ft, t_fa, t_dn, out_sr
        while True:
            ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=45))
            et = ev.get("type", ""); now = time.monotonic()
            if et == "response.created" and t_cr is None: t_cr = now
            elif et in ("response.output_text.delta", "response.text.delta", "response.audio_transcript.delta", "response.output_audio_transcript.delta"):
                d = ev.get("delta") or ""
                if d:
                    if t_ft is None: t_ft = now
                    text_parts.append(d)
            elif et in ("response.output_audio.delta", "response.audio.delta"):
                b64 = ev.get("delta") or ev.get("audio") or ""
                if b64:
                    cb = base64.b64decode(b64)
                    if t_fa is None:
                        t_fa = now
                        sr_ev = ev.get("sample_rate_hz") or ev.get("sample_rate")
                        if sr_ev: out_sr = int(sr_ev)
                    audio_bytes.extend(cb)
            elif et == "response.done":
                t_dn = now; done.set(); break
            elif et == "error":
                print(f"  [{label}] ERROR: {ev}"); done.set(); break

    await asyncio.gather(sender(), receiver())
    out_dur = rms = 0.0
    if audio_bytes:
        arr = np.frombuffer(bytes(audio_bytes), dtype=np.int16)
        rms = float(np.sqrt(np.mean((arr.astype(np.float32) / 32768.0) ** 2)))
        out_dur = len(arr) / out_sr
        with wave.open(out_path, "wb") as wf:
            wf.setnchannels(1); wf.setsampwidth(2); wf.setframerate(out_sr); wf.writeframes(bytes(audio_bytes))
    td = (t_cr - t_se) * 1000 if (t_cr and t_se) else -1
    sttft = (t_ft - t_cr) * 1000 if (t_ft and t_cr) else -1
    ttst = (t_fa - t_ft) * 1000 if (t_fa and t_ft) else -1
    sttfa = (t_fa - t_cr) * 1000 if (t_fa and t_cr) else -1
    ettfa = (t_fa - t_se) * 1000 if (t_fa and t_se) else -1
    sdn = (t_dn - t_cr) * 1000 if (t_dn and t_cr) else -1
    print(f"[{label:16s}] dur={out_dur:4.2f}s rms={rms:.4f} | td={td:5.0f}ms srv_ttft={sttft:4.0f}ms tts_ttfa={ttst:4.0f}ms srv_ttfa={sttfa:4.0f}ms e2e_ttfa={ettfa:5.0f}ms srv_done={sdn:5.0f}ms")
    print(f"    text={''.join(text_parts)!r}")

async def bench_session(name, wav_path, session_extra, out_prefix, turns=2):
    pcm16, dur = load_pcm16(wav_path)
    sess = {
        "modalities": ["audio", "text"],
        "overlap_policy": "turn_controller",
        "instructions": "You are a concise, helpful full-duplex voice assistant. Answer in one short spoken sentence without markdown.",
        "audio": {
            "input": {"format": {"type": "audio/pcm", "rate": SR_IN}},
            "output": {"format": {"type": "audio/pcm", "rate": 44100}},
        },
        "extra_body": {"auto_response": True},
    }
    sess.update(session_extra)
    async with websockets.connect(URL, max_size=64 * 1024 * 1024) as ws:
        await ws.send(json.dumps({"type": "session.update", "session": sess}))
        while True:
            ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=30))
            if ev.get("type") == "session.updated": break
            if ev.get("type") == "error":
                print(f"[{name}] SESSION ERROR: {ev}"); return
        for t in range(1, turns + 1):
            await run_turn(ws, pcm16, dur, f"{name}#T{t}", f"/staging/logs/{out_prefix}_t{t}.wav")
            if t < turns: await asyncio.sleep(0.8)

async def main():
    print("=== 1. DEFAULT YUE 5.65s VOICE (THINKING ON, MTP-2, TUNED MoE/GEMM, DAC GRAPHS) - response_required_16k ===")
    await bench_session("turbo_rr", RR_WAV, {}, "turbo_v3_rr", turns=3)
    print("\n=== 2. DEFAULT YUE 5.65s VOICE - complete.wav ===")
    await bench_session("turbo_comp", COMP_WAV, {}, "turbo_v3_comp", turns=2)
    print("\n=== 3. UPLOADED CUSTOM VOICE (my_yue_demo) via /v1/audio/voices ===")
    await bench_session("turbo_upload", RR_WAV, {"voice": "my_yue_demo"}, "turbo_v3_upload", turns=2)
    print("\n=== 4. INLINE DATA URI (yue_ref_5s_24k.wav) ===")
    b64_wav = base64.b64encode(Path(YUE_5S).read_bytes()).decode("ascii")
    await bench_session(
        "turbo_inline",
        RR_WAV,
        {"ref_audio": f"data:audio/wav;base64,{b64_wav}", "extra_body": {"auto_response": True, "ref_text": YUE_5S_TXT}},
        "turbo_v3_inline",
        turns=1,
    )

asyncio.run(main())
