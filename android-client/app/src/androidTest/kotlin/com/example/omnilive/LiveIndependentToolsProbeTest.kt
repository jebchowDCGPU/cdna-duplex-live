package com.example.omnilive

import android.app.Application
import android.os.SystemClock
import com.example.omnilive.settings.SettingsStore
import androidx.test.platform.app.InstrumentationRegistry
import com.example.omnilive.model.CallState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in real interaction, not canned model output or a keyword-only transcript check. */
class LiveIndependentToolsProbeTest {
    @Test
    fun parallelSearchesSurviveInterruptionAndReportBack() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue("Set liveProbe=1 to use the configured LAN duplex server", InstrumentationRegistry.getArguments().getString("liveProbe") == "1")
        val application = instrumentation.targetContext.applicationContext as Application
        instrumentation.uiAutomation.executeShellCommand("pm revoke ${application.packageName} android.permission.RECORD_AUDIO").close()
        // Constructor settings are not persisted, so this probe cannot leak its tool set into other tests.
        val model = LiveViewModel(application, SettingsStore(application).load().copy(enabledTools = setOf("web_search")))
        val callsAtInterruption = mutableSetOf<String>()
        val resultsBeforeReport = mutableSetOf<String>()
        try {
            model.updateTextInput(
                "Please use web_search to look up the official Python release notes and the official Kotlin release notes. " +
                    "They are independent searches, so you can do them concurrently. " +
                    "Tell me what actually comes back, with the sources."
            )
            model.sendText()
            await("two independent real search calls", 120_000) {
                val calls = model.state.value.tools.filter { it.name == "web_search" }
                if (calls.isEmpty() && model.state.value.transcripts.any { it.role == "assistant" && it.isFinal }) {
                    error("Fish completed a turn with no actual workers: ${model.state.value.transcripts.filter { it.role == "assistant" }}")
                }
                calls.size >= 2
            }
            val running = await("a running search", 10_000) {
                model.state.value.tools.firstOrNull { it.name == "web_search" && it.status == "running" }
            }
            callsAtInterruption += model.state.value.tools.filter { it.name == "web_search" }.map { it.callId }
            android.util.Log.i("OmniToolLane", "Running request: $running")

            model.updateTextInput("Give me a brief status update while those searches run; please don't start more searches.")
            model.sendText()
            await("assistant narration to interrupt", 45_000) { model.state.value.callState == CallState.SPEAKING }
            model.stopSpeaking()
            Thread.sleep(1500)
            assertTrue("Interruption must leave the session open", model.state.value.active)
            assertFalse("Interruption must not cancel searches", model.state.value.tools.any {
                it.callId in callsAtInterruption && it.status == "cancelled"
            })

            await("both actual search results", 120_000) {
                val searches = model.state.value.tools.filter { it.name == "web_search" }
                searches.size >= 2 && searches.all { it.status == "done" || it.status == "failed" }
            }
            val completed = model.state.value.tools.filter { it.name == "web_search" }
            resultsBeforeReport += completed.map { it.callId }
            completed.forEach { android.util.Log.i("OmniToolLane", "Actual result ${it.callId}: status=${it.status}, output=${it.detail}") }
            assertEquals("Only the two requested searches should exist", 2, completed.size)
            assertTrue("Actual searches should succeed: $completed", completed.all { it.status == "done" })

            val spokenBefore = model.state.value.transcripts.filter { it.role == "assistant" }.map { it.id }.toSet()
            val requestedAt = SystemClock.elapsedRealtime()
            model.updateTextInput("Please report back now using those completed search results, without searching again.")
            model.sendText()
            val report = await("report using accepted results", 90_000) {
                // A new response is required; an earlier status update must not satisfy this wait.
                model.state.value.transcripts.lastOrNull { it.role == "assistant" && it.id !in spokenBefore && it.text.isNotBlank() }
            }
            android.util.Log.i("OmniToolLane", "Report began ${SystemClock.elapsedRealtime() - requestedAt}ms after the request: ${report?.text}")
            assertTrue("The report must use the actual search results: ${report?.text}",
                report?.text?.contains("python", ignoreCase = true) == true || report?.text?.contains("kotlin", ignoreCase = true) == true)
            Thread.sleep(3000)
            model.state.value.transcripts.forEach { android.util.Log.i("OmniToolLane", "TRANSCRIPT ${it.role}: ${it.text}") }
            model.state.value.diagnostics.filter { it.contains("tool") || it.contains("Continuation") }
                .forEach { android.util.Log.i("OmniToolLane", it) }
            assertEquals("Report-back must not launch another search", resultsBeforeReport,
                model.state.value.tools.filter { it.name == "web_search" }.map { it.callId }.toSet())
            val events = model.state.value.diagnostics.joinToString("\n")
            assertFalse("tool_progress losing owning call: $events", "invalid_tool_progress" in events)
            assertFalse("one result must be accepted exactly once: $events", "invalid_function_call_output" in events)
            assertFalse("queued follow-ups must not conflict: $events", "response_already_active" in events)
            assertTrue("Progress must be model-visible and distinct from results", "phone_tool_worker" in events &&
                "executing" in events && "\"type\":\"function_call_output\"" in events)
            assertTrue("The model did not produce a report: ${report?.text}", report?.text?.isNotBlank() == true)
        } catch (error: Throwable) {
            model.state.value.tools.forEach { android.util.Log.e("OmniToolLane", "FAIL TOOL: $it") }
            model.state.value.transcripts.forEach { android.util.Log.e("OmniToolLane", "FAIL TRANSCRIPT ${it.role}: ${it.text}") }
            model.state.value.diagnostics.forEach { android.util.Log.e("OmniToolLane", "FAIL EVENT: $it") }
            throw error
        } finally {
            model.stopCall()
        }
    }

    private fun <T> await(label: String, timeoutMs: Long, valueProducer: () -> T): T {
        val deadline = System.currentTimeMillis() + timeoutMs
        do {
            val value = valueProducer()
            if (value != null && value != false) return value
            Thread.sleep(100)
        } while (System.currentTimeMillis() < deadline)
        error("Timed out waiting for $label")
    }
}
