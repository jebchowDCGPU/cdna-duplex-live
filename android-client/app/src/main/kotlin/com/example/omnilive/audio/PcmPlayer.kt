package com.example.omnilive.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Process
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.abs

/** Bounded streaming PCM player. playedMs is derived from AudioTrack's actual play head. */
class PcmPlayer(
    private val onPlayingChanged: (Boolean) -> Unit,
    private val onOutputLevel: (Float) -> Unit,
    private val onOverflow: (String) -> Unit,
) {
    data class Cursor(val responseId: String, val playedMs: Int)
    private data class Packet(val responseId: String, val generation: Long, val pcm: ByteArray, val rate: Int)

    private val running = AtomicBoolean(true)
    private val generation = AtomicLong(0)
    private val packets = ConcurrentLinkedQueue<Packet>()
    private val signal = Object()
    private var worker: Thread? = null
    @Volatile private var track: AudioTrack? = null
    @Volatile private var envelope: PlaybackEnvelope? = null
    @Volatile private var trackRate = 0
    @Volatile private var playingId: String? = null
    @Volatile private var startHead = 0L
    @Volatile private var writtenFrames = 0L
    private val acceptedFrames = AtomicLong(0)
    private var queuedBytes = AtomicLong(0)
    private var lastPlayedMs = 0
    @Volatile private var activeId: String? = null

    init {
        worker = thread(name = "omni-playback") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            runCatching { run() }.onFailure { if (running.get()) onOverflow("Playback failed: ${it.message ?: "audio device error"}") }
        }
    }

    fun startResponse(id: String) {
        if (activeId != id) {
            acceptedFrames.set(0)
            activeId = id
        }
    }

    fun voiceFrame(): VoiceFrame? {
        val levels = envelope ?: return null
        val output = track ?: return null
        if (!running.get() || levels.generation != generation.get()) return null
        val head = runCatching { output.playbackHeadPosition }.getOrNull() ?: return null
        return levels.at(head)?.takeIf { levels === envelope && generation.get() == levels.generation }
    }

    fun enqueue(responseId: String, pcm: ByteArray, sampleRate: Int) {
        if (!running.get() || responseId != activeId || pcm.isEmpty()) return
        if (queuedBytes.get() > MAX_BUFFERED_BYTES) {
            onOverflow("Network audio exceeded the phone playback buffer; lowering buffer pressure")
            return
        }
        acceptedFrames.addAndGet(pcm.size / 2L)
        queuedBytes.addAndGet(pcm.size.toLong())
        packets += Packet(responseId, generation.get(), pcm, sampleRate)
        synchronized(signal) { signal.notify() }
    }

    /** Generation can finish several seconds before the last sample reaches the play head. */
    fun drained(responseId: String): Boolean {
        if (activeId != responseId || acceptedFrames.get() == 0L) return true
        return playingId == responseId && writtenFrames >= acceptedFrames.get() &&
            headFrames() >= acceptedFrames.get()
    }

    private fun headFrames(): Long {
        val output = track ?: return 0L
        val head = runCatching { output.playbackHeadPosition }.getOrNull() ?: return 0L
        return (head - startHead.toInt()).toLong() and 0xffffffffL
    }

    fun playedMs(responseId: String): Int {
        if (responseId != activeId && responseId != playingId) return lastPlayedMs
        val framesPlayed = if (playingId == responseId) headFrames() else 0L
        val safeFrames = minOf(framesPlayed, writtenFrames)
        return (safeFrames * 1000L / trackRate.coerceAtLeast(1)).toInt().coerceAtLeast(0)
    }

    fun interrupt(responseId: String?): Cursor? {
        generation.incrementAndGet()
        packets.clear(); queuedBytes.set(0)
        val id = responseId ?: activeId ?: playingId
        val cursor = id?.let { Cursor(it, playedMs(it)) }
        runCatching { track?.pause(); track?.flush() }
        lastPlayedMs = cursor?.playedMs ?: 0
        activeId = null; playingId = null; startHead = 0; writtenFrames = 0
        onPlayingChanged(false)
        synchronized(signal) { signal.notify() }
        return cursor
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        generation.incrementAndGet(); packets.clear()
        synchronized(signal) { signal.notify() }
        worker?.join(800); worker = null
        runCatching { track?.stop() }; track?.release(); track = null
    }

    private fun run() {
        while (running.get()) {
            val packet = packets.poll()
            if (packet == null) {
                synchronized(signal) { if (packets.isEmpty() && running.get()) runCatching { signal.wait(150) } }
                continue
            }
            queuedBytes.updateAndGet { (it - packet.pcm.size).coerceAtLeast(0) }
            if (!running.get() || packet.generation != generation.get() || packet.responseId != activeId) continue
            ensureTrack(packet.rate)
            val currentTrack = track ?: continue
            val levels = envelope?.takeIf { it.generation == packet.generation }
                ?: PlaybackEnvelope(packet.generation, packet.rate, currentTrack.playbackHeadPosition)
                    .also { envelope = it }
            if (playingId != packet.responseId) {
                playingId = packet.responseId
                startHead = currentTrack.playbackHeadPosition.toLong()
                writtenFrames = 0
            }
            reportLevel(packet.pcm)
            currentTrack.play()
            if (writtenFrames == 0L) onPlayingChanged(true)
            var offset = 0
            while (running.get() && packet.generation == generation.get() && offset < packet.pcm.size) {
                if (packet.responseId != activeId) break
                val written = currentTrack.write(packet.pcm, offset, packet.pcm.size - offset, AudioTrack.WRITE_NON_BLOCKING)
                if (written > 0) {
                    levels.append(packet.responseId, packet.pcm, offset, written)
                    offset += written
                    writtenFrames += written / 2L
                } else if (written == 0) {
                    runCatching { Thread.sleep(4) }
                } else break
            }
            // The owner closes playback after both response.done and actual track drain.
        }
    }

    private fun ensureTrack(rate: Int) {
        if (track != null && trackRate == rate) return
        envelope = null
        runCatching { track?.stop() }; track?.release(); track = null
        val channel = AudioFormat.CHANNEL_OUT_MONO
        val minBuffer = AudioTrack.getMinBufferSize(rate, channel, AudioFormat.ENCODING_PCM_16BIT)
        track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(channel).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minBuffer, rate / 5 * 2))
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setSessionId(AudioManager.AUDIO_SESSION_ID_GENERATE)
            .build()
        trackRate = rate
    }

    private fun reportLevel(pcm: ByteArray) {
        var peak = 0
        var index = 0
        while (index + 1 < pcm.size) {
            val sample = (pcm[index].toInt() and 0xff) or (pcm[index + 1].toInt() shl 8)
            peak = maxOf(peak, abs(sample))
            index += 64
        }
        onOutputLevel((peak / 32768f).coerceIn(0f, 1f))
    }

    companion object { private const val MAX_BUFFERED_BYTES = 44_100 * 2 * 30 } // Bound fast S2-Pro synthesis to 30 s at 44.1 kHz
}
