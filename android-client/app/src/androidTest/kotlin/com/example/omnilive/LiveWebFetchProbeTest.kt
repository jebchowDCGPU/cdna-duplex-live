package com.example.omnilive

import android.app.Application
import com.example.omnilive.settings.SettingsStore
import androidx.test.platform.app.InstrumentationRegistry
import com.example.omnilive.model.CallState
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Exact LAN/browser round trip for the reported web_fetch behavior. */
class LiveWebFetchProbeTest {
    @Test
    fun assistantReadsBackActualFetchResult() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue("Set liveProbe=1 to use the configured LAN duplex server", InstrumentationRegistry.getArguments().getString("liveProbe") == "1")
        val application = instrumentation.targetContext.applicationContext as Application
        instrumentation.uiAutomation.executeShellCommand("pm grant ${application.packageName} android.permission.RECORD_AUDIO").close()
        val original = SettingsStore(application).load()
        val model = LiveViewModel(application)
        model.updateSettings(model.state.value.settings.copy(
            instructions = "You must call web_fetch whenever the user asks you to read a URL. Never claim the page content before the tool returns. Use its actual title and text, and answer concisely in English.",
            enabledTools = setOf("web_fetch"),
        ))
        try {
            model.startCall()
            await("session ready") { model.state.value.callState == CallState.LISTENING }
            model.replayTestClip("web_fetch_prompt_16k.wav")
            val tool = await("successful Android web_fetch") {
                model.state.value.tools.firstOrNull { it.name == "web_fetch" && it.status != "running" }
            }
            if (!model.state.value.muted) model.toggleMute()
            android.util.Log.i("OmniWebProbe", "Actual tool result: ${tool?.detail}")
            assertTrue("Missing Wikipedia result: ${tool?.detail}", tool?.detail?.contains("Artificial intelligence", ignoreCase = true) == true)
            val response = await("assistant's actual fetch read-back") {
                model.state.value.transcripts.firstOrNull { it.role == "assistant" && it.isFinal && it.text.isNotBlank() }
            }
            android.util.Log.i("OmniWebProbe", "Assistant response: ${response?.text}")
            assertTrue("Assistant did not report the Wikipedia article: ${response?.text}",
                response?.text?.contains("artificial intelligence", ignoreCase = true) == true)
        } finally {
            model.stopCall()
            SettingsStore(application).save(original)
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
