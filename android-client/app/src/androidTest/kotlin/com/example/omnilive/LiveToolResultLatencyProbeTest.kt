package com.example.omnilive

import android.app.Application
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.example.omnilive.settings.SettingsStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Opt-in live probe for "the agent did not respond as soon as the search result returned".
 * No follow-up turn is typed after the question: the assistant must report on its own.
 */
class LiveToolResultLatencyProbeTest {
    @Test
    fun assistantReportsSearchResultWithoutFurtherPrompting() {
        assumeTrue("Set liveProbe=1 to use the configured LAN duplex server", InstrumentationRegistry.getArguments().getString("liveProbe") == "1")
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = LiveViewModel(application, SettingsStore(application).load().copy(enabledTools = setOf("web_search"), reconnect = false))
        try {
            model.updateTextInput("Use web_search to find the official OpenAI website, then tell me what you found.")
            model.sendText()
            val tool = await("search to finish", 90_000) {
                model.state.value.tools.firstOrNull { it.name == "web_search" && it.status != "running" }
            }
            val finishedAt = SystemClock.elapsedRealtime()
            val spokenBefore = model.state.value.transcripts.filter { it.role == "assistant" }.map { it.id }.toSet()
            val report = await("an assistant report with no further prompt", 60_000) {
                model.state.value.transcripts.lastOrNull { it.role == "assistant" && it.id !in spokenBefore && it.text.isNotBlank() }
            }
            val latency = SystemClock.elapsedRealtime() - finishedAt
            android.util.Log.i("OmniToolLatency", "Search ${tool?.status}; report text arrived ${latency}ms later: ${report?.text}")
            model.state.value.diagnostics.filter { it.contains("Continuation") || it.contains("gate") }
                .forEach { android.util.Log.i("OmniToolLatency", it) }
            assertTrue("Search should succeed: ${tool?.detail}", tool?.status == "done")
            assertTrue("The report arrived ${latency}ms after the result", latency < 15_000)
            assertTrue("The report should cite the real result: ${report?.text}", report?.text?.contains("openai", ignoreCase = true) == true)
            assertFalse("Unexpected error: ${model.state.value.error}", model.state.value.error != null)
        } finally {
            model.stopCall()
        }
    }

    private fun <T> await(label: String, timeoutMs: Long, valueProducer: () -> T): T {
        val deadline = System.currentTimeMillis() + timeoutMs
        do {
            val value = valueProducer()
            if (value != null && value != false) return value
            Thread.sleep(50)
        } while (System.currentTimeMillis() < deadline)
        error("Timed out waiting for $label")
    }
}
