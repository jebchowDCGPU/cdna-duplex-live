package com.example.omnilive.realtime

import com.example.omnilive.model.AppSettings
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RealtimeProtocolTest {
    private val settings = AppSettings(server = "ws://192.168.12.10:8091", model = "fish/model")
    private val tools = JsonObject(mapOf("realtime_tools" to kotlinx.serialization.json.JsonArray(emptyList())))

    @Test fun buildsCanonicalDuplexEndpoint() {
        assertEquals("ws://192.168.12.10:8091/v1/realtime?autostart=0&duplex=1&model=fish%2Fmodel", RealtimeProtocol.endpoint(settings))
        assertTrue(RealtimeProtocol.endpoint(settings, resume = true).contains("autostart=0"))
        assertEquals("http://192.168.12.10:8091/health", RealtimeProtocol.healthEndpoint(settings.server))
        assertEquals("http://192.168.12.10:8091/v1/audio/voices", RealtimeProtocol.voicesEndpoint(settings.server))
        assertEquals("https://voice.example/v1/audio/voices/my_voice", RealtimeProtocol.voiceDeleteEndpoint("wss://voice.example/v1/realtime?duplex=1", "My_Voice"))
    }

    @Test fun doesNotDuplicateRealtimePath() {
        val url = RealtimeProtocol.endpoint(settings.copy(server = "wss://voice.example/v1/realtime?duplex=0"))
        assertTrue(url.startsWith("wss://voice.example/v1/realtime?autostart=0&duplex=1"))
        assertFalse(url.contains("/v1/realtime/v1/realtime"))
    }

    @Test fun sessionMatchesFishProfile() {
        val text = RealtimeProtocol.sessionUpdate(settings, tools).toString()
        assertTrue("\"overlap_policy\":\"turn_controller\"" in text)
        assertTrue("\"rate\":16000" in text)
        assertTrue("\"rate\":44100" in text)
        assertTrue("\"auto_response\":true" in text)
        assertTrue("realtime_tools" in text)
    }


    @Test fun truncationIsExplicit() {
        val ack = RealtimeProtocol.playbackAck("resp_1", 1234, truncate = true).toString()
        assertTrue("\"item_id\":\"item_resp_1\"" in ack)
        assertTrue("\"truncate\":true" in ack)
        assertTrue("\"played_ms\":1234" in ack)
    }

    @Test fun sessionCarriesInlineCloneAndReferenceTranscript() {
        val cloneSettings = settings.copy(outputRate = 44100, referenceAudioUri = "content://voice/ref.wav", referenceAudioMime = "audio/wav", referenceText = "Reference words")
        val text = RealtimeProtocol.sessionUpdate(cloneSettings, tools, "data:audio/wav;base64,AAAA").toString()
        assertTrue("\"ref_audio\":\"data:audio/wav;base64,AAAA\"" in text)
        assertTrue("\"ref_text\":\"Reference words\"" in text)
        assertTrue("\"rate\":44100" in text)
    }

    @Test fun textInputIsAUserConversationItem() {
        val message = RealtimeProtocol.userText("What is 2 + 2?").toString()
        assertTrue("\"type\":\"conversation.item.create\"" in message)
        assertTrue("\"role\":\"user\"" in message)
        assertTrue("\"type\":\"input_text\"" in message)
        assertTrue("\"text\":\"What is 2 + 2?\"" in message)
        assertFalse("input_audio_buffer" in message)
        assertFalse("<|im_start|>" in message)
    }

    @Test fun toolResultIsAnOutputItemNotRawChatTemplateText() {
        val message = RealtimeProtocol.toolOutput("call_0123456789ab", "{\"ok\":true}").toString()
        assertTrue("\"type\":\"function_call_output\"" in message)
        assertTrue("\"call_id\":\"call_0123456789ab\"" in message)
        assertTrue("\"output\":\"{\\\"ok\\\":true}\"" in message)
        assertFalse("<tool_response>" in message)
        assertFalse("<|im_start|>" in message)
        assertTrue("\"modalities\":[\"audio\",\"text\"]" in RealtimeProtocol.responseCreate().toString())
    }

    @Test fun manualInterruptionCancelsGeneratingAudioOrClearsQueuedAudio() {
        assertEquals("{\"type\":\"response.cancel\",\"response_id\":\"resp_42\"}", RealtimeProtocol.responseCancel("resp_42").toString())
        assertEquals("{\"type\":\"output_audio_buffer.clear\",\"response_id\":\"resp_42\"}", RealtimeProtocol.clearOutput("resp_42").toString())
    }

    @Test fun diagnosticsNeverIncludeAudioOrDeltaPayloads() {
        val raw = """{"type":"response.output_audio.delta","response_id":"resp_1","delta":"AAAA","audio":"BBBB"}"""
        val diagnostic = RealtimeProtocol.diagnostic(raw)
        assertTrue("resp_1" in diagnostic)
        assertFalse("AAAA" in diagnostic)
        assertFalse("BBBB" in diagnostic)
        assertFalse("\"delta\"" in diagnostic)
    }
}
