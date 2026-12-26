package com.example.omnilive.audio

import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.sqrt

data class VoiceFrame(val responseId: String, val opening: Float)

/** One writer (playback), one reader (portrait). Only levels are retained, never PCM. */
internal class PlaybackEnvelope(val generation: Long, rate: Int, initialHead: Int) {
    private data class Window(val first: Long, val end: Long, val value: VoiceFrame)
    private val windows = AtomicReferenceArray<Window>(256)
    private val step = (rate / 50).coerceAtLeast(1)
    private var nextFrame = initialHead.toLong() and 0xffffffffL
    @Volatile private var count = 0L

    // Account only for bytes AudioTrack accepted, including short writes.
    fun append(id: String, pcm: ByteArray, offset: Int, size: Int) {
        var pos = offset
        val limit = offset + size - size % 2
        while (pos < limit) {
            val end = minOf(limit, pos + step * 2)
            val frames = (end - pos) / 2
            var sum = 0L
            while (pos < end) {
                val v = (pcm[pos].toInt() and 255) or (pcm[pos + 1].toInt() shl 8)
                sum += v.toLong() * v
                pos += 2
            }
            val rms = sqrt(sum.toDouble() / frames).toFloat() / 32768f
            val opening = ((rms - .008f) * 6.5f).coerceIn(0f, 1f)
            val window = Window(nextFrame, nextFrame + frames, VoiceFrame(id, opening))
            windows.set((count % windows.length()).toInt(), window)
            nextFrame += frames
            count++
        }
    }

    fun at(head: Int): VoiceFrame? {
        val last = count - 1
        val latest = if (last >= 0) windows.get((last % windows.length()).toInt()) else null
        if (latest == null) return null
        // AudioTrack exposes an unsigned 32-bit counter. Unwrap near the last write.
        val frame = latest.end + (head - latest.end.toInt()).toLong()
        if (frame >= latest.end) return null
        for (i in last downTo maxOf(0L, last - windows.length() + 1)) {
            val window = windows.get((i % windows.length()).toInt()) ?: break
            if (frame >= window.first) return window.value.takeIf { frame < window.end }
        }
        return null
    }
}
