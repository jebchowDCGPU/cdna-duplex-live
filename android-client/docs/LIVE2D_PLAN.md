# Omni Live · Android character

The new Live screen uses native Android Canvas and Compose. It has no Live2D or Cubism dependencies, model files, SDK or runtime. The original Cubism proposal has been superseded. This first version uses a portrait adapted from the supplied image with mesh controls and procedural facial animation. It cannot load Cubism models. Artwork rights are separate from renderer licensing. Confirm the right to distribute the character before public release.

[Live screen](images/companion-live.png) · [Silent emulator demo](images/companion-preview.mp4)

## Try it offline

1. Choose **Live → Preview** for a silent scripted conversation. It cycles through expressions for about 19 seconds. Stop preview returns to idle. Preview has no server, microphone, audio or tool dependency.
2. Use the sliders at the top right or **Settings → Live appearance** to switch between Character, Reduced motion and Classic orb. The choice persists between launches. Reduced motion removes swaying and falling petals. Facial expressions and speech movement continue.
3. During a real session, use the caption control to stop speech without ending the call. The bottom controls stay in view. The Chat tab holds transcripts and diagnostics. Settings retains the debug audio tests, which still require a live connection.

## How it works

- [LiveScreen](../app/src/main/kotlin/com/example/omnilive/ui/LiveScreen.kt) separates the preview from live session state. [AvatarStage](../app/src/main/kotlin/com/example/omnilive/ui/components/AvatarStage.kt) draws the scene while the Live tab is resumed. It targets about 16 updates per second at rest and 31 during speech.
- [PortraitRig](../app/src/main/kotlin/com/example/omnilive/avatar/PortraitRig.kt) uses a weighted mesh for neck rotation, gaze, brow position, hair, shoulder and jaw motion. Lids, cheek color and mouth shapes are drawn in portrait coordinates. Recalibrate the controls when changing the 1254 × 1254 portrait.
- [PlaybackEnvelope](../app/src/main/kotlin/com/example/omnilive/audio/PlaybackEnvelope.kt) indexes RMS energy for PCM16 writes by playback frame, using windows of up to 20 ms. The renderer samples the current AudioTrack head. The ring retains only levels and response IDs. An interrupt changes the playback generation so stale levels stop driving the mouth. This is amplitude-based lip sync, without phoneme recognition or acoustic latency correction.
- [ExpressionPolicy](../app/src/main/kotlin/com/example/omnilive/avatar/Expression.kt) looks for English, Chinese and Cantonese cues in available transcripts, preferring the response currently playing over newer text. The eight expressions are calm, warm, delighted, amused, curious, surprised, concerned and apologetic. The rules can miss sarcasm and context. With no matched cue the character stays neutral. Mic activity affects listening posture only.
- Server protocol, model prompts, tool-call handling and debug probes are unchanged. No additional network services, camera inputs or permissions are used.

## Validation

Run `.\gradlew.bat --offline :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest`. With both debug APKs installed, run `adb shell am instrument -w -e class com.example.omnilive.ui.LiveScreenTest ai.vllm.fishlive.test/androidx.test.runner.AndroidJUnitRunner` for offline UI checks. Other instrumentation classes include live probes.

On a physical phone when the server returns, compare Character with Classic orb for English and Cantonese replies. Test headphone and speaker routes, playback tails, barge-in, mute, reconnect and ten minutes of continuous use. Check lip timing against audible speech and watch for underruns or latency changes. The silent preview cannot validate these.

## Artwork

The built-in imagegen tool produced the [portrait](../app/src/main/res/drawable-nodpi/companion.png) from the user's reference and the original [dusk background](../app/src/main/res/drawable-nodpi/sakura_dusk.png).

<details>
<summary>Portrait prompt</summary>

Edit this exact attached anime character into a clean high resolution transparent PNG cutout for a speaking portrait in an Android app. Preserve her exact distinctive design, front three-quarter facing slightly left, green gold sparkling eyes, dusky blue charcoal long hair with fine mint streaks, layered bangs and flyaway crown, gray plaid blazer, white collar and dark teal top. Show from crown to mid-chest only, no hands, no bag, no background, no halo, no text. Enlarge her face, ensure the eyes and brows are clearly readable, show the face nearly frontally with head upright, direct eye contact, calm kind neutral expression, tiny fine closed mouth line. Face skin smooth even pale peach across the mouth. Beautiful precise crisp thin anime line art, soft cel shading and detailed luminous irises like the reference. Keep all hair and shoulders completely inside the edges except where the bust is cropped straight across at the bottom of the canvas. Centered and balanced. Fill a nearly square canvas. Transparent background including between hair locks.

</details>

<details>
<summary>Background prompt</summary>

Square, full bleed Japanese anime background art for a premium conversational mobile app. A magical quiet spring evening in a hillside town in Japan, atmospheric soft focus. Rich deep midnight indigo sky overhead with pinprick stars, dusky blue into lilac and a slim luminous peach apricot sunset horizon at two-thirds height. Tiny glowing slender crescent moon high in the upper left quadrant. Dark layers of traditional Japanese tiled roofs and a few softly glowing amber windows low down. Frame only the outer edges with elegant overhanging branches of pale blush pink sakura blossoms, particularly upper right corner and mid left, a few windblown petals and a few soft luminous specks. Cinematic hand painted watercolor anime background, dreamy atmospheric depth, soft gouache texture. Very dark navy along top 12 percent and bottom edge. Keep middle fifty percent quiet open sky, main decorative interest at left and right edges as a foreground portrait will be overlaid in center later. Beautiful restrained composition. Pure environment only, no foreground character, no people, no text, no UI, no frames, no watermark.

</details>
