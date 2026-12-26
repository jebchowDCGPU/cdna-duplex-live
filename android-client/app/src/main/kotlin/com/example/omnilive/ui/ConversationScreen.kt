package com.example.omnilive.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.omnilive.R
import com.example.omnilive.model.LiveUiState
import com.example.omnilive.ui.components.PanelCard
import com.example.omnilive.ui.components.SectionHeading
import com.example.omnilive.ui.theme.Mint
import com.example.omnilive.ui.theme.Sakura
import com.example.omnilive.ui.theme.TextSecondary

@Composable
fun ConversationScreen(state: LiveUiState, onClear: () -> Unit) {
    var diagnosticsOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(horizontal = 22.dp, vertical = 22.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) { SectionHeading("会話", "Conversation", "Captions from your current session.") }
            IconButton(onClick = onClear) { Icon(Icons.Rounded.DeleteOutline, "Clear conversation") }
        }
        Spacer(Modifier.height(18.dp))
        Surface(onClick = { diagnosticsOpen = !diagnosticsOpen }, color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .5f), shape = RoundedCornerShape(16.dp)) {
            Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.BugReport, null, Modifier.widthIn(max = 20.dp), tint = TextSecondary)
                Text("  Diagnostics • ${state.diagnostics.size} events", color = TextSecondary, style = MaterialTheme.typography.labelLarge)
            }
        }
        Spacer(Modifier.height(14.dp))
        state.latencyMeasurements.firstOrNull()?.let { measurement ->
            PanelCard {
                Text("Client timing • ${measurement.asset.removeSuffix(".wav")}", style = MaterialTheme.typography.titleMedium, color = Mint)
                Spacer(Modifier.height(10.dp))
                TimingLine("TTFT · first text", elapsedMs(measurement.speechEndNs, measurement.firstTextAtNs))
                TimingLine("TTFA · first audio packet", elapsedMs(measurement.speechEndNs, measurement.firstAudioAtNs))
                TimingLine("AudioTrack playback start", elapsedMs(measurement.speechEndNs, measurement.playbackStartedAtNs))
                if (measurement.interruptedAtNs > 0) TimingLine("Interrupted", elapsedMs(measurement.speechEndNs, measurement.interruptedAtNs))
                Spacer(Modifier.height(8.dp))
                Text("From final speech PCM append. Playback start is device-side AudioTrack initiation, not a physical-speaker measurement.", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
            }
            Spacer(Modifier.height(14.dp))
        }
        if (diagnosticsOpen) {
            PanelCard(Modifier.weight(1f)) {
                Text("Connection events", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                LazyColumn(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    items(state.diagnostics.asReversed()) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 16.sp, color = TextSecondary) }
                }
            }
        } else if (state.transcripts.isEmpty()) {
            Column(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Image(painterResource(R.drawable.sakura_dusk), null, Modifier.size(116.dp).clip(CircleShape))
                Spacer(Modifier.height(12.dp))
                Text("A quiet moment", style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(6.dp))
                Text("Start a call or type a message on Live. Your conversation will appear here.", style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, color = TextSecondary)
            }
        } else {
            LazyColumn(Modifier.fillMaxWidth().weight(1f), reverseLayout = true, verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom)) {
                items(state.transcripts.asReversed(), key = { it.id }) { entry ->
                    val assistant = entry.role == "assistant"
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (assistant) Arrangement.Start else Arrangement.End) {
                        Column {
                            Text(if (assistant) "Misaki" else "You", style = MaterialTheme.typography.labelMedium, color = if (assistant) Sakura else Mint, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(4.dp))
                            Surface(shape = RoundedCornerShape(20.dp, 20.dp, if (assistant) 20.dp else 4.dp, if (assistant) 4.dp else 20.dp), color = if (assistant) MaterialTheme.colorScheme.surfaceVariant else Mint.copy(alpha = .12f)) {
                                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp).widthIn(max = 310.dp)) {
                                    Text(entry.text, style = MaterialTheme.typography.bodyLarge)
                                    if (!entry.isFinal) Text("LIVE", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TimingLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
    }
}

private fun elapsedMs(speechEndNs: Long, eventNs: Long): String =
    if (speechEndNs <= 0 || eventNs <= 0L || eventNs < speechEndNs) "pending" else "%.0f ms".format((eventNs - speechEndNs) / 1_000_000.0)
