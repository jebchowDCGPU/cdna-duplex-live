package com.example.omnilive.audio

import kotlin.math.sqrt

/**
 * Software echo guard for full-duplex speakerphone calls.
 *
 * Keeps exact 320 ms WebSocket framing by replacing low-level residual speaker
 * bleed with silence while playback (or its short acoustic tail) is active.
 * Never activates on earpiece/headphones, and passes loud near-field barge-in
 * speech through untouched.
 */
class SpeakerphoneEchoGuard(
    private val tailHangoverMs: Long = DEFAULT_TAIL_HANGOVER_MS,
) {
    @Volatile private var enabled: Boolean = true
    @Volatile private var speakerOn: Boolean = true
    @Volatile private var playbackActive: Boolean = false
    @Volatile private var playbackLevel: Float = 0f
    @Volatile private var lastPlaybackMs: Long = 0L

    fun setEnabled(value: Boolean) {
        enabled = value
    }

    fun setSpeaker(value: Boolean) {
        speakerOn = value
    }

    fun notePlayback(level: Float, nowMs: Long) {
        playbackActive = true
        playbackLevel = maxOf(level.coerceIn(0f, 1f), playbackLevel * 0.7f)
        lastPlaybackMs = nowMs
    }

    fun notePlaybackActive(active: Boolean, nowMs: Long) {
        playbackActive = active
        if (active) {
            lastPlaybackMs = nowMs
        }
    }

    fun reset() {
        playbackActive = false
        playbackLevel = 0f
        lastPlaybackMs = 0L
    }

    /** Returns original PCM, or all-zero silence of identical length when echo is suppressed. */
    fun process(pcm: ByteArray, nowMs: Long): ByteArray {
        if (!enabled || !speakerOn || pcm.isEmpty()) return pcm
        val sincePlayback = nowMs - lastPlaybackMs
        val inTail = lastPlaybackMs > 0L && sincePlayback in 0..tailHangoverMs
        if (!playbackActive && !inTail) {
            playbackLevel = 0f
            return pcm
        }
        val decay = if (playbackActive) 1f else (1f - sincePlayback.toFloat() / tailHangoverMs.toFloat()).coerceIn(0f, 1f)
        val effectivePlayback = playbackLevel * decay
        val threshold = (BASE_RMS_THRESHOLD + effectivePlayback * PLAYBACK_RMS_WEIGHT)
            .coerceIn(BASE_RMS_THRESHOLD, MAX_RMS_THRESHOLD)
        val rms = pcm16Rms(pcm)
        return if (rms < threshold) ByteArray(pcm.size) else pcm
    }

    companion object {
        const val DEFAULT_TAIL_HANGOVER_MS = 450L
        const val BASE_RMS_THRESHOLD = 0.045f
        const val PLAYBACK_RMS_WEIGHT = 0.14f
        const val MAX_RMS_THRESHOLD = 0.18f

        internal fun pcm16Rms(pcm: ByteArray): Float {
            val samples = pcm.size / 2
            if (samples <= 0) return 0f
            var sumSq = 0.0
            var i = 0
            while (i + 1 < pcm.size) {
                val sample = ((pcm[i].toInt() and 0xff) or (pcm[i + 1].toInt() shl 8)).toShort()
                val norm = sample / 32768.0
                sumSq += norm * norm
                i += 2
            }
            return sqrt(sumSq / samples).toFloat()
        }
    }
}
