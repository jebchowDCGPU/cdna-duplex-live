# Omni Live — frontend design

## Visual language

The app uses an indigo palette with cherry blossom accents, serif headings and Japanese section labels. The [native animated character](docs/LIVE2D_PLAN.md) appears on Live. The voice orb remains available in Live appearance settings.

## 1. Live

**Purpose:** enter and control a hands-free conversation with the least friction.

- Persistent Omni Live mark, session timer, and call status.
- A local animated portrait, silent preview, reduced motion mode and classic audio-reactive orb.
- One-tap **Start live conversation**; no push-to-talk in an active call.
- Assistant caption card and elapsed call time.
- Mute, speaker/earpiece, camera, and end-call controls.
- Camera remains visible but greyed out with an explicit audio-only explanation for Fish.
- Recoverable error and reconnection messages appear without losing conversation controls.

## 2. Conversation

**Purpose:** review captions and diagnose connection behavior.

- Live/final assistant chunks and any user transcription supplied by the server.
- Distinct entry colors, bounded history, and clear-history action.
- Expandable timestamped diagnostics; raw audio/base64 is not rendered or logged.

## 3. Tools

**Purpose:** expose transparent, model-callable actions implemented locally on the phone.

- Calculator (safe arithmetic), current date/time, battery, approximate location, flashlight, and asynchronous public-web fetch with a manual URL tester.
- Per-tool enable switches determine declarations sent at session creation.
- Manual test actions and recent running/success/failure cards mirror model activity.
- Permission requests happen on explicit use, not app launch.
- Camera permission for flashlight is explained separately from unsupported Fish camera inference.

## 4. Settings

**Purpose:** connect without developer tooling and tune spoken interaction.

- WebSocket origin, thinker model, optional API key, and health check.
- Voice selection, 24 kHz/44.1 kHz output-rate configuration, and custom instructions.
- Speech enhancement, default speaker route, and automatic reconnect/session resume.
- Production network/privacy notes and physical-device audio guidance.

## Lifecycle notes

- Calls stop when the activity leaves the foreground in v1; no misleading background-call affordance.
- Calls survive configuration changes, but the real speaker/mic/AEC experience must be accepted on a physical phone rather than inferred from emulator rendering.
