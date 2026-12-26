package com.example.omnilive.realtime

import com.example.omnilive.model.AppSettings
import com.example.omnilive.model.MisakiProfile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl

object RealtimeProtocol {
    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun endpoint(settings: AppSettings, resume: Boolean = false): String {
        var raw = settings.server.trim().ifEmpty { "ws://192.168.12.10:8091" }
        if (!raw.contains("://")) raw = "ws://$raw"
        raw = raw.replace("http://", "ws://", ignoreCase = true).replace("https://", "wss://", ignoreCase = true)
        val scheme = raw.substringBefore("://").lowercase()
        val parsed = when (scheme) {
            "ws" -> raw.replaceFirst("ws://", "http://", ignoreCase = true).toHttpUrl()
            "wss" -> raw.replaceFirst("wss://", "https://", ignoreCase = true).toHttpUrl()
            else -> raw.toHttpUrl()
        }
        val builder = parsed.newBuilder()
        if (!parsed.encodedPath.endsWith("/v1/realtime")) {
            builder.encodedPath(parsed.encodedPath.trimEnd('/') + "/v1/realtime")
        }
        builder.setQueryParameter("autostart", "0")
        builder.setQueryParameter("duplex", "1")
        if (!resume) builder.setQueryParameter("model", settings.model.trim())
        val built = builder.build().toString()
        return when (scheme) {
            "ws" -> built.replaceFirst("http://", "ws://")
            "wss" -> built.replaceFirst("https://", "wss://")
            else -> built
        }
    }

    private fun httpPrefixUrl(server: String): okhttp3.HttpUrl {
        var raw = server.trim().ifEmpty { "ws://192.168.12.10:8091" }
        if (!raw.contains("://")) raw = "ws://$raw"
        raw = raw.replace("ws://", "http://", ignoreCase = true).replace("wss://", "https://", ignoreCase = true)
        return raw.toHttpUrl()
    }

    fun healthEndpoint(server: String): String {
        val parsed = httpPrefixUrl(server)
        val prefix = parsed.encodedPath.substringBefore("/v1/realtime").trimEnd('/')
        return parsed.newBuilder().encodedPath("$prefix/health").query(null).build().toString()
    }

    fun voicesEndpoint(server: String): String {
        val parsed = httpPrefixUrl(server)
        val prefix = parsed.encodedPath.substringBefore("/v1/realtime").trimEnd('/')
        return parsed.newBuilder().encodedPath("$prefix/v1/audio/voices").query(null).build().toString()
    }

    fun voiceDeleteEndpoint(server: String, name: String): String {
        val parsed = httpPrefixUrl(server)
        val prefix = parsed.encodedPath.substringBefore("/v1/realtime").trimEnd('/')
        val base = parsed.newBuilder().encodedPath("$prefix/v1/audio/voices").query(null)
        return base.addPathSegment(name.trim().lowercase()).build().toString()
    }

    fun sessionUpdate(settings: AppSettings, toolsExtra: JsonObject, referenceAudioDataUri: String? = null): JsonObject = buildJsonObject {
        put("type", "session.update")
        put("event_id", "evt_${System.nanoTime()}")
        putJsonObject("session") {
            put("model", settings.model)
            put("modalities", JsonArray(listOf(JsonPrimitive("audio"), JsonPrimitive("text"))))
            put("instructions", MisakiProfile.instructions(settings))
            put("voice", MisakiProfile.voice(settings))
            if (!referenceAudioDataUri.isNullOrEmpty()) put("ref_audio", referenceAudioDataUri)
            put("input_audio_format", "pcm16")
            put("output_audio_format", "pcm16")
            put("sample_rate_hz", 16000)
            put("overlap_policy", "turn_controller")
            putJsonObject("audio") {
                putJsonObject("input") { putJsonObject("format") { put("type", "audio/pcm"); put("rate", 16000) }; put("sample_rate_hz", 16000) }
                putJsonObject("output") { putJsonObject("format") { put("type", "audio/pcm"); put("rate", settings.outputRate) }; put("sample_rate_hz", settings.outputRate) }
            }
            put("extra_body", buildJsonObject {
                put("auto_response", true)
                put("enable_thinking", true)
                if (settings.referenceText.isNotBlank()) put("ref_text", settings.referenceText.trim())
                toolsExtra.forEach { (key, value) -> put(key, value) }
            })
        }
    }

    fun audioAppend(pcmBase64: String) = buildJsonObject {
        put("type", "input_audio_buffer.append"); put("audio", pcmBase64)
        put("format", "pcm16"); put("sample_rate_hz", 16000)
    }

    fun playbackAck(responseId: String, playedMs: Int, truncate: Boolean = false) = buildJsonObject {
        put("type", "playback.ack"); put("response_id", responseId); put("item_id", "item_$responseId")
        put("played_ms", playedMs.coerceAtLeast(0)); put("committed_ms", playedMs.coerceAtLeast(0))
        if (truncate) put("truncate", true)
    }

    fun userText(text: String) = buildJsonObject {
        put("type", "conversation.item.create")
        putJsonObject("item") {
            put("type", "message")
            put("role", "user")
            put("content", buildJsonArray {
                add(buildJsonObject { put("type", "input_text"); put("text", text) })
            })
        }
    }

    fun toolOutput(callId: String, output: String) = buildJsonObject {
        put("type", "conversation.item.create")
        put("item", buildJsonObject { put("type", "function_call_output"); put("call_id", callId); put("output", output) })
    }

    fun responseCreate() = buildJsonObject {
        put("type", "response.create")
        put("response", buildJsonObject { put("modalities", JsonArray(listOf(JsonPrimitive("audio"), JsonPrimitive("text")))) })
    }

    fun functionCallCancel(callId: String) = buildJsonObject {
        put("type", "function_call.cancel")
        put("call_id", callId)
    }

    fun toolProgress(callId: String, state: String, detail: String? = null) = buildJsonObject {
        put("type", "conversation.item.create")
        putJsonObject("item") {
            put("type", "tool_progress")
            put("call_id", callId)
            put("state", state)
            if (detail != null) put("detail", detail)
        }
    }

    fun responseCancel(responseId: String) = buildJsonObject {
        put("type", "response.cancel")
        put("response_id", responseId)
    }

    fun clearOutput(responseId: String) = buildJsonObject {
        put("type", "output_audio_buffer.clear")
        put("response_id", responseId)
    }

    fun resume(sessionId: String, token: String, lastSeq: Long) = buildJsonObject {
        put("type", "session.resume"); put("session_id", sessionId); put("resume_token", token)
        put("last_received_server_event_seq", lastSeq)
    }

    fun diagnostic(text: String): String {
        val event = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return text.take(600)
        val compact = buildJsonObject {
            event.forEach { (key, value) ->
                if (key !in setOf("audio", "delta", "response") && (value !is JsonPrimitive || value.content.length <= 900)) put(key, value)
            }
            event["response_id"]?.let { put("response_id", it) }
            event["response"]?.let { value -> put("response_status", (value as? JsonObject).string("status")?.let { JsonPrimitive(it) } ?: JsonNull) }
        }
        return compact.toString().take(900)
    }
}

fun JsonObject?.string(key: String): String? = (this?.get(key) as? JsonPrimitive)?.content?.takeIf { it.isNotEmpty() && it != "null" }
fun JsonObject?.long(key: String): Long? = (this?.get(key) as? JsonPrimitive)?.content?.toLongOrNull()
fun JsonObject?.obj(key: String): JsonObject? = this?.get(key) as? JsonObject
fun JsonObject?.array(key: String): JsonArray? = this?.get(key) as? JsonArray
