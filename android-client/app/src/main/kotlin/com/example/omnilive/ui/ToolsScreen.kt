package com.example.omnilive.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.omnilive.LiveViewModel
import com.example.omnilive.ui.components.PanelCard
import com.example.omnilive.ui.components.SectionHeading
import com.example.omnilive.ui.components.StatusPill
import com.example.omnilive.ui.theme.Mint
import com.example.omnilive.ui.theme.Sakura
import com.example.omnilive.ui.theme.TextSecondary
import com.example.omnilive.ui.theme.Violet

@Composable
fun ToolsScreen(viewModel: LiveViewModel) {
    val state by viewModel.state.collectAsState()
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        viewModel.refreshPermissionState()
        if (viewModel.canUseLocation) viewModel.runTool("get_device_location")
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.refreshPermissionState()
        if (it) viewModel.runTool("set_flashlight")
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 22.dp, vertical = 22.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        SectionHeading("ツール", "Tools", "Choose what the assistant can use. Tap a tool to see details and run it yourself.")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusPill("${state.settings.enabledTools.size} enabled")
            StatusPill("Applies next call", Violet)
        }
        ToolCard("calculator", "Calculator", "Fast, private arithmetic without sending expressions to a third party.", Icons.Rounded.Calculate, state.settings.enabledTools.contains("calculator"), { viewModel.toggleTool("calculator") }) {
            OutlinedTextField(
                value = state.calculatorInput, onValueChange = viewModel::calculatorInput, modifier = Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Expression") }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { viewModel.runCalculator() }),
            )
            if (state.calculatorResult.isNotEmpty()) Text("= ${state.calculatorResult}", style = MaterialTheme.typography.headlineSmall, color = Mint)
            ToolRunButton("Calculate", viewModel::runCalculator)
        }
        ToolCard("python_sandbox", "Python sandbox", "Run short, dependency-free Python in an isolated service. Basic libraries are included; network, shell, native-code loading, subprocesses and multi-thread/process escapes are unavailable. Time and output are capped. The sandbox is a policy boundary, not a security guarantee for hostile code.", Icons.Rounded.Code, state.settings.enabledTools.contains("python_sandbox"), { viewModel.toggleTool("python_sandbox") }) {
            OutlinedTextField(
                value = state.pythonSource,
                onValueChange = viewModel::setPythonSource,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Python source") },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                minLines = 7,
                maxLines = 14,
            )
            ToolRunButton("Run Python script") { viewModel.runTool("python_sandbox") }
        }
        ToolCard("web_search", "Web search", "Search the public web for a short query and return ranked titles, snippets, and direct destination URLs. Queries leave this phone only when you run this tool or the agent uses it. No API key is required.", Icons.Rounded.Search, state.settings.enabledTools.contains("web_search"), { viewModel.toggleTool("web_search") }) {
            OutlinedTextField(
                value = state.webSearchQuery,
                onValueChange = viewModel::webSearchQuery,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Search query") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { viewModel.runTool("web_search") }),
            )
            ToolRunButton("Search the web") { viewModel.runTool("web_search") }
        }
        ToolCard("web_fetch", "Web fetch", "Asynchronously download readable text from a public webpage without pausing voice. No JavaScript is executed. Private/local network targets, credentials, oversized pages, and non-text files are rejected.", Icons.Rounded.Public, state.settings.enabledTools.contains("web_fetch"), { viewModel.toggleTool("web_fetch") }) {
            OutlinedTextField(
                value = state.webFetchUrl, onValueChange = viewModel::webFetchUrl, modifier = Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Public page URL") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { viewModel.runTool("web_fetch") }),
            )
            ToolRunButton("Fetch readable text") { viewModel.runTool("web_fetch") }
        }
        SimpleToolCard("get_current_datetime", "Date & time", "Local time, calendar date, and time zone from this phone.", Icons.Rounded.Schedule, state, viewModel) {
            ToolRunButton("Read current time") { viewModel.runTool("get_current_datetime") }
        }
        SimpleToolCard("get_battery_status", "Battery status", "Battery percentage and whether the phone is charging.", Icons.Rounded.BatteryFull, state, viewModel) {
            ToolRunButton("Check battery") { viewModel.runTool("get_battery_status") }
        }
        ToolCard("get_device_location", "Approximate location", "Coordinates and accuracy from the best recent phone fix. No location is sent unless you run it or the model calls it.", Icons.Rounded.LocationOn, state.settings.enabledTools.contains("get_device_location"), { viewModel.toggleTool("get_device_location") }) {
            Text(if (state.locationGranted) "Location permission granted" else "Permission is requested only when you use this tool.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
            ToolRunButton("Locate this phone") {
                if (viewModel.canUseLocation) viewModel.runTool("get_device_location")
                else locationPermission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
            }
        }
        ToolCard("set_flashlight", "Flashlight", "Control the rear torch by voice. CAMERA PERMISSION is for the flashlight only—Fish still receives no video.", Icons.Rounded.FlashlightOn, state.settings.enabledTools.contains("set_flashlight"), { viewModel.toggleTool("set_flashlight") }) {
            Text(if (state.flashlightOn) "Torch is on" else "Torch is off", style = MaterialTheme.typography.bodyMedium, color = if (state.flashlightOn) Mint else TextSecondary)
            ToolRunButton(if (state.flashlightOn) "Turn flashlight off" else "Turn flashlight on") {
                if (viewModel.canUseCamera) viewModel.runTool("set_flashlight") else cameraPermission.launch(Manifest.permission.CAMERA)
            }
        }
        Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.Rounded.Security, null, tint = TextSecondary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.size(10.dp))
            Text("Tool calls run asynchronously so microphone and speaker audio continue. Results are visible below and are sent only to your configured server.", style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        }
        if (state.tools.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            Text("Recent activity", style = MaterialTheme.typography.titleLarge)
            state.tools.take(8).forEach { activity ->
                PanelCard {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(activity.name.replace('_', ' '), style = MaterialTheme.typography.titleMedium)
                        if (activity.status == "running") {
                            TextButton(onClick = { viewModel.cancelTool(activity.callId) }) { Text("Cancel") }
                        } else {
                            Text(activity.status.uppercase(), style = MaterialTheme.typography.labelMedium, color = when (activity.status) { "done" -> Mint; "failed" -> MaterialTheme.colorScheme.error; else -> Violet })
                        }
                    }
                    if (activity.argumentsSummary.isNotBlank()) {
                        Text(activity.argumentsSummary, style = MaterialTheme.typography.labelMedium, color = TextSecondary)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(activity.detail, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }
}

@Composable
private fun SimpleToolCard(name: String, title: String, description: String, icon: ImageVector, state: com.example.omnilive.model.LiveUiState, viewModel: LiveViewModel, content: @Composable () -> Unit) {
    ToolCard(name, title, description, icon, state.settings.enabledTools.contains(name), { viewModel.toggleTool(name) }, content = { content() })
}

@Composable
private fun ToolCard(name: String, title: String, description: String, icon: ImageVector, enabled: Boolean, onToggle: () -> Unit, content: @Composable () -> Unit) {
    var expanded by rememberSaveable(name) { mutableStateOf(false) }
    PanelCard {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clickable { expanded = !expanded }.padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = Sakura, modifier = Modifier.size(24.dp))
                Spacer(Modifier.size(12.dp))
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    if (expanded) "Collapse $title" else "Expand $title", tint = TextSecondary)
                Spacer(Modifier.size(10.dp))
            }
            Switch(checked = enabled, onCheckedChange = { onToggle() })
        }
        if (!expanded) return@PanelCard
        Spacer(Modifier.height(9.dp))
        Text(description, style = MaterialTheme.typography.bodyMedium, color = TextSecondary)
        Spacer(Modifier.height(12.dp))
        if (enabled) content() else Text("Enable to make this tool available during your next call.", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
    }
}

@Composable
private fun ToolRunButton(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick) {
        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.size(6.dp))
        Text(label)
    }
}
