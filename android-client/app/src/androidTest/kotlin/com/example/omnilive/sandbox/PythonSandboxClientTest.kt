package com.example.omnilive.sandbox

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class PythonSandboxClientTest {
    @Test
    fun executesBasicPythonAndReturnsStructuredOutput() {
        val output = runScript("""
            values = [1, 2, 3, 4]
            print(json.dumps({"sum": sum(values), "mean": statistics.mean(values), "allowed": math.sqrt(16)}))
        """.trimIndent())
        assertEquals(true, output["ok"]?.toString()?.toBooleanStrictOrNull())
        val printed = kotlinx.serialization.json.Json.parseToJsonElement(
            output["stdout"]!!.jsonPrimitive.content.trim()
        ) as JsonObject
        assertEquals(10, printed["sum"]?.jsonPrimitive?.int)
        assertEquals(2.5, printed["mean"]?.jsonPrimitive?.content?.toDouble())
        assertEquals(4.0, printed["allowed"]?.jsonPrimitive?.content?.toDouble())
        assertEquals("", output["stderr"]?.jsonPrimitive?.content)
    }

    @Test
    fun blocksNetworkAndEnvironmentModules() {
        val output = runScript("import socket\nprint(socket.gethostname())")
        assertEquals(false, output["ok"]?.toString()?.toBooleanStrictOrNull())
        assertTrue(output["error_type"].toString().contains("ImportError"))
    }

    @Test
    fun stopsInfiniteScriptWithoutKillingHostApp() {
        val output = runScript("while True:\n    pass", timeoutSeconds = 30)
        assertEquals(false, output["ok"]?.toString()?.toBooleanStrictOrNull())
        assertTrue(output["error_type"].toString().contains("sandbox", ignoreCase = true))
        // A later call should still succeed in a fresh interpreter.
        val healthy = runScript("print(2 + 2)")
        assertTrue(healthy["stdout"].toString().contains("4"))
    }

    private fun runScript(source: String, timeoutSeconds: Long = 30): JsonObject {
        val executor = Executors.newSingleThreadExecutor()
        return try {
            executor.submit<JsonObject> {
                runBlocking {
                    PythonSandboxClient(InstrumentationRegistry.getInstrumentation().targetContext.applicationContext).execute(source)
                }
            }.get(timeoutSeconds, TimeUnit.SECONDS).also { android.util.Log.i("OmniSandboxProbe", it.toString()) }
        } finally {
            executor.shutdownNow()
        }
    }
}
