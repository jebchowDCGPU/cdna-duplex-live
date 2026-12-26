package com.example.omnilive

import android.app.Application
import com.example.omnilive.settings.SettingsStore
import androidx.test.platform.app.InstrumentationRegistry
import com.example.omnilive.model.CallState
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Real agent search, client result, and source read-back. */
class LiveWebSearchProbeTest {
    @Test
    fun assistantReadsBackSearchResultSource() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue("Set liveProbe=1 for the live web-search check", InstrumentationRegistry.getArguments().getString("liveProbe") == "1")
        val application = instrumentation.targetContext.applicationContext as Application
        instrumentation.uiAutomation.executeShellCommand("pm grant ${application.packageName} android.permission.RECORD_AUDIO").close()
        val original = SettingsStore(application).load()
        val model = LiveViewModel(application)
        model.updateSettings(model.state.value.settings.copy(
            instructions = "Whenever the user asks for a search, you must call web_search. Use its actual results and sources. Do not answer from memory and do not use another tool. Answer concisely in English.",
            enabledTools = setOf("web_search"),
        ))
        try {
            model.startCall()
            await("session ready") { model.state.value.callState == CallState.LISTENING }
            model.replayTestClip("web_search_prompt_16k.wav")
            val tool = await("real model-requested web_search") {
                model.state.value.tools.firstOrNull { it.name == "web_search" && it.status != "running" }
            }
            if (!model.state.value.muted) model.toggleMute()
            android.util.Log.i("OmniSearchProbe", "Tool result: ${tool?.detail}")
            assertTrue("The search failed: ${tool?.detail}", tool?.detail?.startsWith("Search results for") == true)
            assertTrue("Missing direct OpenAI result: ${tool?.detail}", tool?.detail?.contains("openai.com") == true)
            val response = await("assistant's source read-back") {
                model.state.value.transcripts.firstOrNull {
                    it.role == "assistant" && it.text.contains("openai.com", ignoreCase = true)
                }
            }
            android.util.Log.i("OmniSearchProbe", "Assistant: ${response?.text}")
            assertTrue("Missing client continuation", model.state.value.diagnostics.any {
                it.contains("Tool continuation sent=true") || it.contains("Continuation sent=true")
            })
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
