# Fish S2-Pro voice cloning

## Currently deployed

- Full-duplex pipeline: `fish_realtime_duplex`
- Thinker: `/staging/models/realtime1-mini-thinker-mxfp4-moe`
- Talker: `/staging/models/s2-pro`
- Realtime endpoint: `ws://192.168.12.10:8091/v1/realtime?autostart=0&duplex=1`
- Output: mono PCM16, 44.1 kHz

The server contains a voice registry and inline-clone decoder. This is not just support in a separate standalone TTS endpoint; reference audio is forwarded into the duplex Talker with deterministic voice/cache metadata.

## Registered voice

`GET /v1/audio/voices` currently advertises `default` and `my_yue_demo`.

Existing Cantonese sample:

- Name: `my_yue_demo`
- Duration: 11.48 seconds
- Rate: 24 kHz
- SHA256: `f681923f99d6e689c92bce28ee7da97e45fef6bfcc7b932b7429b1a7de6e5c24`
- Reference text: `每周清洁两次空调滤网，可降低百分之三十嘅耗电量，且吹出嘅空气更清新。`
- Description: `Cantonese studio demo voice`

Select that name as the initial session's `voice`. The app accepted it and received actual 44.1 kHz response audio. This proves configuration forwarding and generation with the registered clone, not a subjective speaker-similarity judgment; no human listening evaluation is claimed.

The app now has a free-form **Voice name** field for this path.

## Inline reference clip

Send on the **first** session update only:

```json
{
  "type": "session.update",
  "session": {
    "model": "/staging/models/realtime1-mini-thinker-mxfp4-moe",
    "voice": "my_yue_demo",
    "ref_audio": "data:audio/wav;base64,<BASE64_AUDIO>",
    "extra_body": {
      "ref_text": "Exact transcript of the reference clip"
    }
  }
}
```

The app supports this through **Settings → Voice cloning → Choose reference audio**, plus its required reference transcript. It reads the selected document only when starting a call and sends it to the configured realtime server. The URI—not base64 audio—is persisted in app-private preferences. On reconnect, resume uses the existing session voice; a fresh session replicates the initial reference setup.

Server validation/behavior:

- Inline audio must be a `data:...;base64,...` URI, not an arbitrary server-side file path.
- Maximum payload is 10 MiB; clip duration must be 0.3–30 seconds.
- WAV/FLAC/OGG decode directly. MP3/M4A/AAC/WebM are handled through the server decoder fallback.
- Stereo input is reduced to mono; rates above 44.1 kHz are downsampled as appropriate.
- Prefer a clean 5–15 second single-speaker clip and an accurate transcript for reliable conditioning.
- `ref_audio_update_unsupported` means the reference cannot be changed after the session opens; `voice_update_after_audio_unsupported` applies a similar output-voice constraint after audio starts.
- Set the clip and name before audio, use authenticated authorized media only, and treat voice similarity/consent separately from technical acceptance.

## Updated S2-Pro app-observed latency

Origin: final speech-containing PCM append, excluding trailing silence. AudioTrack start is client-side initiation, not a physical-speaker measurement.

| Probe | First text | First audio packet | AudioTrack start |
|---|---:|---:|---|
| 1 | 384 ms | 1,800 ms | 1,839 ms |
| 2 | 403 ms | 402 ms | 402 ms |
| 3 | 369 ms | 425 ms | 425 ms |

Text/audio callback ordering can move these milestones by a few milliseconds. Increased first-run voice/TTS warmup is visible; this table is not a controlled SLO benchmark or a subjective cloning-quality evaluation.
