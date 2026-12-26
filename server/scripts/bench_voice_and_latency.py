import asyncio, base64, json, sys, time, wave
from pathlib import Path
import numpy as np
import soundfile as sf
import soxr
import websockets
import urllib.request

URL = "ws://127.0.0.1:8091/v1/realtime?duplex=1&model=/staging/models/realtime1-mini-thinker-mxfp4-moe"
RR_WAV = "/staging/repos/vllm-omni/tests/assets/minicpmo_4_5/response_required_16k.wav"
COMP_WAV = "/staging/repos/vllm-omni/tests/assets/semantic_vad/complete.wav"
YUE_REF = "/staging/assets/yue_ref_24k.wav"
YUE_TXT = Path("/staging/assets/yue_ref_text.txt").read_text(encoding="utf-8").strip()
SR_IN = 16000
CHUNK_SAMPLES = 3200  # 200ms

def load_pcm16(path):
    audio, sr = sf.read(path, dtype="float32", always_2d=False)
    if audio.ndim > 1:
        audio = audio.mean(axis=1)
    if sr != SR_IN:
        audio = soxr.resample(audio, sr, SR_IN)
    dur = len(audio) / SR_IN
    full = np.concatenate([audio, np.zeros(int(SR_IN * 2.5), dtype=np.float32)])
    pcm16 = np.clip(full * 32767.0, -32768, 32767).astype(np.int16)
    return pcm16, dur

async def run_turn(ws, pcm16, speech_dur_s, label, out_path):
    t0 = time.monotonic()
    t_speech_end = t_created = t_first_text = t_first_audio = t_done = None
    text_parts = []
    audio_bytes = bytearray()
    out_sr = 44100
    done = asyncio.Event()

    async def sender():
        nonlocal t_speech_end
        idx = 0
        while idx < len(pcm16) and not done.is_set():
            chunk = pcm16[idx:idx + CHUNK_SAMPLES]
            idx += CHUNK_SAMPLES
            await ws.send(json.dumps({
                "type": "input_audio_buffer.append",
                "audio": base64.b64encode(chunk.tobytes()).decode("ascii"),
            }))
            if t_speech_end is None and (idx / SR_IN) >= speech_dur_s:
                t_speech_end = time.monotonic()
            await asyncio.sleep(0.20)  # realtime 200ms pacing

    async def receiver():
        nonlocal t_created, t_first_text, t_first_audio, t_done, out_sr
        while True:
            raw = await asyncio.wait_for(ws.recv(), timeout=45)
            ev = json.loads(raw)
            et = ev.get("type", "")
            now = time.monotonic()
            if et == "response.created":
                if t_created is None:
                    t_created = now
            elif et in ("response.output_text.delta", "response.text.delta", "response.audio_transcript.delta", "response.output_audio_transcript.delta"):
                d = ev.get("delta") or ""
                if d:
                    if t_first_text is None:
                        t_first_text = now
                    text_parts.append(d)
            elif et in ("response.output_audio.delta", "response.audio.delta"):
                b64 = ev.get("delta") or ev.get("audio") or ""
                if b64:
                    cb = base64.b64decode(b64)
                    if t_first_audio is None:
                        t_first_audio = now
                        sr_ev = ev.get("sample_rate_hz") or ev.get("sample_rate")
                        if sr_ev:
                            out_sr = int(sr_ev)
                    audio_bytes.extend(cb)
            elif et == "response.done":
                t_done = now
                done.set()
                break
            elif et == "error":
                print(f"  [{label}] ERROR: {ev}")
                done.set()
                break

    await asyncio.gather(sender(), receiver())
    text = "".join(text_parts)
    out_dur = 0.0
    rms = 0.0
    if audio_bytes:
        arr_i16 = np.frombuffer(bytes(audio_bytes), dtype=np.int16)
        rms = float(np.sqrt(np.mean((arr_i16.astype(np.float32) / 32768.0) ** 2)))
        out_dur = len(arr_i16) / out_sr
        with wave.open(out_path, "wb") as wf:
            wf.setnchannels(1); wf.setsampwidth(2); wf.setframerate(out_sr); wf.writeframes(bytes(audio_bytes))
    td = (t_created - t_speech_end) * 1000 if (t_created and t_speech_end) else -1
    srv_ttft = (t_first_text - t_created) * 1000 if (t_first_text and t_created) else -1
    srv_ttfa = (t_first_audio - t_created) * 1000 if (t_first_audio and t_created) else -1
    tts_ttfa = (t_first_audio - t_first_text) * 1000 if (t_first_audio and t_first_text) else -1
    e2e_ttfa = (t_first_audio - t_speech_end) * 1000 if (t_first_audio and t_speech_end) else -1
    srv_done = (t_done - t_created) * 1000 if (t_done and t_created) else -1
    print(f"[{label}] sr={out_sr} dur={out_dur:.2f}s rms={rms:.4f} | td={td:.0f}ms srv_ttft={srv_ttft:.0f}ms tts_ttfa={tts_ttfa:.0f}ms srv_ttfa={srv_ttfa:.0f}ms e2e_ttfa={e2e_ttfa:.0f}ms srv_done={srv_done:.0f}ms")
    print(f"    text={text!r}")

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
    if "voice" in session_extra:
        sess["voice"] = session_extra["voice"]
    if "ref_audio" in session_extra:
        sess["ref_audio"] = session_extra["ref_audio"]
    if "extra_body" in session_extra:
        sess["extra_body"].update(session_extra["extra_body"])

    async with websockets.connect(URL, max_size=64 * 1024 * 1024) as ws:
        await ws.send(json.dumps({"type": "session.update", "session": sess}))
        while True:
            ev = json.loads(await asyncio.wait_for(ws.recv(), timeout=30))
            if ev.get("type") == "session.updated":
                break
            if ev.get("type") == "error":
                print(f"[{name}] SESSION ERROR: {ev}")
                return
        for t in range(1, turns + 1):
            await run_turn(ws, pcm16, dur, f"{name}#T{t}", f"/staging/logs/{out_prefix}_t{t}.wav")
            if t < turns:
                await asyncio.sleep(0.8)

async def main():
    print("=== 1. DEFAULT YUE VOICE, enable_thinking=True (baseline fast DAC) ===")
    await bench_session("think1_default", RR_WAV, {"extra_body": {"enable_thinking": True}}, "fast_think1", turns=2)
    print("\n=== 2. DEFAULT YUE VOICE, enable_thinking=False (fast voice profile!) ===")
    await bench_session("think0_default", RR_WAV, {"extra_body": {"enable_thinking": False}}, "fast_think0", turns=3)
    print("\n=== 3. UPLOADED CUSTOM VOICE (via /v1/audio/voices) + enable_thinking=False ===")
    await bench_session("custom_upload", RR_WAV, {"voice": "my_yue_demo", "extra_body": {"enable_thinking": False}}, "fast_custom_upload", turns=2)
    print("\n=== 4. INLINE DATA URI VOICE (ref_audio=data:audio/wav;base64,...) + enable_thinking=False ===")
    b64_wav = base64.b64encode(Path(YUE_REF).read_bytes()).decode("ascii")
    await bench_session(
        "inline_uri",
        COMP_WAV,
        {"ref_audio": f"data:audio/wav;base64,{b64_wav}", "extra_body": {"ref_text": YUE_TXT, "enable_thinking": False}},
        "fast_inline_uri",
        turns=2,
    )

asyncio.run(main())
