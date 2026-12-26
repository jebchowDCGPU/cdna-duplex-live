package com.example.omnilive.audio

import org.junit.Assert.*
import org.junit.Test

class PlaybackEnvelopeTest {
    @Test fun audioTracksPartialWritesSilenceAndTailAtBothRates() {
        for (rate in listOf(24000, 44100)) {
            val n = rate / 50
            val levels = PlaybackEnvelope(1, rate, 100)
            val pcm = ByteArray(4 * n)
            for (i in 1 until 2 * n step 2) pcm[i] = -32
            assertNull(levels.at(100))
            levels.append("first", pcm, 0, n)
            assertNull(levels.at(100 + n / 2))
            levels.append("first", pcm, n, n)
            levels.append("second", pcm, 2 * n, 2 * n)
            assertNull(levels.at(99))
            assertEquals(VoiceFrame("first", 1f), levels.at(100 + n - 1))
            assertEquals(VoiceFrame("second", 0f), levels.at(100 + n))
            assertNull(levels.at(100 + n * 2))
        }
    }

    @Test fun oldFramesExpireAndUnsignedHeadWraps() {
        val levels = PlaybackEnvelope(8, 24000, -20)
        repeat(300) { levels.append("$it", ByteArray(2), 0, 2) }
        assertNull(levels.at(-20))
        assertEquals("299", levels.at(279)?.responseId)
        assertNull(levels.at(280))
        val wrapped = PlaybackEnvelope(9, 24000, -4)
        wrapped.append("s", ByteArray(16), 0, 16)
        assertEquals("s", wrapped.at(-1)?.responseId)
        assertEquals("s", wrapped.at(1)?.responseId)
        assertNull(wrapped.at(4))
    }
}
