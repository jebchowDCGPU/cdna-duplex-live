# App-observed latency results

Measured against `ws://192.168.12.10:8091/v1/realtime?autostart=0&duplex=1` using `/staging/models/realtime1-mini-thinker-mxfp4-moe` and the supplied `response_required_16k.wav` fixture.

The measurement origin is the Android monotonic timestamp immediately after the **last speech-containing PCM packet is accepted by the WebSocket send path**. The trailing digital silence appended after the fixture is explicitly excluded.

| Probe | First text (TTFT) | First audio packet (TTFA) | AudioTrack playback start |
|---|---:|---:|---:|
| 1 — fresh app session | 2,747 ms | 2,816 ms | 2,841 ms |
| 2 — following run | 783 ms | 783 ms | 783 ms |
| 3 — following run | 1,098 ms | 1,096 ms | 1,097 ms |

These are actual UI readings, not values inferred from `response.created` or server `OmniTiming`. Playback start is the client-side `AudioTrack` initiation milestone and is **not** a claim of physical-speaker latency, acoustic echo quality, or a physical-microphone test.

Probe 3 had a 2 ms negative `TTFA - TTFT` difference because the audio-packet callback preceded the transcript callback. In Probe 2, text, audio, and playback initiation coincided within display precision when events arrived in one burst.

The backend restarted independently during the broader test sequence. Treat these as observed examples rather than stable percentiles or a controlled load benchmark. Use repeated probes under the same backend process for any capacity or SLO comparison.

Open **Conversation** in the app to see the latest probe's three timing values. The debug-only **Run response + interruption test** additionally keeps interruption ownership separate so it does not overwrite the original turn's timestamps.

## Updated endpoint: Fish Speech S2-Pro (44.1 kHz)

The same app-observed measurement was repeated after the backend moved to Fish S2-Pro with `my_yue_demo` selected:

| Probe | First text (TTFT) | First audio packet (TTFA) | AudioTrack playback start |
|---|---:|---:|---:|
| 1 | 384 ms | 1,800 ms | 1,839 ms |
| 2 | 403 ms | 402 ms | 402 ms |
| 3 | 369 ms | 425 ms | 425 ms |

The audio events themselves carry `sample_rate_hz=44100`. Response audio continues to arrive incrementally in multiple packets, not only after the whole response is generated. The first and warm timings show that initial processing/codec warmup can differ substantially. These results should not be treated as a controlled comparison with Qwen3-TTS because server versions, models, and runtime conditions changed.
