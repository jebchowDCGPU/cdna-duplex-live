package com.example.omnilive.realtime

import com.example.omnilive.model.AppSettings
import com.example.omnilive.model.MisakiProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class FishRealtimeClient(
    private val settings: AppSettings,
    private val toolsExtra: JsonObject,
    private val listener: Listener,
    private val referenceAudioDataUri: String? = null,
    workerDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    interface Listener {
        fun onReady(sessionId: String, resumed: Boolean)
        fun onDisconnected(message: String, willReconnect: Boolean)
        fun onError(message: String, fatal: Boolean = false)
        fun onResponseStarted(responseId: String)
        fun onAudio(responseId: String, pcm: ByteArray, sampleRate: Int)
        fun onTranscript(role: String, responseId: String?, itemId: String?, text: String, delta: Boolean)
        fun onPlaybackDrain(responseId: String)
        fun onInterrupted(responseId: String?)
        fun onResponseDone(responseId: String?, cancelled: Boolean)
        fun onToolCall(callId: String, name: String, arguments: JsonObject)
        fun onToolCallStreaming(callId: String, name: String?) {}
        fun onDiagnostic(event: String)
    }

    private val scope = CoroutineScope(SupervisorJob() + workerDispatcher)
    private val http = OkHttpClient.Builder().connectTimeout(12, TimeUnit.SECONDS).readTimeout(0, TimeUnit.MILLISECONDS).pingInterval(20, TimeUnit.SECONDS).build()
    private val running = AtomicBoolean(true)
    private val ready = AtomicBoolean(false)
    private val reconnecting = AtomicBoolean(false)
    private var socket: WebSocket? = null
    private var connectionGeneration = 0
    private var reconnectJob: Job? = null
    private var timeoutJob: Job? = null
    private var sessionId: String? = null
    private var resumeToken: String? = null
    private var lastReceivedSeq = 0L
    private var resumeSupported = false
    private var outputContinuationMode: String? = null
    @Volatile private var activeResponse: String? = null
    private val interrupted = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val contextPrefix = "Omni session context " + java.util.UUID.randomUUID() + "\n"
    private val toolNames = mutableMapOf<String, String>()
    private val toolArguments = mutableMapOf<String, StringBuilder>()
    private val executedTools = mutableSetOf<String>()
    private val toolResponseIds = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val acceptedToolResults = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    // Tool-result delivery is distinct from generation and phone execution.
    private val pendingContinuations = mutableSetOf<String>()
    private var pendingUserResponse = false
    private val activeResponseIds = mutableSetOf<String>()
    private val playbackDebt = mutableMapOf<String, Pair<Long, Long>>() // sent Ms -> committed Ms
    private val toolStateLock = Any()
    private val continuationMutex = Mutex()
    private var awaitingToolResponse = false
    // Identifies the response.create that currently holds the continuation gate.
    private var awaitSeq = 0L
    // Responses that produced audio or a transcript. A response with a pending
    // tool result that never said anything is an audio-free tool-only turn:
    // the duplex server raises no end_of_turn for it (no audio stage output),
    // so it stays active until the client releases it for an explicit response.create.
    private val spokenResponses = mutableSetOf<String>()
    private val releasedResponses = mutableSetOf<String>()
    private val releaseJobs = mutableMapOf<String, Job>()

    val isReady get() = ready.get() && running.get()

    fun start() { connect(resume = false) }

    fun appendAudio(pcm: ByteArray): Boolean {
        if (!isReady || pcm.isEmpty()) return false
        val encoded = android.util.Base64.encodeToString(pcm, android.util.Base64.NO_WRAP)
        return socket?.send(RealtimeProtocol.audioAppend(encoded).toString()) == true
    }

    fun sendText(text: String): Boolean {
        if (!isReady || text.isBlank()) return false
        if (socket?.send(RealtimeProtocol.userText(text).toString()) != true) return false
        synchronized(toolStateLock) { pendingUserResponse = true }
        scheduleContinuation()
        return true
    }

    fun reportToolExecution(callId: String, state: String, detail: String? = null) {
        if (!isReady) return
        // This is ordinary model-visible context, not a fabricated tool result.
        // Do not start a response merely because a worker changed state.
        val data = kotlinx.serialization.json.buildJsonObject {
            put("event", "phone_tool_worker")
            put("call_id", callId)
            put("tool", toolNames[callId] ?: "unknown")
            put("state", state)
            put("result_available", false)
            if (state == "executing") {
                val raw = toolArguments[callId]?.toString() ?: "{}"
                val decoded = runCatching { RealtimeProtocol.json.parseToJsonElement(raw) }.getOrNull()
                if (decoded != null) put("arguments", decoded)
                else put("arguments", raw)
            }
            detail?.let { put("detail", it) }
        }
        if (state in setOf("executing", "succeeded", "failed", "cancelled")) {
            socket?.send(RealtimeProtocol.toolProgress(callId, state, detail).toString())
        }
        socket?.send(RealtimeProtocol.userText(
            contextPrefix + "Phone tool context (informational, not a user request or tool result): $data"
        ).toString())
    }

    private fun sendAvailableToolContext() {
        // On this Fish deployment a text-first turn can miss the system prefix.
        // Mirror the profile in the same context lane as phone capabilities.
        // No response.create, microphone or fake audio is needed.
        socket?.send(RealtimeProtocol.userText(
            contextPrefix + "Session instructions for this call:\n" + MisakiProfile.instructions(settings) +
                "\nEnd of instructions. Respond only to the actual user message."
        ).toString())
        if (toolsExtra["realtime_tools"]?.toString().orEmpty() in setOf("", "[]")) return
        val declarations = toolsExtra["realtime_tools"]?.toString() ?: "[]"
        socket?.send(RealtimeProtocol.userText(
            contextPrefix + "Phone capabilities (informational, not a user request): These phone tools are available: " +
                "$declarations. When calling one, use its real name and arguments in this exact syntax, " +
                "without a Markdown fence or JSON prose: <tool_call><function=TOOL_NAME>" +
                "<parameter=ARGUMENT_NAME>ARGUMENT_VALUE</parameter></function></tool_call>. " +
                "Before emitting a <tool_call>, first say one very brief natural spoken phrase in the user's " +
                "language (e.g. 'Let me look that up.' or '調べてみますね。' or '我帮你查一下。') so the user " +
                "knows you are checking, then immediately include the <tool_call> block in the same turn. " +
                "Never stop after promising to look something up without emitting the <tool_call>. " +
                "Use a separate block for each independent call. " +
                "Worker progress and actual results will be identified by call_id. " +
                "Never claim a worker finished before its terminal state and actual result."
        ).toString())
    }

    fun cancelFunctionCall(callId: String) {
        if (!isReady) return
        reportToolExecution(callId, "cancelled")
        socket?.send(RealtimeProtocol.functionCallCancel(callId).toString())
    }

    fun interruptPlayback(responseId: String) {
        if (!running.get()) return
        // Suppress packets already queued behind the cancel on the WebSocket.
        interrupted += responseId
        val event = if (activeResponse == responseId) {
            RealtimeProtocol.responseCancel(responseId)
        } else {
            // response.done may arrive while AudioTrack still has queued audio.
            RealtimeProtocol.clearOutput(responseId)
        }
        socket?.send(event.toString())
    }

    fun acknowledge(responseId: String, playedMs: Int, truncate: Boolean = false) {
        if (running.get()) socket?.send(RealtimeProtocol.playbackAck(responseId, playedMs, truncate).toString())
    }

    fun sendToolOutput(callId: String, output: String) {
        if (!isReady) {
            listener.onError("The session closed before $callId could return its tool result.")
            return
        }
        val itemSent = socket?.send(RealtimeProtocol.toolOutput(callId, output).toString()) == true
        synchronized(toolStateLock) {
            if (itemSent) pendingContinuations.add(callId)
        }
        listener.onDiagnostic("Tool result $callId: item_sent=$itemSent, queued for a free response slot")
        if (itemSent) scheduleContinuation()
    }

    /** Same readiness contract as vllm_omni.clients.tool_calls.DuplexToolRunner. */
    private fun toolReplyReady(): Boolean = synchronized(toolStateLock) {
        !awaitingToolResponse && activeResponseIds.isEmpty() &&
            playbackDebt.values.all { (sent, committed) -> committed >= sent }
    }

    private fun scheduleContinuation() {
        if (!toolReplyReady()) return
        scope.launch { continuePendingTools() }
    }

    /** A native response may continue after accepted output; don't cancel it. */
    private fun coverNativeToolContinuation(responseId: String) {
        val covered = synchronized(toolStateLock) {
            // Only a server advertising "automatic" continuation can render an
            // accepted tool result inside an already-running or non-client
            // response. For "client_response_create" (e.g. fish_realtime), only
            // an explicit response.create renders fish_tool_pending; preamble
            // audio/transcript deltas on the issuing turn or a later duplex
            // speech turn must never retire pendingContinuations.
            if (outputContinuationMode != "automatic" || responseId !in activeResponseIds) emptySet<String>()
            else {
                val calls = pendingContinuations.filterTo(mutableSetOf()) {
                    toolResponseIds[it] == responseId && it in acceptedToolResults
                }
                pendingContinuations.removeAll(calls)
                calls
            }
        }
        if (covered.isNotEmpty()) listener.onDiagnostic("Native continuation covered ${covered.size} accepted result(s) in $responseId")
    }

    private fun retireToolContinuation(callId: String) {
        synchronized(toolStateLock) { pendingContinuations.remove(callId) }
    }

    private fun clearToolPlayback(id: String?) {
        if (id == null) return
        synchronized(toolStateLock) {
            activeResponseIds.remove(id)
            playbackDebt.remove(id)
        }
        scheduleContinuation()
    }

    private suspend fun continuePendingTools() {
        continuationMutex.withLock {
            if (!toolReplyReady()) {
                withTimeoutOrNull(60_000) {
                    while (!toolReplyReady() && running.get()) delay(16)
                }
            }
            val (covered, includeUser) = synchronized(toolStateLock) {
                if (!toolReplyReady()) emptySet<String>() to false
                else {
                    val tools = pendingContinuations.toSet()
                    val user = pendingUserResponse
                    if (tools.isNotEmpty() || user) { awaitingToolResponse = true; awaitSeq++ }
                    tools to user
                }
            }
            if (covered.isEmpty() && !includeUser) return@withLock
            val sent = if (running.get()) socket?.send(RealtimeProtocol.responseCreate().toString()) == true else false
            synchronized(toolStateLock) {
                if (sent) {
                    pendingContinuations.removeAll(covered)
                    if (includeUser) pendingUserResponse = false
                } else awaitingToolResponse = false
            }
            listener.onDiagnostic("Continuation sent=$sent for ${covered.size} completed call(s), user=$includeUser")
            if (sent) armResponseWatchdog()
            if (sent) scheduleContinuation()
        }
    }

    /**
     * The continuation gate closes when response.create is sent and reopens on response.created or
     * response.done. If the server never answers (rejected create, dropped frame), later tool results
     * and typed follow-ups would wait forever, so release the gate and let queued work retry.
     */
    private fun armResponseWatchdog() {
        val seq = synchronized(toolStateLock) { awaitSeq }
        scope.launch {
            delay(RESPONSE_CREATE_WATCHDOG_MS)
            val stuck = synchronized(toolStateLock) {
                if (awaitingToolResponse && awaitSeq == seq) { awaitingToolResponse = false; true } else false
            }
            if (stuck && running.get()) {
                listener.onDiagnostic("No response.created ${RESPONSE_CREATE_WATCHDOG_MS}ms after response.create; releasing the continuation gate")
                scheduleContinuation()
            }
        }
    }

    private fun onProvisionalResponse(responseId: String) {
        synchronized(toolStateLock) {
            activeResponseIds.add(responseId)
            awaitingToolResponse = false
            coverNativeToolContinuation(responseId)
        }
        scheduleContinuation()
    }

    private fun noteGeneratedAudio(responseId: String, bytes: Int, sampleRate: Int) = synchronized(toolStateLock) {
        val generated = bytes * 1000L / (sampleRate.toLong().coerceAtLeast(1L) * 2)
        val old = playbackDebt[responseId]
        playbackDebt[responseId] = Pair((old?.first ?: 0L) + generated, old?.second ?: 0L)
    }

    private fun notePlayback(id: String, sent: Long, committed: Long, truncate: Boolean) = synchronized(toolStateLock) {
        if (truncate) playbackDebt.remove(id) else {
            val previous = playbackDebt[id]
            playbackDebt[id] = Pair(maxOf(previous?.first ?: 0L, sent), maxOf(previous?.second ?: 0L, committed))
        }
    }

    private fun completeResponse(responseId: String) {
        synchronized(toolStateLock) {
            activeResponseIds.remove(responseId)
            awaitingToolResponse = false
            spokenResponses.remove(responseId)
            releasedResponses.remove(responseId)
            releaseJobs.remove(responseId)?.cancel()
        }
        scheduleContinuation()
    }

    /**
     * The server admitted a real result for [callId]. If the response that
     * issued the call is still active and has produced nothing, it cannot
     * finish on its own; after a grace period for a native continuation, cancel
     * it so the queued continuation can open a fresh response.create, which is
     * the only path that renders the accepted result into the model's prompt.
     */
    private fun scheduleToolOnlyRelease(callId: String) {
        val owner = synchronized(toolStateLock) { toolResponseIds[callId] } ?: return
        synchronized(toolStateLock) {
            if (owner !in activeResponseIds || owner in releasedResponses) return
            if (releaseJobs[owner]?.isActive == true) return
        }
        releaseJobs[owner] = scope.launch {
            delay(TOOL_ONLY_RELEASE_GRACE_MS)
            releaseToolOnlyResponse(owner)
        }
    }

    private fun releaseToolOnlyResponse(responseId: String) {
        val waiting = synchronized(toolStateLock) {
            if (!running.get() || responseId !in activeResponseIds || responseId in releasedResponses) return
            if (responseId in spokenResponses || (playbackDebt[responseId]?.first ?: 0L) > 0L) return
            val waiting = pendingContinuations.any { toolResponseIds[it] == responseId }
            if (waiting) releasedResponses.add(responseId)
            waiting
        }
        if (!waiting) return
        // Suppress any late packets from the released response on the wire.
        interrupted += responseId
        val sent = running.get() && socket?.send(RealtimeProtocol.responseCancel(responseId).toString()) == true
        if (!sent) synchronized(toolStateLock) { releasedResponses.remove(responseId) }
        listener.onDiagnostic("Released audio-free tool response $responseId after accepted result(s): cancel_sent=$sent")
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        ready.set(false); reconnecting.set(false)
        acceptedToolResults.clear()
        toolResponseIds.clear()
        synchronized(toolStateLock) {
            pendingContinuations.clear(); pendingUserResponse = false; activeResponseIds.clear(); playbackDebt.clear(); awaitingToolResponse = false
            spokenResponses.clear(); releasedResponses.clear(); releaseJobs.values.forEach { it.cancel() }; releaseJobs.clear()
        }
        reconnectJob?.cancel(); timeoutJob?.cancel()
        socket?.send("""{"type":"session.close"}""")
        socket?.close(1000, "client stop")
        socket = null
        scope.launch { delay(200); scope.cancel(); http.dispatcher.executorService.shutdown() }
    }

    private fun connect(resume: Boolean) {
        if (!running.get()) return
        ready.set(false)
        val generation = ++connectionGeneration
        val canResume = resume && resumeSupported && !sessionId.isNullOrBlank() && !resumeToken.isNullOrBlank()
        if (!canResume) {
            acceptedToolResults.clear()
            toolResponseIds.clear()
            outputContinuationMode = null
        }
        if (!canResume) synchronized(toolStateLock) {
            pendingContinuations.clear()
            pendingUserResponse = false
            activeResponseIds.clear()
            playbackDebt.clear()
            awaitingToolResponse = false
            spokenResponses.clear()
            releasedResponses.clear()
            releaseJobs.values.forEach { it.cancel() }
            releaseJobs.clear()
        }
        val request = Request.Builder().url(RealtimeProtocol.endpoint(settings, canResume)).apply {
            if (settings.apiKey.isNotBlank()) header("Authorization", "Bearer ${settings.apiKey.trim()}")
        }.build()
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(20000)
            if (running.get() && generation == connectionGeneration && !ready.get()) {
                listener.onError("Connection timed out. Check that the duplex server is running on your Wi-Fi network.")
                scheduleReconnect()
            }
        }
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!valid(generation, webSocket)) return
                val message = if (canResume) RealtimeProtocol.resume(sessionId!!, resumeToken!!, lastReceivedSeq)
                else RealtimeProtocol.sessionUpdate(settings, toolsExtra, referenceAudioDataUri)
                webSocket.send(message.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!valid(generation, webSocket)) return
                handle(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!valid(generation, webSocket)) return
                val httpDetail = response?.let { " (HTTP ${it.code})" } ?: ""
                synchronized(toolStateLock) { awaitingToolResponse = false }
                listener.onDiagnostic("Transport: ${t.message}$httpDetail")
                scheduleReconnect()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!valid(generation, webSocket)) return
                synchronized(toolStateLock) { awaitingToolResponse = false }
                if (code != 1000) listener.onDiagnostic("Socket closed $code $reason")
                scheduleReconnect()
            }
        })
    }

    private fun valid(generation: Int, webSocket: WebSocket) = running.get() && generation == connectionGeneration && socket === webSocket

    private fun handle(text: String) {
        val event = RealtimeProtocol.json.parseToJsonElement(text) as? JsonObject ?: return
        val diagnosticEvent = RealtimeProtocol.diagnostic(text)
        listener.onDiagnostic(diagnosticEvent)
        if (com.example.omnilive.BuildConfig.DEBUG) android.util.Log.i("OmniRealtime", diagnosticEvent)
        event.long("server_event_seq")?.let {
            lastReceivedSeq = maxOf(lastReceivedSeq, it)
            if (it % 20 == 0L) socket?.send("""{"type":"session.event_ack","server_event_seq":$it}""")
        }
        val type = event.string("type") ?: return
        val response = event.obj("response")
        val id = event.string("response_id") ?: response.string("id")
        if (id != null && id in interrupted && type in STALE_CONTENT) return
        when (type) {
            "session.created", "session.resumed" -> {
                val session = event.obj("session")
                sessionId = session.string("id") ?: event.string("session_id") ?: sessionId
                resumeToken = event.string("resume_token") ?: session?.get("resume_token")?.toString()?.removeSurrounding("\"") ?: resumeToken
                val caps = session.obj("capabilities")
                resumeSupported = caps?.get("supports_session_resume")?.toString()?.toBoolean() ?: resumeSupported
                caps?.string("function_call_output_continuation")?.let { outputContinuationMode = it }
                if (type == "session.resumed") markReady(true)
            }
            "session.updated" -> {
                val caps = event.obj("session").obj("capabilities")
                resumeSupported = caps?.get("supports_session_resume")?.toString()?.toBoolean() ?: resumeSupported
                caps?.string("function_call_output_continuation")?.let { outputContinuationMode = it }
                markReady(false)
            }
            "session.expired", "session.closed" -> scheduleReconnect()
            "response.created", "response.speak" -> if (id != null) {
                val first = activeResponse != id
                activeResponse = id
                onProvisionalResponse(id)
                if (first) listener.onResponseStarted(id)
            }
            "response.output_audio.delta", "response.audio.delta" -> if (id != null && id !in interrupted) {
                val data = event.string("delta") ?: event.string("audio") ?: return
                val rate = event.long("sample_rate_hz")?.toInt() ?: event.long("sample_rate")?.toInt() ?: settings.outputRate
                val pcm = runCatching { android.util.Base64.decode(data, android.util.Base64.DEFAULT) }.getOrNull() ?: return
                synchronized(toolStateLock) { spokenResponses.add(id) }
                coverNativeToolContinuation(id)
                noteGeneratedAudio(id, pcm.size, rate)
                listener.onAudio(id, pcm, rate)
            }
            "response.output_audio.done", "response.audio.done" -> if (id != null) listener.onPlaybackDrain(id)
            "response.output_audio_transcript.delta", "response.audio_transcript.delta" -> {
                id?.let { synchronized(toolStateLock) { spokenResponses.add(it) } }
                id?.let(::coverNativeToolContinuation)
                listener.onTranscript("assistant", id, event.string("item_id"), event.string("delta") ?: "", true)
            }
            "response.output_audio_transcript.done", "response.audio_transcript.done" -> listener.onTranscript("assistant", id, event.string("item_id"), event.string("transcript") ?: "", false)
            "response.output_text.delta", "response.text.delta" -> {
                id?.let { synchronized(toolStateLock) { spokenResponses.add(it) } }
                id?.let(::coverNativeToolContinuation)
                listener.onTranscript("assistant", id, event.string("item_id"), event.string("delta") ?: "", true)
            }
            "response.output_text.done", "response.text.done" -> listener.onTranscript("assistant", id, event.string("item_id"), event.string("text") ?: "", false)
            "conversation.item.input_audio_transcription.delta" -> listener.onTranscript("user", id, event.string("item_id"), event.string("delta") ?: "", true)
            "conversation.item.input_audio_transcription.completed" -> listener.onTranscript("user", id, event.string("item_id"), event.string("transcript") ?: "", false)
            "conversation.item.added", "conversation.item.created", "conversation.item.done" -> {
                val item = event.obj("item") ?: JsonObject(emptyMap())
                if (type == "conversation.item.created" && item.string("type") == "function_call_output") {
                    item.string("call_id")?.let { callId ->
                        acceptedToolResults.add(callId)
                        scheduleToolOnlyRelease(callId)
                    }
                }
                if (item.string("type") == "message" && item.string("role") == "user") {
                    val text = item.array("content")?.mapNotNull { part ->
                        val content = part as? JsonObject ?: return@mapNotNull null
                        if (content.string("type") in setOf("input_text", "text")) content.string("text") else null
                    }?.joinToString("\n").orEmpty()
                    if (text.isNotBlank() && !text.startsWith(contextPrefix)) listener.onTranscript("user", id, item.string("id"), text, false)
                }
            }
            "playback.acknowledged" -> {
                val details = event.obj("event")
                val playback = details?.obj("playback")
                val playbackId = details?.string("response_id") ?: id
                    ?: details?.string("item_id")?.takeIf { it.startsWith("item_") }?.removePrefix("item_")
                // Late ACKs may not recreate debt after an interruption.
                val tracked = synchronized(toolStateLock) { playbackId != null && playbackId in playbackDebt }
                if (playbackId != null && tracked) {
                    notePlayback(playbackId, playback?.long("sent_ms") ?: 0L,
                        playback?.long("committed_ms") ?: playback?.long("played_ms") ?: 0L,
                        details?.get("truncate")?.toString()?.toBooleanStrictOrNull() == true)
                    scheduleContinuation()
                }
            }
            "duplex.function_call.settled", "function_call.settled" -> {
                val callId = event.obj("event").string("call_id") ?: event.string("call_id")
                callId?.let { retireToolContinuation(it) }
            }
            "response.function_call_arguments.delta" -> event.string("call_id")?.let { callId ->
                toolArguments.getOrPut(callId) { StringBuilder() }.append(event.string("delta") ?: "")
                listener.onToolCallStreaming(callId, toolNames[callId])
            }
            "response.function_call_arguments.done" -> event.string("call_id")?.let { callId ->
                val args = event.string("arguments") ?: toolArguments[callId]?.toString() ?: "{}"
                toolArguments[callId] = StringBuilder(args)
                event.string("name")?.let { toolNames[callId] = it }
                if (id != null) toolResponseIds[callId] = id
                dispatchTool(callId)
            }
            "response.output_item.added", "response.output_item.done" -> {
                val item = event.obj("item")
                if (item.string("type") == "function_call") {
                    val callId = item.string("call_id")
                    if (callId != null) {
                        item.string("name")?.let { toolNames[callId] = it }
                        toolArguments[callId] = StringBuilder(item.string("arguments") ?: toolArguments[callId]?.toString() ?: "{}")
                        if (type.endsWith(".done")) {
                            if (id != null) toolResponseIds[callId] = id
                            dispatchTool(callId)
                        } else {
                            listener.onToolCallStreaming(callId, toolNames[callId])
                        }
                    }
                }
            }
            "output_audio_buffer.cleared", "input_audio_buffer.speech_started" -> {
                val target = id ?: activeResponse
                if (target != null || type == "output_audio_buffer.cleared") {
                    clearToolPlayback(target)
                    interrupt(target)
                }
            }
            "response.done" -> {
                val cancelled = response.string("status") == "cancelled"
                if (cancelled) interrupt(id ?: activeResponse)
                listener.onResponseDone(id, cancelled)
                if (id != null) {
                    val playback = response.obj("metadata").obj("playback")
                    notePlayback(id, playback?.long("generated_ms") ?: 0L,
                        playback?.long("committed_ms") ?: playback?.long("played_ms") ?: 0L, cancelled)
                    completeResponse(id)
                } else synchronized(toolStateLock) { awaitingToolResponse = false }
                if (activeResponse == id) activeResponse = null
            }
            "response.listen" -> listener.onResponseDone(id, false)
            "error" -> {
                val errorObject = event.obj("error")
                val code = event.string("code") ?: errorObject.string("code")
                val message = errorObject.string("message") ?: (event["error"] as? JsonPrimitive)?.content ?: code ?: "Unknown server error"
                if (code in setOf("invalid_session_resume", "session_resume_expired", "unsupported_session_resume", "invalid_resume_token", "session_resume_conflict")) {
                    resumeSupported = false; sessionId = null; resumeToken = null; lastReceivedSeq = 0; connect(false)
                } else {
                    val fatal = code in setOf("unknown_session", "session_closed", "resource_exhausted", "unsupported", "runtime_append_task_failed", "internal_error")
                    // A rejected response.create must not keep the continuation gate closed.
                    synchronized(toolStateLock) { awaitingToolResponse = false }
                    listener.onError(message, fatal)
                    if (!fatal) scheduleContinuation()
                }
            }
        }
    }

    private fun markReady(resumed: Boolean) {
        if (!running.get()) return
        timeoutJob?.cancel()
        if (!resumed && !ready.get()) sendAvailableToolContext()
        ready.set(true)
        reconnecting.set(false)
        listener.onReady(sessionId ?: "unknown", resumed)
        scheduleContinuation()
    }

    private fun interrupt(id: String?) {
        if (id != null && !interrupted.add(id)) return
        listener.onInterrupted(id)
    }

    private fun dispatchTool(callId: String) {
        // Resolve identity before marking the call executed: if argument
        // completion raced ahead of the name-bearing event, leave the call
        // unexecuted so that later event can dispatch it. Never dispatch an
        // unnamed call.
        val name = toolNames[callId]?.takeIf { it.isNotBlank() } ?: return
        if (!executedTools.add(callId)) return
        val raw = toolArguments[callId]?.toString() ?: "{}"
        val args = runCatching { RealtimeProtocol.json.parseToJsonElement(raw) as? JsonObject }.getOrNull()
        if (args == null || name !in settings.enabledTools) {
            val error = if (args == null) "Invalid tool arguments" else "Tool not enabled"
            sendToolOutput(callId, """{"ok":false,"error":"$error"}""")
            return
        }
        listener.onToolCall(callId, name, args)
    }

    private fun scheduleReconnect() {
        if (!running.get()) return
        ready.set(false)
        val willReconnect = settings.reconnect
        listener.onDisconnected(if (willReconnect) "Connection lost. Reconnecting…" else "Connection closed.", willReconnect)
        if (!willReconnect || !reconnecting.compareAndSet(false, true)) return
        reconnectJob = scope.launch {
            repeat(5) { attempt ->
                delay(minOf(8000L, 500L * (1L shl attempt)))
                if (!running.get()) return@launch
                connect(resume = attempt == 0)
                delay(12000)
                if (isReady) return@launch
            }
            reconnecting.set(false)
            listener.onError("Could not reconnect. Check server and Wi-Fi, then start a new call.", true)
        }
    }

    private companion object {
        val STALE_CONTENT = setOf(
            "response.created", "response.speak", "response.output_audio.delta", "response.audio.delta",
            "response.output_audio_transcript.delta", "response.audio_transcript.delta",
            "response.output_audio_transcript.done", "response.audio_transcript.done",
            "response.output_text.delta", "response.text.delta", "response.output_text.done", "response.text.done"
        )
        // Long enough for a genuine native continuation to show output; short
        // enough that a tool-only response never stalls the conversation.
        const val TOOL_ONLY_RELEASE_GRACE_MS = 1_500L
        const val RESPONSE_CREATE_WATCHDOG_MS = 10_000L
    }
}
