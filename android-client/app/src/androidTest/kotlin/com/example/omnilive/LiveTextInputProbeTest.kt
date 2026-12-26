package com.example.omnilive

import android.Manifest
import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicit server LAN integration tests; microphone access is intentionally revoked. */
class LiveTextInputProbeTest {
    @Test
    fun firstTurnTypedWithoutMicrophoneGetsAnAssistantReply() {
        val model = textOnlyModel()
        try {
            model.updateTextInput("Reply with exactly these words: Text input is ready.")
            model.sendText()
            await("typed message in conversation") {
                model.state.value.transcripts.firstOrNull { it.role == "user" && it.text.contains("Text input is ready") }
            }
            val reply = await("assistant reply to first text turn") {
                model.state.value.transcripts.firstOrNull { it.role == "assistant" && it.isFinal && it.text.isNotBlank() }
            }
            android.util.Log.i("OmniTextProbe", "Text reply: ${reply?.text}")
            assertTrue("Unexpected reply: ${reply?.text}", reply?.text?.contains("Text input is ready") == true)
        } finally {
            model.stopCall()
        }
    }

    @Test
    fun typedTurnInvokesPythonAndContinues() {
        val model = textOnlyModel()
        try {
            model.updateTextInput("Use python_sandbox to print the sum of the squares of the integers one through six. Do not use the calculator. Then tell me the result.")
            model.sendText()
            val tool = await("Python result requested by text") {
                model.state.value.tools.firstOrNull { it.name == "python_sandbox" && it.status == "done" }
            }
            assertTrue("Unexpected Python output: ${tool?.detail}", tool?.detail?.contains("91") == true)
            await("assistant continuation after text tool call") {
                model.state.value.transcripts.any { it.role == "assistant" && it.text.isNotBlank() }
            }
            val errors = model.state.value.diagnostics.filter {
                it.contains("response_create_without_input") || it.contains("response_already_active") ||
                    it.contains("input_audio_buffer_empty") || it.contains("text_only_turn_unsupported")
            }
            assertTrue("Unexpected text continuation errors: $errors", errors.isEmpty())
        } finally {
            model.stopCall()
        }
    }

    private fun textOnlyModel(): LiveViewModel {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue("Set liveProbe=1 to use the configured LAN duplex server", InstrumentationRegistry.getArguments().getString("liveProbe") == "1")
        val application = instrumentation.targetContext.applicationContext as Application
        instrumentation.uiAutomation.executeShellCommand("pm revoke ${application.packageName} ${Manifest.permission.RECORD_AUDIO}").close()
        return LiveViewModel(application).also {
            assertFalse(it.canRecordAudio)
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
