package com.example.omnilive.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.omnilive.LiveViewModel
import com.example.omnilive.model.AvatarMode
import com.example.omnilive.model.MisakiProfile
import com.example.omnilive.model.ConversationLanguage
import com.example.omnilive.ui.components.PanelCard
import com.example.omnilive.ui.components.SectionHeading
import com.example.omnilive.ui.components.SettingsGroup
import com.example.omnilive.ui.theme.Mint
import com.example.omnilive.ui.theme.TextSecondary

@Composable
fun SettingsScreen(viewModel: LiveViewModel) {
    val state by viewModel.state.collectAsState()
    val settings = state.settings
    val context = LocalContext.current
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val mime = context.contentResolver.getType(uri) ?: "audio/wav"
            viewModel.updateSettings(settings.copy(referenceAudioUri = uri.toString(), referenceAudioMime = mime))
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 22.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SectionHeading("設定", "Settings", "Connection and tool changes apply to your next call.")
        SettingsGroup("Misaki  ·  美咲", "Her story, language and expression") {
            Text("I grew up above my grandmother’s little café by the sea in Kamakura. She taught me to sketch while the coffee cooled. I still draw shopfronts on evening walks, and I keep old train tickets between the pages. My favorite dessert? Yuzu pudding.", style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(12.dp))
            Text("Reply language", style = MaterialTheme.typography.titleMedium)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ConversationLanguage.entries.forEach { language ->
                    FilterChip(selected = settings.language == language,
                        onClick = { viewModel.updateSettings(settings.copy(language = language)) },
                        label = { Text(language.label) })
                }
            }
            Text(if (MisakiProfile.voice(settings) != settings.voice) "Cantonese uses the registered my_yue_demo voice on this server."
                 else "Auto follows your language. A custom voice or reference recording takes priority.",
                 style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            SettingToggle("Expressive voice", "Ask Fish S2-Pro to match Misaki’s tone to the conversation.", settings.expressiveVoice) {
                viewModel.updateSettings(settings.copy(expressiveVoice = it))
            }
        }
        SettingsGroup("Live appearance", settings.avatarMode.label) {
            for (mode in AvatarMode.entries) {
                FilterChip(selected = settings.avatarMode == mode,
                    onClick = { viewModel.updateSettings(settings.copy(avatarMode = mode)) },
                    label = { Text(mode.label) })
            }
        }
        SettingsGroup("Connection", settings.server.substringAfter("://").substringAfterLast('@').substringBefore('/').substringBefore('?')) {
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(settings.server, { viewModel.updateSettings(settings.copy(server = it)) }, Modifier.fillMaxWidth(), label = { Text("WebSocket origin") }, supportingText = { Text("Default LAN: ws://192.168.12.10:8091") }, singleLine = true)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(settings.model, { viewModel.updateSettings(settings.copy(model = it.trimStart())) }, Modifier.fillMaxWidth(), label = { Text("Thinker model") }, singleLine = true)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(settings.apiKey, { viewModel.updateSettings(settings.copy(apiKey = it)) }, Modifier.fillMaxWidth(), label = { Text("API key (optional)") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), singleLine = true)
            Spacer(Modifier.height(14.dp))
            Button(onClick = viewModel::testConnection, enabled = !state.testingConnection) {
                if (state.testingConnection) CircularProgressIndicator(Modifier.height(18.dp), strokeWidth = 2.dp) else Text("Test server health")
            }
            state.connectionTest?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = if (it.startsWith("Server healthy")) Mint else MaterialTheme.colorScheme.error) }
        }
        SettingsGroup("Voice & responses", MisakiProfile.voice(settings).ifBlank { "Select a voice" }) {
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(settings.voice, { viewModel.updateSettings(settings.copy(voice = it.trimStart())) }, Modifier.fillMaxWidth(), label = { Text("Voice name") }, supportingText = { Text("Vivian selects an automatic voice on this server.") }, singleLine = true)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = viewModel::refreshVoices, enabled = !state.voiceBusy) {
                    Text("Load server voices")
                }
                if (state.voiceBusy) CircularProgressIndicator(Modifier.height(18.dp), strokeWidth = 2.dp)
            }
            val voiceChoices = (listOf("Vivian") + state.availableVoices).distinct()
            if (voiceChoices.size > 1) {
                Spacer(Modifier.height(8.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    voiceChoices.forEach { voiceName ->
                        FilterChip(
                            selected = settings.voice.equals(voiceName, ignoreCase = true),
                            onClick = { viewModel.updateSettings(settings.copy(voice = voiceName, referenceAudioUri = "")) },
                            label = { Text(voiceName) },
                        )
                    }
                }
                val removable = state.availableVoices.filter { !it.equals("default", ignoreCase = true) && !it.equals("vivian", ignoreCase = true) }
                if (removable.any { it.equals(settings.voice, ignoreCase = true) }) {
                    OutlinedButton(onClick = { viewModel.deleteVoiceClone(settings.voice) }, enabled = !state.voiceBusy) {
                        Text("Delete '${settings.voice}' from server")
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(settings.outputRate.takeIf { it > 0 }?.toString() ?: "", { value -> viewModel.updateSettings(settings.copy(outputRate = value.filter(Char::isDigit).take(6).toIntOrNull() ?: 0)) }, Modifier.fillMaxWidth(), label = { Text("Output sample rate (Hz)") }, supportingText = { Text("24000 for Qwen3-TTS • 44100 for S2-Pro") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(settings.instructions, { viewModel.updateSettings(settings.copy(instructions = it.take(3000))) }, Modifier.fillMaxWidth(), label = { Text("Assistant instructions") }, minLines = 4, maxLines = 8)
        }
        SettingsGroup("Voice cloning", if (settings.referenceAudioUri.isBlank()) "Choose a reference recording" else "Reference recording selected") {
            Spacer(Modifier.height(8.dp))
            Text("Choose a clean 5–15 s clip (max 10 MB, 0.3–30 s). WAV/FLAC/OGG decode directly; MP3, M4A, AAC, and WebM use server ffmpeg. Upload it to register a reusable voice via POST /v1/audio/voices, or leave it selected for inline cloning on the next call.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            Spacer(Modifier.height(12.dp))
            OutlinedButton(onClick = { audioPicker.launch(arrayOf("audio/*")) }, modifier = Modifier.fillMaxWidth(), enabled = !state.voiceBusy) {
                Text(if (settings.referenceAudioUri.isBlank()) "Choose reference audio" else "Replace reference audio")
            }
            if (settings.referenceAudioUri.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text("Selected: ${settings.referenceAudioUri.substringAfterLast('/')} (${settings.referenceAudioMime})", style = MaterialTheme.typography.labelMedium, color = Mint)
                OutlinedButton(onClick = { viewModel.updateSettings(settings.copy(referenceAudioUri = "", referenceText = "")) }, modifier = Modifier.fillMaxWidth(), enabled = !state.voiceBusy) { Text("Remove reference") }
            }
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = state.cloneVoiceName,
                onValueChange = viewModel::setCloneVoiceName,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Clone voice name") },
                supportingText = { Text("1–64 chars: a–z, 0–9, '.', '_', '-' (for POST /v1/audio/voices)") },
                singleLine = true,
            )
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = settings.referenceText,
                onValueChange = { viewModel.updateSettings(settings.copy(referenceText = it.take(2000))) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Reference transcript (ref_text)") },
                supportingText = { Text("Optional • recommended exact transcript of the clip for best quality") },
                minLines = 2, maxLines = 4,
            )
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = viewModel::uploadVoiceClone,
                enabled = !state.voiceBusy && settings.referenceAudioUri.isNotBlank() && state.cloneVoiceName.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (state.voiceBusy) CircularProgressIndicator(Modifier.height(18.dp), strokeWidth = 2.dp)
                else Text("Upload voice to server")
            }
            state.voiceStatus?.let { status ->
                Spacer(Modifier.height(8.dp))
                val isError = status.startsWith("Upload failed") || status.startsWith("Voice list failed") || status.startsWith("Delete failed") || status.startsWith("Enter ") || status.startsWith("Choose ")
                Text(status, style = MaterialTheme.typography.bodyMedium, color = if (isError) MaterialTheme.colorScheme.error else Mint)
            }
            Spacer(Modifier.height(6.dp))
            Text("Uploaded voices persist on the server and are selected automatically above. Inline clips are sent only when starting the next call.", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
        }
        SettingsGroup("Call behavior", "Speaker, echo reduction and reconnect") {
            SettingToggle("Speech enhancement", "Voice-communication input plus hardware echo cancellation and noise suppression (AGC off)", settings.audioProcessing) { viewModel.updateSettings(settings.copy(audioProcessing = it)) }
            SettingToggle("Speakerphone echo guard", "Suppresses low-level speaker bleed during playback while keeping loud barge-in and full headphone duplex", settings.speakerEchoGuard) { viewModel.updateSettings(settings.copy(speakerEchoGuard = it)) }
            SettingToggle("Speaker by default", "Use the loudspeaker at the beginning of each call", settings.speakerDefault) { viewModel.updateSettings(settings.copy(speakerDefault = it)) }
            SettingToggle("Reconnect automatically", "Attempt session resume, then recover a dropped connection up to five times", settings.reconnect) { viewModel.updateSettings(settings.copy(reconnect = it)) }
        }
        if (com.example.omnilive.BuildConfig.DEBUG) {
            PanelCard {
                Text("Realtime audio tests", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                Text("Debug-only replay of supplied vLLM-Omni 16 kHz PCM fixtures. This validates the app's WebSocket and playback path; it is not a physical microphone test. Start a call first.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = { viewModel.replayTestClip("response_required_16k.wav") }, enabled = state.active, modifier = Modifier.fillMaxWidth()) { Text("Replay response test clip") }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { viewModel.replayTestClip("soft_interrupt_16k.wav") }, enabled = state.active, modifier = Modifier.fillMaxWidth()) { Text("Replay interruption test clip") }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = viewModel::replayConversationTest, enabled = state.active, modifier = Modifier.fillMaxWidth()) { Text("Run response + interruption test") }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { viewModel.replayTestClip("calculator_prompt_16k.wav") }, enabled = state.active, modifier = Modifier.fillMaxWidth()) { Text("Run calculator tool probe") }
            }
        }
        SettingsGroup("Network & privacy", "Permissions and server security") {
            Spacer(Modifier.height(10.dp))
            Text("Debug builds allow ws:// on your local network. Release builds require wss://. Use headphones for the most reliable barge-in on speakerphone.\n\nCamera streaming is intentionally unavailable with Fish Realtime1-Mini. Location and flashlight permissions affect phone tools only. Live calls end when this app leaves the foreground.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun SettingToggle(title: String, detail: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.titleMedium); Spacer(Modifier.height(4.dp)); Text(detail, style = MaterialTheme.typography.bodyMedium, color = TextSecondary) }
        Switch(checked, onChecked)
    }
}
