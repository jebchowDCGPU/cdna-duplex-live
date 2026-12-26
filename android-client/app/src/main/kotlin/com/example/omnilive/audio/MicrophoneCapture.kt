package com.example.omnilive.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.abs

class MicrophoneCapture(
    private val processing: Boolean,
    private val onPcm: (ByteArray) -> Unit,
    private val onLevel: (Float) -> Unit,
    private val onError: (String) -> Unit,
    private val onStatus: (String) -> Unit = {},
) {
    private val running = AtomicBoolean(false)
    private val muted = AtomicBoolean(false)
    private var worker: Thread? = null
    private var record: AudioRecord? = null

    fun setMuted(value: Boolean) { muted.set(value) }

    @SuppressLint("MissingPermission")
    fun start() {
        if (!running.compareAndSet(false, true)) return
        worker = thread(name = "omni-mic") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            var aec: AcousticEchoCanceler? = null
            var ns: NoiseSuppressor? = null
            val buffer = ShortArray(CHUNK_SAMPLES)
            val pcm = ByteArray(CHUNK_SAMPLES * 2)
            val order = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
            try {
                val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if (minBuffer <= 0) error("Microphone is not supported by this device")
                val audioRecord = AudioRecord(
                    if (processing) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.MIC,
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minBuffer * 2, pcm.size * 2),
                )
                if (audioRecord.state != AudioRecord.STATE_INITIALIZED) error("Could not initialize the microphone")
                record = audioRecord
                if (processing) {
                    aec = runCatching {
                        if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(audioRecord.audioSessionId)?.apply { enabled = true } else null
                    }.getOrNull()
                    ns = runCatching {
                        if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(audioRecord.audioSessionId)?.apply { enabled = true } else null
                    }.getOrNull()
                    val aecState = if (aec?.enabled == true) "enabled" else if (AcousticEchoCanceler.isAvailable()) "failed" else "unavailable"
                    val nsState = if (ns?.enabled == true) "enabled" else if (NoiseSuppressor.isAvailable()) "failed" else "unavailable"
                    // AGC intentionally stays disabled: on speakerphone it amplifies residual echo between phrases.
                    onStatus("Mic FX: source=VOICE_COMMUNICATION, aec=$aecState, ns=$nsState, agc=off")
                } else {
                    onStatus("Mic FX: source=MIC (processing disabled)")
                }
                audioRecord.startRecording()
                var filled = 0
                while (running.get()) {
                    val count = audioRecord.read(buffer, filled, CHUNK_SAMPLES - filled)
                    if (count < 0) {
                        if (count == AudioRecord.ERROR_DEAD_OBJECT) error("Microphone connection was lost")
                        continue
                    }
                    if (count == 0) continue
                    var peak = 0
                    for (i in filled until filled + count) peak = maxOf(peak, abs(buffer[i].toInt()))
                    onLevel((peak / 32768f).coerceIn(0f, 1f))
                    filled += count
                    if (filled == CHUNK_SAMPLES) {
                        order.clear()
                        order.asShortBuffer().put(buffer)
                        if (!muted.get()) onPcm(pcm.copyOf())
                        filled = 0
                    }
                }
            } catch (error: Throwable) {
                if (running.get()) onError(error.message ?: "Microphone failed")
            } finally {
                runCatching { record?.stop() }
                record?.release(); record = null
                aec?.release(); ns?.release()
                running.set(false)
            }
        }
    }

    fun stop() {
        running.set(false)
        record?.stop()
        worker?.join(800)
        worker = null
    }

    companion object {
        const val SAMPLE_RATE = 16000
        const val CHUNK_MS = 320
        const val CHUNK_SAMPLES = SAMPLE_RATE * CHUNK_MS / 1000
    }
}
