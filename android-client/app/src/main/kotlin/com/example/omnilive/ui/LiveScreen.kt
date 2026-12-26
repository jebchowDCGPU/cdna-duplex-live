package com.example.omnilive.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LocalFlorist
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.omnilive.audio.VoiceFrame
import com.example.omnilive.avatar.ExpressionPolicy
import com.example.omnilive.model.AppPage
import com.example.omnilive.model.AvatarMode
import com.example.omnilive.model.CallState
import com.example.omnilive.model.LiveUiState
import com.example.omnilive.ui.components.AvatarStage
import com.example.omnilive.ui.components.CallAction
import com.example.omnilive.ui.components.PanelCard
import com.example.omnilive.ui.components.StatusPill
import com.example.omnilive.ui.components.VoiceOrb
import com.example.omnilive.ui.components.previewScript
import com.example.omnilive.ui.components.rememberVoice
import com.example.omnilive.ui.theme.Ink
import com.example.omnilive.ui.theme.Mint
import com.example.omnilive.ui.theme.Panel
import com.example.omnilive.ui.theme.Sakura
import com.example.omnilive.ui.theme.TextSecondary
import com.example.omnilive.ui.theme.Violet
import java.time.LocalTime
import kotlinx.coroutines.delay

@Composable
fun LiveScreen(
    state: LiveUiState, onStart: () -> Unit, onStop: () -> Unit, onMute: () -> Unit,
    onSpeaker: () -> Unit, onPage: (AppPage) -> Unit, onTextChanged: (String) -> Unit = {},
    onSendText: () -> Unit = {}, onStopSpeaking: () -> Unit = {}, onCancelTool: (String) -> Unit = {},
    voiceFrame: () -> VoiceFrame? = { null }, onAvatarMode: (AvatarMode) -> Unit = {}
) {
    val scroll = rememberScrollState()
    var expandedCaption by remember(state.activeResponseId) { mutableStateOf(false) }
    val display = state.settings.avatarMode
    var menu by remember { mutableStateOf(false) }
    var previewIndex by remember(state.active, display) { mutableIntStateOf(-1) }
    val beat = previewScript.getOrNull(previewIndex)
    LaunchedEffect(previewIndex) {
        if (previewIndex >= 0) {
            delay(2350)
            previewIndex = if (previewIndex == previewScript.lastIndex) -1 else previewIndex + 1
        }
    }
    val voice = rememberVoice(state.active && state.callState != CallState.RECONNECTING, voiceFrame)
    val audible by remember(voice) { derivedStateOf { voice.value?.responseId } }
    val status = beat?.status ?: if (audible != null) CallState.SPEAKING else state.callState
    val mood = remember(beat, audible, state.transcripts, state.activeResponseId, state.active, state.callState) {
        if (beat != null) ExpressionPolicy.classify(beat.line) else ExpressionPolicy.forTurn(state, audible)
    }
    val (greeting, japanese) = when (LocalTime.now().hour) {
        in 5..10 -> "Good morning" to "おはよう"
        in 11..17 -> "Good afternoon" to "こんにちは"
        else -> "Good evening" to "こんばんは"
    }
    BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
        val height = (maxHeight * if (state.active) .45f else .59f).coerceIn(166.dp, 560.dp)
        Column(Modifier.fillMaxSize()) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    if (display == AvatarMode.ORB) {
                        VoiceOrb(status, if (status == CallState.SPEAKING) state.outputLevel else state.micLevel,
                            Modifier.padding(top = 56.dp).sizeIn(maxWidth = 300.dp, maxHeight = 300.dp))
                    } else {
                        val attention = when {
                            beat != null -> if (status == CallState.LISTENING) .8f else 0f
                            !state.microphoneActive || state.muted || status != CallState.LISTENING -> 0f
                            else -> ((state.micLevel - .04f) * 5f).coerceIn(0f, 1f)
                        }
                        AvatarStage(height, status, mood, attention, voice, beat != null, display == AvatarMode.REDUCED)
                    }
                    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.LocalFlorist, null, tint = Sakura, modifier = Modifier.size(23.dp))
                        Spacer(Modifier.width(7.dp))
                        Text(if (display == AvatarMode.ORB) "Omni Live" else "Misaki", fontFamily = FontFamily.Serif, fontSize = 22.sp, maxLines = 1)
                        Spacer(Modifier.weight(1f))
                        if (state.active) StatusPill(formatTime(state.elapsedSeconds))
                        else if (display != AvatarMode.ORB) {
                            Surface(onClick = { previewIndex = if (beat == null) 0 else -1 },
                                shape = CircleShape, color = Ink.copy(alpha = .52f),
                                border = BorderStroke(1.dp, Color.White.copy(alpha = .22f))) {
                                Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(if (beat == null) Icons.Rounded.PlayArrow else Icons.Rounded.Stop, null, Modifier.size(17.dp))
                                    Spacer(Modifier.width(3.dp))
                                    Text(if (beat == null) "Preview" else "Stop preview", style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Icon(Icons.Rounded.Tune, "Avatar settings")
                            }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                for (option in AvatarMode.entries) {
                                    DropdownMenuItem(text = { Text(option.label, color = if (display == option) Sakura else TextSecondary) },
                                        onClick = { onAvatarMode(option); menu = false })
                                }
                            }
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (!state.active && beat == null && status == CallState.IDLE) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Spacer(Modifier.width(32.dp).height(1.dp).background(Sakura.copy(alpha = .4f)))
                            Text(japanese, color = Sakura, letterSpacing = 3.sp, style = MaterialTheme.typography.labelLarge)
                            Spacer(Modifier.width(32.dp).height(1.dp).background(Sakura.copy(alpha = .4f)))
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(greeting, style = MaterialTheme.typography.headlineMedium)
                    } else {
                        val hint = when {
                            beat != null -> "Silent preview · ${status.label}"
                            !state.active -> "Check your connection in Settings."
                            !state.microphoneActive -> "Text session • no microphone"
                            state.muted -> "Microphone is muted"
                            else -> "You can interrupt at any time."
                        }
                        Text(beat?.line ?: status.label, style = MaterialTheme.typography.titleLarge,
                            textAlign = TextAlign.Center, color = if (status == CallState.SPEAKING) Mint else MaterialTheme.colorScheme.onSurface)
                        Text(hint, style = MaterialTheme.typography.bodyMedium, color = if (beat != null) Violet else TextSecondary)
                    }
                    Spacer(Modifier.height(if (state.active) 10.dp else 22.dp))
                    state.error?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
                        TextButton(onClick = { onPage(AppPage.SETTINGS) }) { Text("Connection settings") }
                    }
                    val runningTool = state.tools.firstOrNull { it.status == "running" }
                    val activeStatus = state.toolStatus
                    if (activeStatus != null) {
                        val isToolBusy = runningTool != null
                        PanelCard {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = if (isToolBusy) Mint else Violet,
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    activeStatus,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (isToolBusy) Mint else Violet,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (runningTool != null) {
                                    TextButton(onClick = { onCancelTool(runningTool.callId) }) { Text("Cancel") }
                                }
                            }
                            if (runningTool != null && runningTool.argumentsSummary.isNotBlank()) {
                                Text(
                                    runningTool.argumentsSummary,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                    if (state.active || state.currentCaption.isNotBlank()) {
                        PanelCard {
                            val canStop = status == CallState.SPEAKING || state.activeResponseId != null
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = onStopSpeaking, enabled = canStop, modifier = Modifier.size(42.dp)) {
                                    Icon(Icons.Rounded.GraphicEq, contentDescription = "Stop assistant audio", tint = if (canStop) Mint else TextSecondary, modifier = Modifier.size(24.dp))
                                }
                                Spacer(Modifier.width(4.dp))
                                Text(if (canStop) "Stop speaking" else "Misaki", style = MaterialTheme.typography.labelLarge, color = if (canStop) Mint else TextSecondary)
                                Spacer(Modifier.weight(1f))
                                if (canStop) Text("Tap icon to interrupt", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                            }
                            Spacer(Modifier.height(8.dp))
                            val caption = state.currentCaption.ifBlank {
                                activeStatus ?: when {
                                    status == CallState.CONNECTING -> "Connecting…"
                                    status == CallState.RECONNECTING -> "Restoring your session…"
                                    status == CallState.THINKING -> "Thinking…"
                                    !state.microphoneActive -> "Send a message to continue."
                                    state.muted -> "Unmute or type to continue."
                                    else -> "Listening for your voice…"
                                }
                            }
                            var clipped by remember(caption) { mutableStateOf(false) }
                            Text(caption, style = MaterialTheme.typography.bodyLarge,
                                maxLines = if (expandedCaption) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis,
                                onTextLayout = { if (!expandedCaption) clipped = it.hasVisualOverflow })
                            if (expandedCaption || clipped) TextButton(onClick = { expandedCaption = !expandedCaption }) {
                                Text(if (expandedCaption) "Show less" else "Read more")
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                    val lastToolResult = state.tools.firstOrNull { it.status in setOf("done", "failed", "cancelled") }
                    if (lastToolResult != null) {
                        PanelCard {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("Last tool: ${lastToolResult.name.replace('_', ' ')}", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    lastToolResult.status.uppercase(),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = when (lastToolResult.status) { "done" -> Mint; "failed" -> MaterialTheme.colorScheme.error; else -> Violet },
                                    fontWeight = FontWeight.Bold,
                                )
                                Spacer(Modifier.width(6.dp))
                                TextButton(onClick = { onPage(AppPage.TOOLS) }) { Text("All") }
                            }
                            if (lastToolResult.argumentsSummary.isNotBlank()) {
                                Text(lastToolResult.argumentsSummary, style = MaterialTheme.typography.labelMedium, color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Spacer(Modifier.height(4.dp))
                            }
                            Text(lastToolResult.detail, style = MaterialTheme.typography.bodySmall, color = TextSecondary, maxLines = 4, overflow = TextOverflow.Ellipsis)
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                    if (!state.active) {
                        Button(onClick = onStart, modifier = Modifier.fillMaxWidth().height(58.dp), shape = RoundedCornerShape(24.dp), colors = ButtonDefaults.buttonColors(containerColor = Sakura)) {
                            if (state.callState == CallState.ERROR) Icon(Icons.Rounded.Mic, null) else Icon(Icons.Rounded.Call, contentDescription = null)
                            Spacer(Modifier.width(10.dp))
                            Text(if (state.callState == CallState.ERROR) "Try again" else "Start live conversation", style = MaterialTheme.typography.titleMedium)
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                    TextComposer(state, onTextChanged, onSendText)
                }
                state.notice?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = TextSecondary, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 12.dp)) }
                Spacer(Modifier.height(20.dp))
            }
            if (state.active) {
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                        CallAction(if (!state.microphoneActive || state.muted) Icons.Rounded.MicOff else Icons.Rounded.Mic, if (!state.microphoneActive) "Text only" else if (state.muted) "Unmute" else "Mute", onMute, selected = state.muted, enabled = state.microphoneActive)
                        CallAction(Icons.Rounded.VolumeUp, if (state.speaker) "Speaker" else "Earpiece", onSpeaker, selected = state.speaker)
                        CallAction(Icons.Rounded.VideocamOff, "Camera", {}, enabled = false)
                        CallAction(Icons.Rounded.CallEnd, "End", onStop, destructive = true)
                    }
                    Text("Camera is disabled for this audio-only Fish model", style = MaterialTheme.typography.labelMedium, color = TextSecondary, modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
    }
}

@Composable
private fun TextComposer(state: LiveUiState, onTextChanged: (String) -> Unit, onSendText: () -> Unit) {
    OutlinedTextField(
        value = state.textInput,
        onValueChange = onTextChanged,
        modifier = Modifier.fillMaxWidth(),
        placeholder = { Text("Type a message", color = TextSecondary) },
        shape = RoundedCornerShape(24.dp),
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = Panel, focusedContainerColor = Panel,
            unfocusedBorderColor = Color.Transparent, focusedBorderColor = Sakura,
        ),
        minLines = 1,
        maxLines = 4,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
        keyboardActions = KeyboardActions(onSend = { if (state.textInput.isNotBlank() && !state.sendingText) onSendText() }),
        trailingIcon = {
            if (state.sendingText) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            else IconButton(onClick = onSendText, enabled = state.textInput.isNotBlank()) {
                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = "Send text message", tint = if (state.textInput.isBlank()) TextSecondary else Mint)
            }
        },
    )
    if (!state.active) Text("Typing keeps your microphone off.", style = MaterialTheme.typography.labelMedium, color = TextSecondary, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
}

private fun formatTime(seconds: Long): String = "%02d:%02d".format(seconds / 60, seconds % 60)
