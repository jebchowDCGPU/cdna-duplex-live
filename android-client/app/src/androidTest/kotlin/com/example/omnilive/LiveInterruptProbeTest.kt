package com.example.omnilive

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import com.example.omnilive.model.CallState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in live verification for the waveform/Stop speaking control. */
class LiveInterruptProbeTest {
    @Test
    fun stopSpeakingInterruptsWithoutEndingSession() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue("Set liveProbe=1 to use the configured LAN duplex server", InstrumentationRegistry.getArguments().getString("liveProbe") == "1")
        val application = instrumentation.targetContext.applicationContext as Application
        instrumentation.uiAutomation.executeShellCommand("pm revoke ${application.packageName} android.permission.RECORD_AUDIO").close()
        val model = LiveViewModel(application)
        try {
            model.updateTextInput("Please count aloud from one to twenty, speaking slowly and clearly.")
            model.sendText()
            await("audio playback") { model.state.value.callState == CallState.SPEAKING }
            model.stopSpeaking()
            await("listening after manual interruption") { model.state.value.callState == CallState.LISTENING }
            Thread.sleep(1500)
            assertTrue("The session should remain open", model.state.value.active)
            assertFalse("Audio must not resume after interruption", model.state.value.callState == CallState.SPEAKING)
            val events = model.state.value.diagnostics.joinToString("\n")
            assertTrue("No cancellation/clear event was observed: $events",
                "\"response_status\":\"cancelled\"" in events || "output_audio_buffer.cleared" in events)
            assertFalse("Unexpected response-not-active error", "response_not_active" in events)
        } finally {
            model.stopCall()
        }
    }

    private fun await(label: String, valueProducer: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 45_000
        do {
            if (valueProducer()) return
            Thread.sleep(100)
        } while (System.currentTimeMillis() < deadline)
        error("Timed out waiting for $label")
    }
}
