package com.example.omnilive

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import com.example.omnilive.model.CallState
import org.junit.Assert.assertTrue
import org.junit.Test

@org.junit.Ignore("Intentional LAN integration probe; run separately when the backend and mic permissions are available")
class LiveToolProbeTest {
    @Test
    fun liveAgentCalculatorToolCall() {
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = LiveViewModel(application)
        try {
            model.startCall()
            await("session ready") { model.state.value.callState == CallState.LISTENING }
            model.replayTestClip("calculator_prompt_16k.wav")
            val tool = await("calculator result") {
                model.state.value.tools.firstOrNull { it.name == "calculator" && it.status == "done" }
            }
            android.util.Log.i("OmniToolProbe", "Calculator result accepted: ${tool?.detail}")
            assertTrue(tool?.detail?.contains("107") == true)
            await("assistant continuation") {
                model.state.value.transcripts.any { it.role == "assistant" && it.text.isNotBlank() }
            }
            val errors = model.state.value.diagnostics.filter { it.contains("response_create_without_input") || it.contains("playback_item_not_found") }
            assertTrue("Unexpected continuation errors: $errors", errors.isEmpty())
        } finally {
            model.stopCall()
        }
    }

    private fun <T> await(label: String, valueProducer: () -> T): T {
        val deadline = System.currentTimeMillis() + 60_000
        var last: T?
        do {
            last = valueProducer()
            if (last != null && last != false) return last
            Thread.sleep(100)
        } while (System.currentTimeMillis() < deadline)
        error("Timed out waiting for $label")
    }
}
