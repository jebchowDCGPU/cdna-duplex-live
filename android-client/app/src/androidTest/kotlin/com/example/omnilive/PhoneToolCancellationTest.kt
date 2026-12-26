package com.example.omnilive

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phone execution isolation, independent of whether a model happens to call a tool. */
class PhoneToolCancellationTest {
    @Test
    fun cancellingSelectedPythonWorkerDoesNotCancelOtherWorker() {
        val application = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val model = LiveViewModel(application)
        val execute = LiveViewModel::class.java.getDeclaredMethod(
            "executeTool", String::class.java, JsonObject::class.java,
            Boolean::class.javaPrimitiveType, String::class.java, Long::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        try {
            execute.invoke(model, "python_sandbox", JsonObject(mapOf(
                "code" to JsonPrimitive("import time\ntime.sleep(4)\nprint('cancelled worker must not be accepted')")
            )), true, "probe_first", 0L)
            val first = model.state.value.tools.single()
            execute.invoke(model, "python_sandbox", JsonObject(mapOf(
                "code" to JsonPrimitive("print('second worker completed')")
            )), true, "probe_second", 0L)
            val second = model.state.value.tools.first { it.callId != first.callId }
            Thread.sleep(700)
            model.cancelTool(first.callId)
            assertEquals("cancelled", model.state.value.tools.first { it.callId == first.callId }.status)
            val surviving = await("non-cancelled Python worker result") {
                model.state.value.tools.firstOrNull { it.callId == second.callId && it.status != "running" }
            } ?: error("Second worker disappeared after cancelling the first")
            assertEquals("The other job must not inherit cancellation: $surviving", "done", surviving.status)
            assertTrue("Unexpected actual Python output: ${surviving.detail}", surviving.detail.contains("second worker completed"))
            assertEquals("cancelled", model.state.value.tools.first { it.callId == first.callId }.status)
        } finally {
            model.stopCall()
        }
    }

    private fun <T> await(label: String, valueProducer: () -> T): T {
        val deadline = System.currentTimeMillis() + 30_000
        do {
            val value = valueProducer()
            if (value != null && value != false) return value
            Thread.sleep(100)
        } while (System.currentTimeMillis() < deadline)
        error("Timed out waiting for $label")
    }
}
