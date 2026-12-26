package com.example.omnilive.realtime

import com.example.omnilive.model.AppSettings
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okhttp3.WebSocket
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
class ToolLifecycleTest {
    @Test fun parallelResultsShareContinuationOnlyAfterPlaybackDebtClears() = runTest {
        val harness = Harness(this)
        harness.deliver("""{"type":"response.created","response_id":"r_0","response":{}}""")
        harness.generatedAudio("r_0", bytes = 16_000, sampleRate = 16000)
        harness.generatedAudio("r_0", bytes = 16_000, sampleRate = 16000)
        harness.client.sendToolOutput("call_A", "{\"sum\":42}")
        harness.client.sendToolOutput("call_B", "{\"title\":\"OpenAI\"}")
        advanceUntilIdle()
        assertEquals(0, harness.frames.count { it.contains("\"type\":\"response.create\"") })
        assertEquals(2, harness.frames.count { it.contains("\"type\":\"function_call_output\"") })

        harness.deliver("""{"type":"response.done","response_id":"r_0","response":{"status":"completed","metadata":{"playback":{"sent_ms":1000,"committed_ms":300}}}}""")
        advanceUntilIdle()
        assertEquals(0, harness.frames.count { it.contains("\"type\":\"response.create\"") })

        harness.deliver("""{"type":"playback.acknowledged","event":{"response_id":"r_0","playback":{"sent_ms":1000,"committed_ms":1000}}}""")
        advanceUntilIdle()
        assertEquals(1, harness.frames.count { it.contains("\"type\":\"response.create\"") })
        harness.client.stop()
    }

    @Test fun typedFollowupDuringNarrationWaitsForFreeResponseSlot() = runTest {
        val harness = Harness(this)
        harness.deliver("""{"type":"response.created","response_id":"r_typed","response":{}}""")
        assertTrue(harness.client.sendText("Please continue while that completes"))
        advanceUntilIdle()
        assertEquals(1, harness.frames.count { it.contains("\"role\":\"user\"") })
        assertEquals(0, harness.frames.count { it.contains("\"type\":\"response.create\"") })
        harness.deliver("""{"type":"response.done","response_id":"r_typed","response":{"status":"cancelled","metadata":{"playback":{"truncate":true}}}}""")
        advanceUntilIdle()
        assertEquals(1, harness.frames.count { it.contains("\"type\":\"response.create\"") })
        harness.client.stop()
    }

    @Test fun speechInterruptionDoesNotCancelOrDiscardToolWork() = runTest {
        val harness = Harness(this)
        harness.deliver("""{"type":"response.created","response_id":"r_interrupt","response":{}}""")
        harness.client.sendToolOutput("call_during_speech", "{\"ok\":true}")
        harness.client.interruptPlayback("r_interrupt")
        advanceUntilIdle()
        assertTrue(harness.frames.any { it.contains("\"type\":\"response.cancel\"") })
        assertFalse(harness.frames.any { it.contains("function_call.cancel") || it.contains("function_call_output") && it.contains("cancelled") })
        harness.deliver("""{"type":"response.done","response_id":"r_interrupt","response":{"status":"cancelled","metadata":{"playback":{"truncate":true}}}}""")
        advanceUntilIdle()
        assertEquals(1, harness.frames.count { it.contains("\"type\":\"response.create\"") })
        assertTrue(harness.frames.any { it.contains("function_call_output") && it.contains("call_during_speech") })
        harness.client.stop()
    }

    @Test fun queuedCancelledCallDoesNotTriggerContinuation() = runTest {
        val harness = Harness(this)
        harness.deliver("""{"type":"response.created","response_id":"r_cancel_gate","response":{}}""")
        harness.client.sendToolOutput("call_cancelled", "{\"ok\":true}")
        harness.deliver("""{"type":"duplex.function_call.settled","event":{"call_id":"call_cancelled","state":"cancelled"}}""")
        advanceUntilIdle()
        assertEquals(0, harness.frames.count { it.contains("\"type\":\"response.create\"") })
        harness.client.stop()
    }

    @Test fun nativeToolContinuationCoversAcceptedOutputsWithoutCancellingWork() = runTest {
        val harness = Harness(this)
        harness.deliver("""{"type":"session.resumed","session":{"id":"s_auto","capabilities":{"function_call_output_continuation":"automatic"}}}""")
        harness.deliver("""{"type":"response.created","response_id":"r_native","response":{}}""")
        harness.deliver("""{"type":"response.function_call_arguments.done","response_id":"r_native","call_id":"call_A","name":"web_search","arguments":"{\"query\":\"Python\"}"}""")
        harness.deliver("""{"type":"response.function_call_arguments.done","response_id":"r_native","call_id":"call_B","name":"web_search","arguments":"{\"query\":\"Kotlin\"}"}""")
        harness.client.sendToolOutput("call_A", "{\"ok\":true,\"value\":\"A\"}")
        harness.client.sendToolOutput("call_B", "{\"ok\":true,\"value\":\"B\"}")
        harness.deliver("""{"type":"conversation.item.created","item":{"type":"function_call_output","call_id":"call_A","output":"A"}}""")
        harness.deliver("""{"type":"conversation.item.created","item":{"type":"function_call_output","call_id":"call_B","output":"B"}}""")
        harness.deliver("""{"type":"response.speak","response_id":"r_native"}""")
        advanceTimeBy(121)
        runCurrent()
        assertFalse(harness.frames.any { it.contains("\"type\":\"response.cancel\"") })
        assertFalse(harness.frames.any { it.contains("\"type\":\"function_call.cancel\"") })
        assertEquals(0, harness.frames.count { it.contains("\"type\":\"response.create\"") })
        assertEquals(2, harness.frames.count { it.contains("phone_tool_worker") })
        harness.deliver("""{"type":"response.done","response_id":"r_native","response":{"status":"completed","metadata":{"playback":{"sent_ms":0,"committed_ms":0}}}}""")
        advanceUntilIdle()
        assertEquals(0, harness.frames.count { it.contains("\"type\":\"response.create\"") })
        harness.client.stop()
    }

    @Test fun absentNativeContinuationFallsBackAtFreeResponseSlot() = runTest {
        val harness = Harness(this)
        harness.deliver("""{"type":"response.created","response_id":"r_fallback","response":{}}""")
        harness.deliver("""{"type":"response.function_call_arguments.done","response_id":"r_fallback","call_id":"call_A","name":"web_search","arguments":"{\"query\":\"Python\"}"}""")
        harness.deliver("""{"type":"response.function_call_arguments.done","response_id":"r_fallback","call_id":"call_B","name":"web_search","arguments":"{\"query\":\"Kotlin\"}"}""")
        harness.client.sendToolOutput("call_A", "{\"ok\":true,\"value\":\"A\"}")
        harness.client.sendToolOutput("call_B", "{\"ok\":true,\"value\":\"B\"}")
        advanceTimeBy(121)
        runCurrent()
        assertEquals(0, harness.frames.count { it.contains("\"type\":\"response.cancel\"") })
        harness.deliver("""{"type":"response.done","response_id":"r_fallback","response":{"status":"completed","metadata":{"playback":{"sent_ms":0,"committed_ms":0}}}}""")
        advanceUntilIdle()
        assertEquals(1, harness.frames.count { it.contains("\"type\":\"response.create\"") })
        assertFalse(harness.frames.any { it.contains("\"type\":\"function_call.cancel\"") })
        harness.client.stop()
    }

    @Test fun everyCallEmitsItsIdentityArgumentsAndExecutingState() = runTest {
        val harness = Harness(this)
        harness.deliver("""{"type":"response.function_call_arguments.done","call_id":"call_context","name":"web_search","arguments":"{\"query\":\"official Python release notes\"}"}""")
        advanceUntilIdle()
        val event = harness.frames.single { it.contains("phone_tool_worker") }
        assertTrue(harness.frames.any { it.contains("\"type\":\"tool_progress\"") && it.contains("call_context") && it.contains("executing") })
        val worker = workerPayload(event)
        assertEquals("phone_tool_worker", worker["event"]!!.jsonPrimitive.content)
        assertEquals("call_context", worker["call_id"]!!.jsonPrimitive.content)
        assertEquals("web_search", worker["tool"]!!.jsonPrimitive.content)
        assertEquals("executing", worker["state"]!!.jsonPrimitive.content)
        assertEquals("official Python release notes", (worker["arguments"] as JsonObject)["query"]!!.jsonPrimitive.content)
        assertEquals("false", worker["result_available"]!!.jsonPrimitive.content)
        assertFalse(event.contains("function_call_output"))
        assertFalse(event.contains("\"type\":\"response.create\""))
        harness.client.stop()
    }

    @Test fun executionMetadataIsNotAToolResult() = runTest {
        val harness = Harness(this)
        harness.client.reportToolExecution("call_running", "executing")
        advanceUntilIdle()
        val event = harness.frames.single { it.contains("phone_tool_worker") }
        assertTrue(harness.frames.any { it.contains("\"type\":\"tool_progress\"") && it.contains("call_running") && it.contains("executing") })
        assertEquals("phone_tool_worker", workerPayload(event)["event"]!!.jsonPrimitive.content)
        assertEquals("executing", workerPayload(event)["state"]!!.jsonPrimitive.content)
        assertFalse(event.contains("function_call_output"))
        harness.client.stop()
    }

    /** The live failure: results are accepted, but the audio-free tool-only response never completes. */
    @Test fun acceptedResultReleasesAudioFreeToolResponseWhenServerNeverCompletesIt() = runTest {
        val harness = Harness(this)
        harness.deliver("""{"type":"response.created","response_id":"r_stuck","response":{}}""")
        harness.deliver("""{"type":"response.output_item.added","response_id":"r_stuck","output_index":0,"item":{"id":"item_a","type":"function_call","call_id":"call_A","name":"web_search","arguments":"{\"query\":\"Python\"}"}}""")
        harness.deliver("""{"type":"response.function_call_arguments.done","response_id":"r_stuck","item_id":"item_a","output_index":0,"call_id":"call_A","arguments":"{\"query\":\"Python\"}"}""")
        harness.client.sendToolOutput("call_A", """{"ok":true,"value":"A"}""")
        // The server admits the result, then nothing: no response.done, no audio, no transcript.
        harness.deliver("""{"type":"conversation.item.created","item":{"type":"function_call_output","call_id":"call_A","output":"A"}}""")
        advanceTimeBy(1_499)
        runCurrent()
        assertEquals(0, harness.frames.count { it.contains("\"type\":\"response.cancel\"") })
        advanceTimeBy(2)
        runCurrent()
        val cancels = harness.frames.filter { it.contains("\"type\":\"response.cancel\"") }
        assertEquals(1, cancels.size)
        assertTrue(cancels.single(), cancels.single().contains("r_stuck"))
        assertFalse(harness.frames.any { it.contains("function_call.cancel") })
        assertEquals(0, harness.frames.count { it.contains("\"type\":\"response.create\"") })

        // The server confirms the release; the queued result now opens an explicit continuation.
        harness.deliver("""{"type":"response.done","response_id":"r_stuck","response":{"status":"cancelled","metadata":{"playback":{"truncate":true}}}}""")
        advanceUntilIdle()
        assertEquals(1, harness.frames.count { it.contains("\"type\":\"response.create\"") })
        assertTrue(harness.frames.any { it.contains("function_call_output") && it.contains("call_A") })
        // A released response is never cancelled twice.
        assertEquals(1, harness.frames.count { it.contains("\"type\":\"response.cancel\"") })
        harness.client.stop()
    }

    /**
     * Live regression: on a client_response_create server, a tool result often
     * arrives while the issuing turn is still streaming its spoken preamble.
     * Those deltas must NOT drop the continuation — response.create must still
     * fire once the issuing response completes so the model sees the result.
     */
    @Test fun clientResponseCreateKeepsSpokenPreambleToolResultUntilResponseCreate() = runTest {
        val harness = Harness(this)
        harness.deliver("""{"type":"session.resumed","session":{"id":"s_crc","capabilities":{"function_call_output_continuation":"client_response_create"}}}""")
        harness.deliver("""{"type":"response.created","response_id":"r_preamble","response":{}}""")
        harness.deliver("""{"type":"response.function_call_arguments.done","response_id":"r_preamble","call_id":"call_ada","name":"web_search","arguments":"{\"query\":\"Ada GPT\"}"}""")
        harness.client.sendToolOutput("call_ada", """{"ok":true,"results":[]}""")
        harness.deliver("""{"type":"conversation.item.created","item":{"type":"function_call_output","call_id":"call_ada","output":"ok"}}""")
        // Same response keeps speaking preamble after accepting the result.
        harness.deliver("""{"type":"response.speak","response_id":"r_preamble"}""")
        harness.deliver("""{"type":"response.output_audio_transcript.delta","response_id":"r_preamble","item_id":"item_p","delta":"Let me search."}""")
        harness.deliver("""{"type":"response.output_audio.delta","response_id":"r_preamble","delta":"AAAA","sample_rate_hz":16000}""")
        advanceTimeBy(1_600)
        runCurrent()
        assertEquals(0, harness.frames.count { it.contains("\"type\":\"response.cancel\"") })
        assertEquals(0, harness.frames.count { it.contains("\"type\":\"response.create\"") })
        // Once the issuing turn finishes and playback drains, response.create fires.
        harness.deliver("""{"type":"response.done","response_id":"r_preamble","response":{"status":"completed","metadata":{"playback":{"sent_ms":0,"committed_ms":0}}}}""")
        harness.deliver("""{"type":"playback.acknowledged","event":{"response_id":"r_preamble","playback":{"sent_ms":1,"committed_ms":1}}}""")
        advanceUntilIdle()
        assertEquals(1, harness.frames.count { it.contains("\"type\":\"response.create\"") })
        harness.client.stop()
    }

    /** Unrelated duplex speech turn must also not drop a queued client_response_create continuation. */
    @Test fun clientResponseCreateDoesNotDropResultOnUnrelatedDuplexResponse() = runTest {
        val harness = Harness(this)
        harness.deliver("""{"type":"session.resumed","session":{"id":"s_crc2","capabilities":{"function_call_output_continuation":"client_response_create"}}}""")
        harness.deliver("""{"type":"response.created","response_id":"r_0","response":{}}""")
        harness.deliver("""{"type":"response.function_call_arguments.done","response_id":"r_0","call_id":"call_q","name":"web_search","arguments":"{\"query\":\"Ada\"}"}""")
        harness.client.sendToolOutput("call_q", """{"ok":true}""")
        harness.deliver("""{"type":"conversation.item.created","item":{"type":"function_call_output","call_id":"call_q","output":"ok"}}""")
        harness.deliver("""{"type":"response.created","response_id":"r_user_duplex","response":{}}""")
        harness.deliver("""{"type":"response.output_audio_transcript.delta","response_id":"r_user_duplex","item_id":"item_u","delta":"Okay."}""")
        harness.deliver("""{"type":"response.done","response_id":"r_0","response":{"status":"completed","metadata":{"playback":{"sent_ms":0,"committed_ms":0}}}}""")
        advanceUntilIdle()
        assertEquals(0, harness.frames.count { it.contains("\"type\":\"response.create\"") })
        harness.deliver("""{"type":"response.done","response_id":"r_user_duplex","response":{"status":"completed","metadata":{"playback":{"sent_ms":0,"committed_ms":0}}}}""")
        advanceUntilIdle()
        assertEquals(1, harness.frames.count { it.contains("\"type\":\"response.create\"") })
        harness.client.stop()
    }

    /** A response that already spoke is not an audio-free tool-only turn; leave it to the server. */
    @Test fun acceptedResultKeepsResponseThatAlreadySpoke() = runTest {
        val harness = Harness(this)
        harness.deliver("""{"type":"response.created","response_id":"r_spoken","response":{}}""")
        harness.deliver("""{"type":"response.output_item.done","response_id":"r_spoken","output_index":0,"item":{"id":"item_b","type":"function_call","call_id":"call_B","name":"web_search","arguments":"{\"query\":\"Kotlin\"}"}}""")
        harness.client.sendToolOutput("call_B", """{"ok":true}""")
        harness.deliver("""{"type":"response.output_audio_transcript.delta","response_id":"r_spoken","item_id":"item_b","output_index":0,"content_index":0,"delta":"Let me check."}""")
        harness.deliver("""{"type":"conversation.item.created","item":{"type":"function_call_output","call_id":"call_B","output":"B"}}""")
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(0, harness.frames.count { it.contains("\"type\":\"response.cancel\"") })
        harness.client.stop()
    }

    private fun Harness.creates() = frames.count { it.contains("\"type\":\"response.create\"") }

    /** A rejected response.create must not leave the continuation gate closed for later tool results. */
    @Test fun serverErrorAfterResponseCreateDoesNotStallLaterToolResults() = runTest {
        val harness = Harness(this)
        harness.client.sendToolOutput("call_A", "{\"ok\":true}")
        runCurrent()
        assertEquals(1, harness.creates())
        harness.client.sendToolOutput("call_B", "{\"ok\":true}")
        runCurrent()
        assertEquals("gate stays closed while a response.create is outstanding", 1, harness.creates())
        harness.deliver("""{"type":"error","error":{"code":"response_already_active","message":"busy"}}""")
        runCurrent()
        assertEquals(2, harness.creates())
        harness.client.stop()
    }

    /** If the server never answers a response.create, queued tool results retry instead of hanging. */
    @Test fun silentServerDoesNotStallQueuedToolResultsForever() = runTest {
        val harness = Harness(this)
        harness.client.sendToolOutput("call_A", "{\"ok\":true}")
        runCurrent()
        harness.client.sendToolOutput("call_B", "{\"ok\":true}")
        advanceTimeBy(9_999)
        runCurrent()
        assertEquals(1, harness.creates())
        advanceTimeBy(2)
        runCurrent()
        assertEquals(2, harness.creates())
        harness.client.stop()
    }

    /** Argument completion may race ahead of the name-bearing event; the call must not be lost. */
    @Test fun argumentsDoneBeforeNameIsDeferredNotLost() = runTest {
        val harness = Harness(this)
        harness.deliver("""{"type":"response.function_call_arguments.done","response_id":"r_order","call_id":"call_late","arguments":"{\"query\":\"Python\"}"}""")
        advanceUntilIdle()
        assertEquals(0, harness.frames.count { it.contains("phone_tool_worker") })
        harness.deliver("""{"type":"response.output_item.done","response_id":"r_order","output_index":0,"item":{"id":"item_late","type":"function_call","status":"completed","name":"web_search","call_id":"call_late","arguments":"{\"query\":\"Python\"}"}}""")
        advanceUntilIdle()
        val workers = harness.frames.filter { it.contains("phone_tool_worker") }
        assertEquals(1, workers.size)
        assertEquals("web_search", workerPayload(workers.single())["tool"]!!.jsonPrimitive.content)
        harness.client.stop()
    }

    private class Harness(testScope: TestScope) {
        val frames = CopyOnWriteArrayList<String>()
        val socket = FrameSocket(frames)
        private val callback = object : FishRealtimeClient.Listener by NoopListener {
            lateinit var client: FishRealtimeClient
            override fun onToolCall(callId: String, name: String, arguments: JsonObject) {
                client.reportToolExecution(callId, "executing")
            }
        }
        val client = FishRealtimeClient(AppSettings(), JsonObject(emptyMap()), callback,
            workerDispatcher = UnconfinedTestDispatcher(testScope.testScheduler))

        init {
            callback.client = client
            client.javaClass.getDeclaredMethod("markReady", Boolean::class.javaPrimitiveType).apply {
                isAccessible = true
                invoke(client, true)
            }
            setField(client, "socket", socket)
        }

        fun deliver(text: String) {
            client.javaClass.getDeclaredMethod("handle", String::class.java).apply {
                isAccessible = true
                invoke(client, text)
            }
        }

        fun generatedAudio(id: String, bytes: Int, sampleRate: Int) {
            client.javaClass.getDeclaredMethod("noteGeneratedAudio", String::class.java, Int::class.java, Int::class.java).apply {
                isAccessible = true
                invoke(client, id, bytes, sampleRate)
            }
        }
    }

    private object NoopListener : FishRealtimeClient.Listener {
        override fun onReady(sessionId: String, resumed: Boolean) = Unit
        override fun onDisconnected(message: String, willReconnect: Boolean) = Unit
        override fun onError(message: String, fatal: Boolean) = Unit
        override fun onResponseStarted(responseId: String) = Unit
        override fun onAudio(responseId: String, pcm: ByteArray, sampleRate: Int) = Unit
        override fun onTranscript(role: String, responseId: String?, itemId: String?, text: String, delta: Boolean) = Unit
        override fun onPlaybackDrain(responseId: String) = Unit
        override fun onInterrupted(responseId: String?) = Unit
        override fun onResponseDone(responseId: String?, cancelled: Boolean) = Unit
        override fun onToolCall(callId: String, name: String, arguments: JsonObject) = Unit
        override fun onDiagnostic(event: String) = Unit
    }

    private class FrameSocket(private val frames: CopyOnWriteArrayList<String>) : WebSocket {
        override fun request(): Request = Request.Builder().url("http://localhost/").build()
        override fun send(text: String): Boolean { frames += text; return true }
        override fun send(bytes: ByteString): Boolean = true
        override fun close(code: Int, reason: String?): Boolean = true
        override fun cancel() = Unit
        override fun queueSize(): Long = 0
    }

    companion object {
        private fun workerPayload(frame: String): JsonObject {
            val outer = RealtimeProtocol.json.parseToJsonElement(frame) as JsonObject
            val item = outer["item"] as JsonObject
            val part = (item["content"] as JsonArray).single() as JsonObject
            val text = part["text"]!!.jsonPrimitive.content
            return RealtimeProtocol.json.parseToJsonElement(text.substringAfter("): ")) as JsonObject
        }

        private fun setField(target: Any, name: String, value: Any) {
            target.javaClass.getDeclaredField(name).apply {
                isAccessible = true
                set(target, value)
            }
        }
    }
}
