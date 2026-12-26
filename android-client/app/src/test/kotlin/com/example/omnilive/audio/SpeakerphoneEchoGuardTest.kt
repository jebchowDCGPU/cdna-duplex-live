package com.example.omnilive.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerphoneEchoGuardTest {
    private fun constantPcm(sample: Short, frames: Int = 512): ByteArray {
        val out = ByteArray(frames * 2)
        for (i in 0 until frames) {
            out[i * 2] = (sample.toInt() and 0xff).toByte()
            out[i * 2 + 1] = ((sample.toInt() shr 8) and 0xff).toByte()
        }
        return out
    }

    @Test fun suppressesLowLevelEchoOnSpeakerDuringPlayback() {
        val guard = SpeakerphoneEchoGuard(tailHangoverMs = 450L)
        guard.setEnabled(true)
        guard.setSpeaker(true)
        guard.notePlayback(0.6f, nowMs = 1000L)
        val echo = constantPcm(1500) // ~0.046 RMS < 0.045 + 0.6 * 0.14 = 0.129
        val out = guard.process(echo, nowMs = 1050L)
        assertEquals(echo.size, out.size)
        assertTrue(out.all { it == 0.toByte() })
    }

    @Test fun passesLoudBargeInSpeechThroughDuringPlayback() {
        val guard = SpeakerphoneEchoGuard(tailHangoverMs = 450L)
        guard.setEnabled(true)
        guard.setSpeaker(true)
        guard.notePlayback(0.5f, nowMs = 1000L)
        val speech = constantPcm(8000) // ~0.244 RMS > 0.115
        assertArrayEquals(speech, guard.process(speech, nowMs = 1050L))
    }

    @Test fun neverSuppressesOnHeadphonesOrEarpiece() {
        val guard = SpeakerphoneEchoGuard(tailHangoverMs = 450L)
        guard.setEnabled(true)
        guard.setSpeaker(false)
        guard.notePlayback(0.8f, nowMs = 1000L)
        val quiet = constantPcm(500)
        assertArrayEquals(quiet, guard.process(quiet, nowMs = 1050L))
    }

    @Test fun respectsDisabledSetting() {
        val guard = SpeakerphoneEchoGuard(tailHangoverMs = 450L)
        guard.setEnabled(false)
        guard.setSpeaker(true)
        guard.notePlayback(0.8f, nowMs = 1000L)
        val quiet = constantPcm(500)
        assertArrayEquals(quiet, guard.process(quiet, nowMs = 1050L))
    }

    @Test fun holdsTailHangoverThenReleases() {
        val guard = SpeakerphoneEchoGuard(tailHangoverMs = 450L)
        guard.setEnabled(true)
        guard.setSpeaker(true)
        guard.notePlayback(0.5f, nowMs = 1000L)
        guard.notePlaybackActive(false, nowMs = 1000L)
        val echo = constantPcm(1500) // ~0.046 RMS
        assertTrue(guard.process(echo, nowMs = 1200L).all { it == 0.toByte() })
        assertArrayEquals(echo, guard.process(echo, nowMs = 1500L))
    }
}
