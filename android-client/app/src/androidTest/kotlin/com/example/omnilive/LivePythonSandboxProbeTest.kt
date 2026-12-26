package com.example.omnilive

import android.app.Application
import com.example.omnilive.settings.SettingsStore
import androidx.test.platform.app.InstrumentationRegistry
import com.example.omnilive.model.CallState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicit LAN integration check: use liveProbe=1 and this class as the test filter. */
class LivePythonSandboxProbeTest {
    @Test
    fun agentExecutesPythonAndContinues() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue("Set liveProbe=1 to use the configured LAN duplex server", InstrumentationRegistry.getArguments().getString("liveProbe") == "1")
        val application = instrumentation.targetContext.applicationContext as Application
        instrumentation.uiAutomation.executeShellCommand("pm grant ${application.packageName} android.permission.RECORD_AUDIO").close()
        val model = LiveViewModel(application, SettingsStore(application).load().copy(enabledTools = setOf("python_sandbox")))
        try {
            model.startCall()
            await("session ready") { model.state.value.callState == CallState.LISTENING }
            model.replayTestClip("python_prompt_16k.wav")
            val tool = await("Python sandbox result") {
                model.state.value.tools.firstOrNull { it.name == "python_sandbox" && it.status == "done" }
            }
            assertTrue("Unexpected Python output: ${tool?.detail}", tool?.detail?.contains("91") == true)
            val assistant = await("assistant read-back of the tool result") {
                model.state.value.transcripts.firstOrNull { it.role == "assistant" && it.text.isNotBlank() }
            }
            assertTrue("The assistant did not read back 91: ${assistant?.text}", assistant?.text?.contains("91") == true)
            assertFalse("The assistant claimed the result was unavailable: ${assistant?.text}",
                assistant?.text?.contains("can't see", ignoreCase = true) == true)
            val errors = model.state.value.diagnostics.filter {
                it.contains("response_create_without_input") || it.contains("response_already_active") ||
                    it.contains("input_audio_buffer_empty") || it.contains("tool_call")
            }
            assertTrue("Unexpected tool continuation errors: $errors", errors.isEmpty())
        } finally {
            model.stopCall()
        }
    }

    private fun <T> await(label: String, valueProducer: () -> T): T {
        val deadline = System.currentTimeMillis() + 90_000
        do {
            val value = valueProducer()
            if (value != null && value != false) return value
            Thread.sleep(100)
        } while (System.currentTimeMillis() < deadline)
        error("Timed out waiting for $label")
    }
}
