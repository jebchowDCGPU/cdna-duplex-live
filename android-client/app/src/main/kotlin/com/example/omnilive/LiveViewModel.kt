package com.example.omnilive

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.omnilive.audio.MicrophoneCapture
import com.example.omnilive.audio.PcmPlayer
import com.example.omnilive.avatar.SpeechCues
import com.example.omnilive.audio.SpeakerphoneEchoGuard
import com.example.omnilive.model.AppPage
import com.example.omnilive.model.AppSettings
import com.example.omnilive.model.CallState
import com.example.omnilive.model.LiveUiState
import com.example.omnilive.model.LatencyMeasurement
import com.example.omnilive.model.ToolActivity
import com.example.omnilive.model.TranscriptEntry
import com.example.omnilive.realtime.FishRealtimeClient
import com.example.omnilive.realtime.RealtimeProtocol
import com.example.omnilive.settings.SettingsStore
import com.example.omnilive.settings.ReferenceAudioLoader
import kotlinx.coroutines.runBlocking
import com.example.omnilive.tools.Calculator
import com.example.omnilive.tools.PhoneTools
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update as atomicUpdate
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit

class LiveViewModel @JvmOverloads constructor(
    application: Application,
    initialSettings: AppSettings = SettingsStore(application).load()
) : AndroidViewModel(application) {
    private val app = application
    private val store = SettingsStore(application)
    val phoneTools = PhoneTools(application)
    private val toolJobs = mutableMapOf<String, Job>()
    private val cancelledToolIds = mutableSetOf<String>()
    private val toolUiLock = Any()
    private val streamingToolCalls = linkedMapOf<String, String?>()
    private val pendingReadbackIds = linkedSetOf<String>()
    private var readbackResponseId: String? = null
    private val audioManager = application.getSystemService(AudioManager::class.java)
    private val _state = MutableStateFlow(LiveUiState(settings = initialSettings, speaker = initialSettings.speakerDefault))
    val state: StateFlow<LiveUiState> = _state.asStateFlow()

    private var client: FishRealtimeClient? = null
    private var microphone: MicrophoneCapture? = null
    @Volatile private var player: PcmPlayer? = null
    fun voiceFrame() = player?.voiceFrame()
    private val echoGuard = SpeakerphoneEchoGuard()
    private var sessionGeneration = 0L
    @Volatile private var activeResponse: String? = null
    @Volatile private var activeResponseHasAudio = false
    private var drainJob: Job? = null
    private var focusRequest: AudioFocusRequest? = null
    private var jobs: List<Job> = emptyList()
    private var torchOn = false
    private var testAudioJob: Job? = null
    private var testAudioGeneration = 0L
    private val autoInterruptOnNextAudio = java.util.concurrent.atomic.AtomicBoolean(false)
    private var latencyCounter = 0L
    private var activeLatencyId: Long? = null
    private val latencyOwners = mutableMapOf<String, Long>()

    val canRecordAudio get() = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val canUseCamera get() = phoneTools.cameraPermissionGranted()
    val canUseLocation get() = phoneTools.locationPermissionGranted()

    fun selectPage(page: AppPage) = update { copy(page = page, notice = null) }
    fun dismissNotice() = update { copy(notice = null) }
    fun updateSettings(settings: AppSettings) {
        store.save(settings)
        echoGuard.setEnabled(settings.speakerEchoGuard)
        update { copy(settings = settings, connectionTest = null) }
    }

    fun startCall(streamMicrophone: Boolean = true) {
        if (_state.value.active) return
        if (streamMicrophone && !canRecordAudio) { update { copy(notice = "Microphone permission is required for a live call") }; return }
        if (_state.value.settings.outputRate !in 8000..192000) { update { copy(error = "Output rate must be between 8,000 and 192,000 Hz", callState = CallState.ERROR) }; return }
        stopCall(reset = true)
        cancelledToolIds.clear()
        synchronized(toolUiLock) {
            streamingToolCalls.clear()
            pendingReadbackIds.clear()
            readbackResponseId = null
        }
        val generation = ++sessionGeneration
        val settings = _state.value.settings
        update {
            copy(active = true, callState = CallState.CONNECTING, error = null, notice = null,
                transcripts = emptyList(), diagnostics = emptyList(), currentCaption = "", elapsedSeconds = 0,
                muted = false, microphoneActive = streamMicrophone, speaker = settings.speakerDefault, sessionId = null, activeResponseId = null)
        }
        try {
            if (settings.referenceAudioUri.isBlank()) {
                connectSession(generation, settings, streamMicrophone, null)
            } else {
                viewModelScope.launch {
                    val dataUri = runCatching { ReferenceAudioLoader.dataUri(app, settings) }
                    if (!current(generation)) return@launch
                    dataUri.onSuccess { uri ->
                        runCatching { connectSession(generation, settings, streamMicrophone, uri) }
                            .onFailure { error ->
                                val message = error.message ?: "Could not start audio"
                                stopCall()
                                update { copy(callState = CallState.ERROR, error = message) }
                            }
                    }.onFailure { error ->
                        val message = error.message ?: "Could not read reference audio"
                        stopCall()
                        update { copy(callState = CallState.ERROR, error = message, voiceStatus = message) }
                    }
                }
            }
        } catch (error: Exception) {
            val message = error.message ?: "Could not start audio"
            stopCall()
            update { copy(callState = CallState.ERROR, error = message) }
        }
    }

    private fun connectSession(generation: Long, settings: AppSettings, streamMicrophone: Boolean, referenceAudioDataUri: String?) {
        configureAudio(settings.speakerDefault)
        echoGuard.reset()
        echoGuard.setEnabled(settings.speakerEchoGuard)
        echoGuard.setSpeaker(settings.speakerDefault)
        val player = PcmPlayer(
            onPlayingChanged = { playing ->
                echoGuard.notePlaybackActive(playing, SystemClock.elapsedRealtime())
                if (playing && current(generation)) activeResponse?.let { responseId -> markLatency(responseId) { copy(playbackStartedAtNs = if (playbackStartedAtNs == 0L) SystemClock.elapsedRealtimeNanos() else playbackStartedAtNs) } }
                if (current(generation)) update { copy(callState = if (playing && active) CallState.SPEAKING else if (active && callState == CallState.SPEAKING) CallState.LISTENING else callState) }
            },
            onOutputLevel = { level ->
                echoGuard.notePlayback(level, SystemClock.elapsedRealtime())
                if (current(generation)) update { copy(outputLevel = level) }
            },
            onOverflow = { message -> diagnostic("Audio: $message") },
        )
        this.player = player
        val callback = ClientCallback(generation)
        client = FishRealtimeClient(settings, phoneTools.declarations(settings.enabledTools), callback, referenceAudioDataUri).also { it.start() }
        if (streamMicrophone) {
            microphone = MicrophoneCapture(settings.audioProcessing,
                onPcm = { pcm -> client?.appendAudio(echoGuard.process(pcm, SystemClock.elapsedRealtime())) },
                onLevel = { level -> if (current(generation)) update { copy(micLevel = if (muted) 0f else level) } },
                onError = { message -> callback.onError(message, true) },
                onStatus = { message -> if (current(generation)) diagnostic(message) },
            ).also { it.start() }
        }
        jobs = listOf(
            viewModelScope.launch { while (isActive && current(generation)) { if (_state.value.active) update { copy(elapsedSeconds = elapsedSeconds + 1) }; delay(1000) } },
            viewModelScope.launch {
                while (isActive && current(generation) && _state.value.active) {
                    val id = activeResponse
                    if (id != null && activeResponseHasAudio) {
                        val played = player.playedMs(id)
                        client?.acknowledge(id, played)
                    }
                    delay(150)
                }
            },
        )
    }

    fun stopCall(reset: Boolean = true) {
        cancelPendingTools(notifyServer = false)
        ++sessionGeneration
        ++testAudioGeneration
        autoInterruptOnNextAudio.set(false)
        testAudioJob?.cancel(); testAudioJob = null
        drainJob?.cancel(); drainJob = null
        client?.stop(); client = null
        microphone?.stop(); microphone = null
        player?.stop(); player = null
        echoGuard.reset()
        activeResponse = null
        activeResponseHasAudio = false
        activeLatencyId = null
        latencyOwners.clear()
        synchronized(toolUiLock) {
            streamingToolCalls.clear()
            pendingReadbackIds.clear()
            readbackResponseId = null
        }
        jobs.forEach { it.cancel() }; jobs = emptyList()
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }; focusRequest = null
        audioManager.isSpeakerphoneOn = false
        audioManager.mode = AudioManager.MODE_NORMAL
        if (reset) update {
            copy(active = false, callState = CallState.IDLE, muted = false, microphoneActive = false, activeResponseId = null,
                currentCaption = "", micLevel = 0f, outputLevel = 0f, elapsedSeconds = 0, sessionId = null, toolStatus = null)
        }
    }

    fun toggleMute() {
        if (!_state.value.microphoneActive) { update { copy(notice = "This is a text-only session. End it and start a live call to enable the microphone.") }; return }
        val value = !_state.value.muted
        microphone?.setMuted(value)
        update { copy(muted = value, notice = if (value) "Microphone muted" else "Microphone live") }
    }

    fun toggleSpeaker() {
        val value = !_state.value.speaker
        audioManager.isSpeakerphoneOn = value
        echoGuard.setSpeaker(value)
        update { copy(speaker = value) }
    }

    /** Stop the current reply, not the session. Also flushes completed-response audio still in AudioTrack. */
    fun stopSpeaking() {
        if (!_state.value.active) return
        drainJob?.cancel()
        val id = activeResponse ?: _state.value.activeResponseId
        if (id != null) client?.interruptPlayback(id)
        val cursor = player?.interrupt(id)
        echoGuard.notePlaybackActive(false, SystemClock.elapsedRealtime())
        val interruptedId = cursor?.responseId ?: id
        if (id == null && interruptedId != null) client?.interruptPlayback(interruptedId)
        if (cursor != null) client?.acknowledge(cursor.responseId, cursor.playedMs, truncate = true)
        activeResponse = null
        activeResponseHasAudio = false
        markLatency(interruptedId) { copy(interruptedAtNs = if (interruptedAtNs == 0L) SystemClock.elapsedRealtimeNanos() else interruptedAtNs) }
        update {
            copy(callState = if (active) CallState.LISTENING else callState, activeResponseId = null,
                notice = if (microphoneActive) "Stopped speaking • microphone live" else "Stopped speaking • text ready")
        }
    }

    fun updateTextInput(value: String) = update { copy(textInput = value.take(4000), notice = null) }

    fun sendText() {
        val text = _state.value.textInput.trim()
        if (text.isBlank()) return
        var claimed = false
        _state.atomicUpdate { state ->
            if (state.sendingText) state else {
                claimed = true
                state.copy(sendingText = true)
            }
        }
        if (!claimed) return
        if (!_state.value.active) startCall(streamMicrophone = false)
        val generation = sessionGeneration
        if (!current(generation)) { update { copy(sendingText = false) }; return }
        viewModelScope.launch {
            var sent = false
            try {
                val ready = kotlinx.coroutines.withTimeoutOrNull(22_000) {
                    while (current(generation) && client?.isReady != true) delay(50)
                    current(generation) && client?.isReady == true
                } ?: false
                if (!ready || !current(generation)) {
                    update { copy(notice = if (error == null) "The server is not ready for text input. Check the connection and try again." else null) }
                    return@launch
                }
                sent = client?.sendText(text) == true
                if (current(generation)) update {
                    copy(textInput = if (sent) "" else textInput,
                        notice = if (sent) null else "Text could not be sent. Check the connection and try again.")
                }
            } finally {
                if (current(generation) || !sent) update { copy(sendingText = false) }
            }
        }
    }

    fun replayConversationTest() {
        autoInterruptOnNextAudio.set(true)
        replayTestClip("response_required_16k.wav")
    }

    /** Debug-only WAV replay through the real 320 ms Realtime append path, not a microphone assertion. */
    fun replayTestClip(asset: String) {
        if (!_state.value.active || !canRecordAudio) { update { copy(notice = "Start a call before replaying a test clip") }; return }
        require(asset in setOf("response_required_16k.wav", "soft_interrupt_16k.wav", "calculator_prompt_16k.wav", "python_prompt_16k.wav", "web_fetch_prompt_16k.wav", "web_search_prompt_16k.wav"))
        startLatencyMeasurement(asset)
        testAudioGeneration++
        val replayId = testAudioGeneration
        val generation = sessionGeneration
        testAudioJob?.cancel()
        microphone?.setMuted(true)
        update { copy(muted = true, notice = "Replaying $asset through Realtime audio…") }
        testAudioJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val wav = app.assets.open(asset).use { it.readBytes() }
                val pcm = wavData(wav)
                for (offset in pcm.indices step MicrophoneCapture.CHUNK_SAMPLES * 2) {
                    if (generation != sessionGeneration || replayId != testAudioGeneration) return@launch
                    val end = minOf(offset + MicrophoneCapture.CHUNK_SAMPLES * 2, pcm.size)
                    if (client?.appendAudio(pcm.copyOfRange(offset, end)) != true) throw IllegalStateException("Realtime input disconnected during replay")
                    markLatency(null) { copy(speechEndNs = SystemClock.elapsedRealtimeNanos()) }
                    delay(320)
                }
                repeat(10) {
                    if (generation != sessionGeneration || replayId != testAudioGeneration) return@launch
                    client?.appendAudio(ByteArray(MicrophoneCapture.CHUNK_SAMPLES * 2))
                    delay(320)
                }
            } catch (error: Exception) {
                if (error !is kotlinx.coroutines.CancellationException) { withContext(Dispatchers.Main) { update { copy(notice = "Replay failed: ${error.message}") } } }
            } finally {
                if (replayId == testAudioGeneration && current(generation)) {
                    microphone?.setMuted(false)
                    update { copy(muted = false, notice = "Test clip finished • listening for the assistant") }
                }
            }
        }
    }

    private fun wavData(wav: ByteArray): ByteArray {
        require(wav.size > 44 && String(wav, 0, 4) == "RIFF" && String(wav, 8, 4) == "WAVE") { "Invalid WAV fixture" }
        var offset = 12
        while (offset + 8 <= wav.size) {
            val chunk = String(wav, offset, 4)
            val length = (wav[offset + 4].toInt() and 0xff) or ((wav[offset + 5].toInt() and 0xff) shl 8) or
                ((wav[offset + 6].toInt() and 0xff) shl 16) or ((wav[offset + 7].toInt() and 0xff) shl 24)
            val start = offset + 8
            require(length >= 0 && start + length <= wav.size) { "Invalid WAV chunk" }
            if (chunk == "data") return wav.copyOfRange(start, start + length)
            offset = start + length + (length and 1)
        }
        error("WAV data chunk not found")
    }

    fun showCameraNotice() = update { copy(notice = "Camera streaming is unavailable: Fish Realtime1-Mini accepts audio only. Flashlight tools still work separately.") }
    fun showMicrophonePermissionNotice() = update { copy(notice = "Microphone access was denied. Allow it in Android Settings to start a live call.") }

    fun runCalculator() {
        val text = _state.value.calculatorInput
        val result = runCatching { Calculator.format(Calculator.evaluate(text)) }.getOrElse { it.message ?: "Invalid expression" }
        update { copy(calculatorResult = result) }
        executeTool("calculator", JsonObject(mapOf("expression" to JsonPrimitive(text))), manual = true)
    }

    fun runTool(name: String) {
        val args = when (name) {
            "set_flashlight" -> JsonObject(mapOf("enabled" to JsonPrimitive(!torchOn)))
            "calculator" -> JsonObject(mapOf("expression" to JsonPrimitive(_state.value.calculatorInput)))
            "web_search" -> JsonObject(mapOf("query" to JsonPrimitive(_state.value.webSearchQuery), "max_results" to JsonPrimitive(5)))
            "web_fetch" -> JsonObject(mapOf("url" to JsonPrimitive(_state.value.webFetchUrl)))
            "python_sandbox" -> JsonObject(mapOf("code" to JsonPrimitive(_state.value.pythonSource)))
            else -> JsonObject(emptyMap())
        }
        executeTool(name, args, manual = true)
    }

    fun cancelTool(callId: String) {
        val job = synchronized(toolJobs) { toolJobs[callId] }
        if (job == null || job.isCompleted) return
        cancelledToolIds.add(callId)
        synchronized(toolJobs) { toolJobs.remove(callId) }
        job.cancel()
        synchronized(toolUiLock) {
            streamingToolCalls.remove(callId)
            pendingReadbackIds.remove(callId)
        }
        // The interpreter is serialized inside PhoneTools. Only a selected
        // Python worker may reset it; cancelling a search must not affect it.
        if (_state.value.tools.firstOrNull { it.callId == callId }?.name == "python_sandbox") {
            phoneTools.cancelPythonSandbox()
        }
        update {
            copy(tools = tools.map { activity ->
                if (activity.callId == callId && activity.status == "running") activity.copy(status = "cancelled", detail = "Cancelled by user") else activity
            })
        }
        client?.cancelFunctionCall(callId)
        refreshToolStatus()
        update { copy(notice = "Tool cancelled; assistant audio continues") }
    }

    fun refreshPermissionState() = update {
        copy(locationGranted = phoneTools.locationPermissionGranted(), cameraPermissionGranted = phoneTools.cameraPermissionGranted())
    }

    fun calculatorInput(value: String) = update { copy(calculatorInput = value.take(200)) }
    fun webSearchQuery(value: String) = update { copy(webSearchQuery = value.take(240)) }
    fun webFetchUrl(value: String) = update { copy(webFetchUrl = value.take(2048)) }
    fun setPythonSource(value: String) = update { copy(pythonSource = value.take(65_536)) }

    fun toggleTool(name: String) {
        val enabled = _state.value.settings.enabledTools.toMutableSet().apply { if (!add(name)) remove(name) }
        updateSettings(_state.value.settings.copy(enabledTools = enabled))
        update { copy(notice = if (active) "Tool changes apply to the next call" else null) }
    }

    fun clearTranscript() = update { copy(transcripts = emptyList(), diagnostics = emptyList(), currentCaption = "") }

    fun setCloneVoiceName(value: String) = update { copy(cloneVoiceName = value.take(64), voiceStatus = null) }

    fun refreshVoices() {
        if (_state.value.voiceBusy) return
        val settings = _state.value.settings
        update { copy(voiceBusy = true, voiceStatus = null) }
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val http = OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
                    val request = Request.Builder().url(RealtimeProtocol.voicesEndpoint(settings.server)).get().apply {
                        if (settings.apiKey.isNotBlank()) header("Authorization", "Bearer ${settings.apiKey.trim()}")
                    }.build()
                    http.newCall(request).execute().use { response ->
                        val body = response.body?.string().orEmpty()
                        if (!response.isSuccessful) error(extractServerError(body, "HTTP ${response.code}"))
                        val parsed = RealtimeProtocol.json.parseToJsonElement(body) as JsonObject
                        val voices = (parsed["voices"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
                        voices
                    }
                }
            }
            outcome.onSuccess { voices ->
                update {
                    copy(
                        voiceBusy = false,
                        availableVoices = voices,
                        voiceStatus = if (voices.isEmpty()) "No registered voices on server." else "Loaded ${voices.size} server voice(s).",
                    )
                }
            }.onFailure { error ->
                update { copy(voiceBusy = false, voiceStatus = "Voice list failed: ${error.message ?: "check server connection"}") }
            }
        }
    }

    fun uploadVoiceClone() {
        if (_state.value.voiceBusy) return
        val snapshot = _state.value
        val settings = snapshot.settings
        val name = snapshot.cloneVoiceName.trim().lowercase()
        if (!name.matches(Regex("^[a-z0-9][a-z0-9._-]{0,63}$")) || ".." in name || name in setOf("default", "vivian")) {
            update { copy(voiceStatus = "Enter a voice name (1–64 chars: a–z, 0–9, '.', '_', '-'; not 'default' or 'vivian').") }
            return
        }
        if (settings.referenceAudioUri.isBlank()) {
            update { copy(voiceStatus = "Choose a reference audio file first.") }
            return
        }
        update { copy(voiceBusy = true, voiceStatus = "Uploading '$name'…") }
        viewModelScope.launch {
            val outcome = runCatching {
                val payload = ReferenceAudioLoader.readAudio(app, settings.referenceAudioUri, settings.referenceAudioMime)
                withContext(Dispatchers.IO) {
                    val http = OkHttpClient.Builder()
                        .connectTimeout(10, TimeUnit.SECONDS)
                        .writeTimeout(30, TimeUnit.SECONDS)
                        .readTimeout(30, TimeUnit.SECONDS)
                        .callTimeout(45, TimeUnit.SECONDS)
                        .build()
                    val form = MultipartBody.Builder().setType(MultipartBody.FORM)
                        .addFormDataPart("name", name)
                        .addFormDataPart("overwrite", "true")
                        .apply {
                            if (settings.referenceText.isNotBlank()) addFormDataPart("ref_text", settings.referenceText.trim())
                        }
                        .addFormDataPart(
                            "audio_sample",
                            payload.fileName,
                            payload.bytes.toRequestBody(payload.mimeType.toMediaTypeOrNull()),
                        )
                        .build()
                    val request = Request.Builder().url(RealtimeProtocol.voicesEndpoint(settings.server)).post(form).apply {
                        if (settings.apiKey.isNotBlank()) header("Authorization", "Bearer ${settings.apiKey.trim()}")
                    }.build()
                    http.newCall(request).execute().use { response ->
                        val body = response.body?.string().orEmpty()
                        if (!response.isSuccessful) error(extractServerError(body, "HTTP ${response.code}"))
                        val parsed = RealtimeProtocol.json.parseToJsonElement(body) as JsonObject
                        val voice = parsed["voice"] as? JsonObject
                        val id = (voice?.get("id") as? JsonPrimitive)?.content ?: name
                        val duration = (voice?.get("duration_s") as? JsonPrimitive)?.content
                        val sr = (voice?.get("sample_rate") as? JsonPrimitive)?.content
                        Triple(id, duration, sr)
                    }
                }
            }
            outcome.onSuccess { (id, duration, sr) ->
                val updated = settings.copy(voice = id, referenceAudioUri = "", referenceAudioMime = "audio/wav")
                store.save(updated)
                val meta = listOfNotNull(duration?.let { "${it}s" }, sr?.let { "${it} Hz" }).joinToString(", ")
                update {
                    copy(
                        settings = updated,
                        voiceBusy = false,
                        availableVoices = (availableVoices + id).distinct(),
                        voiceStatus = "Uploaded '$id'${if (meta.isNotEmpty()) " ($meta)" else ""} and selected as active voice.",
                    )
                }
            }.onFailure { error ->
                update { copy(voiceBusy = false, voiceStatus = "Upload failed: ${error.message ?: "unknown error"}") }
            }
        }
    }

    fun deleteVoiceClone(name: String) {
        if (_state.value.voiceBusy) return
        val settings = _state.value.settings
        update { copy(voiceBusy = true, voiceStatus = "Deleting '$name'…") }
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val http = OkHttpClient.Builder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
                    val request = Request.Builder().url(RealtimeProtocol.voiceDeleteEndpoint(settings.server, name)).delete().apply {
                        if (settings.apiKey.isNotBlank()) header("Authorization", "Bearer ${settings.apiKey.trim()}")
                    }.build()
                    http.newCall(request).execute().use { response ->
                        val body = response.body?.string().orEmpty()
                        if (!response.isSuccessful) error(extractServerError(body, "HTTP ${response.code}"))
                        true
                    }
                }
            }
            outcome.onSuccess {
                val updated = if (settings.voice.equals(name, ignoreCase = true)) {
                    settings.copy(voice = "Vivian").also(store::save)
                } else settings
                update {
                    copy(
                        settings = updated,
                        voiceBusy = false,
                        availableVoices = availableVoices.filterNot { it.equals(name, ignoreCase = true) },
                        voiceStatus = "Deleted '$name'.",
                    )
                }
            }.onFailure { error ->
                update { copy(voiceBusy = false, voiceStatus = "Delete failed: ${error.message ?: "unknown error"}") }
            }
        }
    }

    private fun extractServerError(body: String, fallback: String): String = runCatching {
        val obj = RealtimeProtocol.json.parseToJsonElement(body) as JsonObject
        ((obj["error"] as? JsonObject)?.get("message") as? JsonPrimitive)?.content
            ?: (obj["detail"] as? JsonPrimitive)?.content
            ?: fallback
    }.getOrDefault(if (body.isNotBlank()) body.take(240) else fallback)

    fun testConnection() {
        if (_state.value.testingConnection) return
        val settings = _state.value.settings
        update { copy(testingConnection = true, connectionTest = null) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val http = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()
                    val request = Request.Builder().url(RealtimeProtocol.healthEndpoint(settings.server)).apply {
                        if (settings.apiKey.isNotBlank()) header("Authorization", "Bearer ${settings.apiKey.trim()}")
                    }.build()
                    http.newCall(request).execute().use { response ->
                        if (response.isSuccessful) "Server healthy • HTTP ${response.code}" else "Server replied HTTP ${response.code}"
                    }
                }.getOrElse { "Unavailable • ${it.message ?: "check host, port, and Wi-Fi"}" }
            }
            update { copy(testingConnection = false, connectionTest = result) }
        }
    }

    private fun executeTool(name: String, arguments: JsonObject, manual: Boolean, callId: String = "manual", generation: Long = sessionGeneration) {
        val id = if (manual) "manual_${UUID.randomUUID()}" else callId
        if (id in cancelledToolIds) return
        val argsSummary = summarizeArgs(name, arguments)
        if (!manual) synchronized(toolUiLock) { streamingToolCalls.remove(callId) }
        addTool(ToolActivity(id, name, "running", if (manual) "Running on this phone" else "Requested by assistant", argsSummary))
        refreshToolStatus()
        val job = viewModelScope.launch {
            if (!manual) client?.reportToolExecution(callId, "executing")
            val output = phoneTools.execute(name, arguments, manual)
            if (!isActive || id in cancelledToolIds || (!manual && generation != sessionGeneration) || (!manual && !current(generation))) return@launch
            val success = runCatching {
                ((RealtimeProtocol.json.parseToJsonElement(output) as JsonObject)["ok"] as? JsonPrimitive)?.content?.toBooleanStrictOrNull() == true
            }.getOrDefault(false)
            if (!manual) client?.reportToolExecution(callId, if (success) "succeeded" else "failed")
            val readable = runCatching {
                val parsed = RealtimeProtocol.json.parseToJsonElement(output) as JsonObject
                (parsed["summary"] as? JsonPrimitive)?.content ?: output
            }.getOrDefault(output)
            update { copy(tools = tools.map { if (it.callId == id) it.copy(status = if (success) "done" else "failed", detail = readable.take(500)) else it }) }
            if (name == "set_flashlight" && "\"ok\":true" in output.replace(" ", "")) {
                torchOn = arguments["enabled"].toString().toBoolean()
                update { copy(flashlightOn = torchOn) }
            }
            if (!manual && current(generation) && id !in cancelledToolIds) {
                synchronized(toolUiLock) { pendingReadbackIds.add(callId) }
                client?.sendToolOutput(callId, output)
            }
            refreshToolStatus()
        }
        synchronized(toolJobs) {
            if (id in cancelledToolIds) job.cancel() else toolJobs[id] = job
        }
        job.invokeOnCompletion {
            synchronized(toolJobs) { toolJobs.remove(id) }
            refreshToolStatus()
        }
    }

    private fun summarizeArgs(name: String, arguments: JsonObject): String = when (name) {
        "web_search" -> (arguments["query"] as? JsonPrimitive)?.content?.take(120).orEmpty()
        "web_fetch" -> (arguments["url"] as? JsonPrimitive)?.content?.take(140).orEmpty()
        "calculator" -> (arguments["expression"] as? JsonPrimitive)?.content?.take(120).orEmpty()
        "set_flashlight" -> if ((arguments["enabled"] as? JsonPrimitive)?.content == "true") "Turn on" else "Turn off"
        "python_sandbox" -> (arguments["code"] as? JsonPrimitive)?.content?.lineSequence()?.firstOrNull { it.isNotBlank() }?.take(80).orEmpty()
        else -> ""
    }

    private fun refreshToolStatus() {
        val stateSnapshot = _state.value
        val running = stateSnapshot.tools.filter { it.status == "running" }
        val (streamingNames, hasReadback, inReadbackTurn) = synchronized(toolUiLock) {
            Triple(
                streamingToolCalls.values.map { it?.replace('_', ' ') ?: "tool" }.distinct(),
                pendingReadbackIds.isNotEmpty(),
                readbackResponseId != null && readbackResponseId == stateSnapshot.activeResponseId,
            )
        }
        val status = when {
            running.isNotEmpty() -> {
                val names = running.map { it.name.replace('_', ' ') }.distinct().joinToString(", ")
                "Running $names…"
            }
            streamingNames.isNotEmpty() -> "Preparing tool call: ${streamingNames.joinToString(", ")}…"
            hasReadback && inReadbackTurn -> "Thinking over tool result…"
            hasReadback -> "Tool result ready • reporting next…"
            stateSnapshot.active && stateSnapshot.callState == CallState.THINKING -> "Thinking…"
            else -> null
        }
        if (stateSnapshot.toolStatus != status) update { copy(toolStatus = status) }
    }

    private fun cancelPendingTools(notifyServer: Boolean) {
        val active: Map<String, Job> = synchronized(toolJobs) {
            val snapshot = toolJobs.toMap()
            cancelledToolIds.addAll(snapshot.keys)
            snapshot.values.forEach { it.cancel() }
            toolJobs.clear()
            snapshot
        }
        if (active.isEmpty()) return
        update {
            copy(tools = tools.map {
                if (active.containsKey(it.callId) && it.status == "running") it.copy(status = "cancelled", detail = "Cancelled by user") else it
            })
        }
        phoneTools.cancelPythonSandbox()
        if (notifyServer) active.keys.filter { it.startsWith("call_") }.forEach { callId -> client?.cancelFunctionCall(callId) }
        diagnostic("Cancelled ${active.size} pending tool operation(s)")
    }

    private fun configureAudio(speaker: Boolean) {
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes).build()
        audioManager.requestAudioFocus(focusRequest!!)
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        audioManager.isSpeakerphoneOn = speaker
    }

    @Synchronized
    private fun startLatencyMeasurement(asset: String) {
        val id = ++latencyCounter
        activeLatencyId = id
        update { copy(latencyMeasurements = (listOf(LatencyMeasurement(id = id, asset = asset)) + latencyMeasurements).take(12)) }
    }

    @Synchronized
    private fun markLatency(responseId: String?, change: LatencyMeasurement.() -> LatencyMeasurement) {
        val id = (responseId?.let { latencyOwners[it] } ?: activeLatencyId) ?: return
        if (responseId != null && latencyOwners[responseId] == null) latencyOwners[responseId] = id
        update { copy(latencyMeasurements = latencyMeasurements.map { if (it.id == id) it.change() else it }) }
    }

    private fun current(generation: Long) = generation == sessionGeneration && _state.value.active
    private fun update(change: LiveUiState.() -> LiveUiState) { _state.atomicUpdate { it.change() } }
    private fun diagnostic(message: String) {
        if (message.isBlank()) return
        // Keep a whole successful turn's events: its transcript/audio deltas
        // are hundreds of diagnostics and would otherwise evict the tool-call
        // and tool-output evidence that the live probe checks at the end.
        update { copy(diagnostics = (diagnostics + "${java.text.SimpleDateFormat.getTimeInstance().format(java.util.Date())}  $message").takeLast(2000)) }
    }
    private fun addTool(activity: ToolActivity) = update { copy(tools = (listOf(activity) + tools).take(50)) }

    private fun transcript(role: String, responseId: String?, itemId: String?, text: String, delta: Boolean) {
        if (text.isEmpty() && delta) return
        val key = if (role == "user") "user_${itemId ?: responseId ?: "live"}" else "assistant_${responseId ?: "live"}"
        val list = _state.value.transcripts.toMutableList()
        val index = list.indexOfFirst { it.id == key }
        val previous = list.getOrNull(index)
        if (previous?.isFinal == true && delta) return
        val prior = previous?.draft ?: previous?.text.orEmpty()
        val raw = if (delta) prior + text else text.ifBlank { prior }
        if (raw.isEmpty()) return
        val speech = if (role == "assistant") SpeechCues.parse(raw, delta) else null
        val entry = TranscriptEntry(key, role, speech?.text ?: raw, !delta, responseId,
            delivery = speech?.expression ?: previous?.delivery,
            draft = raw.takeIf { delta && role == "assistant" })
        if (index < 0) list += entry else list[index] = entry
        val caption = list.lastOrNull { it.role == "assistant" }?.text ?: ""
        update { copy(transcripts = list.takeLast(100), currentCaption = caption) }
    }

    override fun onCleared() { stopCall(); super.onCleared() }

    private inner class ClientCallback(private val generation: Long) : FishRealtimeClient.Listener {
        override fun onReady(sessionId: String, resumed: Boolean) {
            if (!current(generation)) return
            update { copy(callState = CallState.LISTENING, sessionId = sessionId, error = null, notice = if (resumed) "Session resumed" else "Live • speak naturally") }
        }
        override fun onDisconnected(message: String, willReconnect: Boolean) {
            if (!current(generation)) return
            synchronized(toolUiLock) { streamingToolCalls.clear(); pendingReadbackIds.clear(); readbackResponseId = null }
            if (willReconnect) update { copy(callState = CallState.RECONNECTING, notice = message, toolStatus = null) }
            else { update { copy(error = message) }; stopCall(); update { copy(callState = CallState.ERROR, error = message) } }
        }
        override fun onError(message: String, fatal: Boolean) {
            if (!current(generation)) return
            diagnostic("Error: $message")
            val result = if (message == "tool_turn_timeout") {
                // Never hide an already completed tool result behind a failed
                // model turn. This is raw tool output, not assistant prose.
                _state.value.tools.firstOrNull { it.status == "done" && it.name in setOf("web_search", "web_fetch") }
            } else null
            if (message == "tool_turn_timeout") {
                if (result != null) update {
                    copy(currentCaption = "Actual ${result.name} output (not an assistant summary): ${result.detail}",
                        notice = "Model continuation timed out. Showing the tool's actual result instead.")
                }
            }
            if (fatal) { stopCall(); update { copy(callState = CallState.ERROR, error = message) } }
            else if (message == "tool_turn_timeout" && result != null) update {
                copy(notice = "Model continuation timed out. Showing the tool's actual result instead.")
            }
            else update { copy(notice = message) }
        }
        override fun onResponseStarted(responseId: String) {
            if (!current(generation)) return
            markLatency(responseId) { copy(responseCreatedAtNs = if (responseCreatedAtNs == 0L) SystemClock.elapsedRealtimeNanos() else responseCreatedAtNs) }
            activeResponse = responseId
            activeResponseHasAudio = false
            synchronized(toolUiLock) {
                if (pendingReadbackIds.isNotEmpty() && readbackResponseId == null) {
                    readbackResponseId = responseId
                }
            }
            player?.startResponse(responseId)
            update { copy(callState = CallState.THINKING, activeResponseId = responseId) }
            refreshToolStatus()
        }
        override fun onAudio(responseId: String, pcm: ByteArray, sampleRate: Int) {
            if (!current(generation)) return
            if (autoInterruptOnNextAudio.compareAndSet(true, false)) replayTestClip("soft_interrupt_16k.wav")
            markLatency(responseId) { copy(firstAudioAtNs = if (firstAudioAtNs == 0L) SystemClock.elapsedRealtimeNanos() else firstAudioAtNs) }
            activeResponse = responseId
            activeResponseHasAudio = true
            synchronized(toolUiLock) {
                if (readbackResponseId == responseId) {
                    pendingReadbackIds.clear()
                    readbackResponseId = null
                }
            }
            player?.startResponse(responseId); player?.enqueue(responseId, pcm, sampleRate)
            update { copy(callState = CallState.SPEAKING) }
            refreshToolStatus()
        }
        override fun onTranscript(role: String, responseId: String?, itemId: String?, text: String, delta: Boolean) {
            if (role == "assistant" && text.isNotEmpty()) markLatency(responseId) { copy(firstTextAtNs = if (firstTextAtNs == 0L) SystemClock.elapsedRealtimeNanos() else firstTextAtNs) }
            if (current(generation)) transcript(role, responseId, itemId, text, delta)
        }
        // audio.done ends synthesis. Wait for response.done before retiring the turn.
        override fun onPlaybackDrain(responseId: String) = Unit
        override fun onInterrupted(responseId: String?) {
            if (!current(generation)) return
            if (responseId != null && activeResponse != responseId) return
            drainJob?.cancel()
            markLatency(responseId) { copy(interruptedAtNs = if (interruptedAtNs == 0L) SystemClock.elapsedRealtimeNanos() else interruptedAtNs) }
            val cursor = player?.interrupt(responseId)
            if (cursor != null && activeResponseHasAudio) client?.acknowledge(cursor.responseId, cursor.playedMs, truncate = true)
            if (responseId == null || responseId == activeResponse) {
                activeResponse = null
                activeResponseHasAudio = false
            }
            synchronized(toolUiLock) {
                streamingToolCalls.clear()
                if (readbackResponseId == responseId) readbackResponseId = null
            }
            update { copy(callState = CallState.LISTENING, activeResponseId = null, notice = "Interrupted • listening") }
            refreshToolStatus()
        }
        override fun onResponseDone(responseId: String?, cancelled: Boolean) {
            if (!current(generation)) return
            if (responseId != null && activeResponse != responseId) return
            val id = responseId ?: activeResponse
            if (id != null && !cancelled && activeResponseHasAudio) {
                val output = player ?: return
                drainJob?.cancel()
                drainJob = viewModelScope.launch {
                    val finished = kotlinx.coroutines.withTimeoutOrNull(40_000) {
                        while (current(generation) && activeResponse == id && !output.drained(id)) delay(25)
                        true
                    } == true
                    if (!current(generation) || activeResponse != id) return@launch
                    val played = output.playedMs(id)
                    if (!finished) {
                        output.interrupt(id)
                        diagnostic("Playback stalled. Cleared the remaining audio.")
                    }
                    client?.acknowledge(id, played, truncate = !finished)
                    finishResponse(id)
                }
                return
            }
            finishResponse(id, cancelled)
        }

        private fun finishResponse(responseId: String?, cancelled: Boolean = false) {
            if (responseId != null && activeResponse != responseId) return
            echoGuard.notePlaybackActive(false, SystemClock.elapsedRealtime())
            activeResponse = null
            activeResponseHasAudio = false
            synchronized(toolUiLock) {
                streamingToolCalls.clear()
                if (readbackResponseId == responseId) {
                    if (!cancelled) pendingReadbackIds.clear()
                    readbackResponseId = null
                }
            }
            update { copy(callState = if (active) CallState.LISTENING else callState, activeResponseId = null, outputLevel = 0f) }
            refreshToolStatus()
        }
        override fun onToolCall(callId: String, name: String, arguments: JsonObject) {
            if (current(generation)) executeTool(name, arguments, manual = false, callId, generation)
        }
        override fun onToolCallStreaming(callId: String, name: String?) {
            if (!current(generation)) return
            synchronized(toolUiLock) { streamingToolCalls[callId] = name ?: streamingToolCalls[callId] }
            refreshToolStatus()
        }
        override fun onDiagnostic(event: String) { if (current(generation)) diagnostic(event) }
    }
}
