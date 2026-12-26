package com.example.omnilive.model

enum class CallState(val label: String) {
    IDLE("Ready"), CONNECTING("Connecting"), LISTENING("Listening"),
    THINKING("Thinking"), SPEAKING("Speaking"), RECONNECTING("Reconnecting"), ERROR("Needs attention")
}

enum class AppPage(val label: String) { LIVE("Live"), CONVERSATION("Chat"), TOOLS("Tools"), SETTINGS("Settings") }
enum class SpeakerRoute { SPEAKER, EARPIECE }

data class TranscriptEntry(
    val id: String,
    val role: String,
    val text: String,
    val isFinal: Boolean = false,
    val responseId: String? = null,
    val delivery: com.example.omnilive.avatar.Expression? = null,
    internal val draft: String? = null,
)

data class ToolActivity(
    val callId: String,
    val name: String,
    val status: String,
    val detail: String,
    val argumentsSummary: String = "",
    val timestamp: Long = System.currentTimeMillis(),
)

data class LatencyMeasurement(
    val id: Long,
    val asset: String,
    val speechEndNs: Long = 0,
    val responseCreatedAtNs: Long = 0,
    val firstTextAtNs: Long = 0,
    val firstAudioAtNs: Long = 0,
    val playbackStartedAtNs: Long = 0,
    val interruptedAtNs: Long = 0,
)

enum class AvatarMode(val label: String) { CHARACTER("Character"), REDUCED("Reduced motion"), ORB("Classic orb") }

data class AppSettings(
    val avatarMode: AvatarMode = AvatarMode.CHARACTER,
    val server: String = "ws://192.168.12.10:8091",
    val model: String = "/staging/models/realtime1-mini-thinker-mxfp4-moe",
    val apiKey: String = "",
    val voice: String = "Vivian",
    val outputRate: Int = 44100,
    val instructions: String = MisakiProfile.DEFAULT_STYLE,
    val language: ConversationLanguage = ConversationLanguage.AUTO,
    val expressiveVoice: Boolean = true,
    val audioProcessing: Boolean = true,
    val speakerEchoGuard: Boolean = true,
    val speakerDefault: Boolean = true,
    val reconnect: Boolean = true,
    val referenceAudioUri: String = "",
    val referenceAudioMime: String = "audio/wav",
    val referenceText: String = "",
    val enabledTools: Set<String> = setOf("calculator", "get_current_datetime", "get_battery_status", "get_device_location", "set_flashlight", "web_search", "web_fetch", "python_sandbox"),
)

data class LiveUiState(
    val page: AppPage = AppPage.LIVE,
    val callState: CallState = CallState.IDLE,
    val active: Boolean = false,
    val muted: Boolean = false,
    val microphoneActive: Boolean = false,
    val speaker: Boolean = true,
    val micLevel: Float = 0f,
    val outputLevel: Float = 0f,
    val elapsedSeconds: Long = 0,
    val error: String? = null,
    val notice: String? = null,
    val sessionId: String? = null,
    val activeResponseId: String? = null,
    val currentCaption: String = "",
    val transcripts: List<TranscriptEntry> = emptyList(),
    val diagnostics: List<String> = emptyList(),
    val latencyMeasurements: List<LatencyMeasurement> = emptyList(),
    val tools: List<ToolActivity> = emptyList(),
    val toolStatus: String? = null,
    val settings: AppSettings = AppSettings(),
    val connectionTest: String? = null,
    val testingConnection: Boolean = false,
    val availableVoices: List<String> = emptyList(),
    val cloneVoiceName: String = "",
    val voiceBusy: Boolean = false,
    val voiceStatus: String? = null,
    val calculatorInput: String = "(2 + 3) * 4",
    val calculatorResult: String = "",
    val webSearchQuery: String = "Latest Android news",
    val webFetchUrl: String = "https://example.com",
    val textInput: String = "",
    val sendingText: Boolean = false,
    val pythonSource: String = "# Basic Python sandbox\nvalues = [1, 2, 3, 4]\nprint(sandbox.dumps({\"mean\": statistics.mean(values), \"sum\": sum(values), \"time\": now()}))",
    val locationGranted: Boolean = false,
    val cameraPermissionGranted: Boolean = false,
    val flashlightOn: Boolean = false,
)
