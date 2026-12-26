package com.example.omnilive.settings

import android.content.Context
import com.example.omnilive.model.AppSettings
import com.example.omnilive.model.AvatarMode
import com.example.omnilive.model.MisakiProfile
import com.example.omnilive.model.ConversationLanguage

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("omni_live_settings", Context.MODE_PRIVATE)

    fun load(): AppSettings {
        val enabledTools = prefs.getStringSet("enabledTools", AppSettings().enabledTools)!!.toMutableSet()
        if (!prefs.getBoolean("tools_v2_web_fetch", false)) {
            enabledTools += "web_fetch"
            prefs.edit().putStringSet("enabledTools", enabledTools).putBoolean("tools_v2_web_fetch", true).apply()
        }
        if (!prefs.getBoolean("tools_v3_python_sandbox", false)) {
            enabledTools += "python_sandbox"
            prefs.edit().putStringSet("enabledTools", enabledTools).putBoolean("tools_v3_python_sandbox", true).apply()
        }
        val storedRate = prefs.getInt("outputRate", 44100)
        val outputRate = if (!prefs.getBoolean("s2pro_defaults_v1", false) && storedRate == 24000) 44100 else storedRate
        prefs.edit().putInt("outputRate", outputRate).putBoolean("s2pro_defaults_v1", true).apply()
        return AppSettings(
        avatarMode = AvatarMode.entries.find { it.name == prefs.getString("avatarMode", null) } ?: AvatarMode.CHARACTER,
        server = prefs.getString("server", AppSettings().server)!!,
        model = prefs.getString("model", AppSettings().model)!!,
        apiKey = prefs.getString("apiKey", "")!!,
        voice = prefs.getString("voice", "Vivian")!!,
        outputRate = outputRate,
        instructions = MisakiProfile.restoreStyle(prefs.getString("instructions", null)),
        language = ConversationLanguage.entries.find { it.name == prefs.getString("conversationLanguage", null) } ?: ConversationLanguage.AUTO,
        expressiveVoice = prefs.getBoolean("expressiveVoice", true),
        audioProcessing = prefs.getBoolean("audioProcessing", true),
        speakerEchoGuard = prefs.getBoolean("speakerEchoGuard", true),
        speakerDefault = prefs.getBoolean("speakerDefault", true),
        reconnect = prefs.getBoolean("reconnect", true),
        referenceAudioUri = prefs.getString("referenceAudioUri", "")!!,
        referenceAudioMime = prefs.getString("referenceAudioMime", "audio/wav")!!,
        referenceText = prefs.getString("referenceText", "")!!,
            enabledTools = enabledTools.toSet(),
        )
    }

    fun save(settings: AppSettings) {
        prefs.edit()
            .putString("avatarMode", settings.avatarMode.name)
            .putString("server", settings.server.trim())
            .putString("model", settings.model.trim())
            .putString("apiKey", settings.apiKey)
            .putString("voice", settings.voice.trim())
            .putInt("outputRate", settings.outputRate)
            .putString("instructions", settings.instructions)
            .putString("conversationLanguage", settings.language.name)
            .putBoolean("expressiveVoice", settings.expressiveVoice)
            .putBoolean("audioProcessing", settings.audioProcessing)
            .putBoolean("speakerEchoGuard", settings.speakerEchoGuard)
            .putBoolean("speakerDefault", settings.speakerDefault)
            .putBoolean("reconnect", settings.reconnect)
            .putString("referenceAudioUri", settings.referenceAudioUri)
            .putString("referenceAudioMime", settings.referenceAudioMime)
            .putString("referenceText", settings.referenceText)
            .putStringSet("enabledTools", settings.enabledTools.toSet())
            .apply()
    }
}
