package com.example.omnilive

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.omnilive.model.AppPage
import com.example.omnilive.ui.ConversationScreen
import com.example.omnilive.ui.LiveScreen
import com.example.omnilive.ui.SettingsScreen
import com.example.omnilive.ui.ToolsScreen
import com.example.omnilive.ui.theme.Sakura

@Composable
fun MainNavigation(onRequestMicrophone: () -> Unit, viewModel: LiveViewModel = viewModel()) {
    val state by viewModel.state.collectAsState()
    BackHandler(enabled = state.page != AppPage.LIVE) { viewModel.selectPage(AppPage.LIVE) }
    val destinations = listOf(
        Triple(AppPage.LIVE, "Live", Icons.Rounded.GraphicEq),
        Triple(AppPage.CONVERSATION, "Chat", Icons.AutoMirrored.Rounded.Chat),
        Triple(AppPage.TOOLS, "Tools", Icons.Rounded.Widgets),
        Triple(AppPage.SETTINGS, "Settings", Icons.Rounded.Settings),
    )
    Scaffold(
        modifier = Modifier.fillMaxSize(), containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
                destinations.forEach { (page, label, icon) ->
                    NavigationBarItem(
                        selected = state.page == page, onClick = { viewModel.selectPage(page) },
                        icon = { Icon(icon, contentDescription = label) }, label = { Text(label) },
                        colors = NavigationBarItemDefaults.colors(selectedIconColor = Sakura, selectedTextColor = Sakura, indicatorColor = Sakura.copy(alpha = .12f), unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant, unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant),
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = 720.dp).fillMaxSize()) {
                when (state.page) {
                    AppPage.LIVE -> LiveScreen(state,
                        onStart = { if (viewModel.canRecordAudio) viewModel.startCall() else onRequestMicrophone() },
                        onStop = viewModel::stopCall, onMute = viewModel::toggleMute, onSpeaker = viewModel::toggleSpeaker, onPage = viewModel::selectPage,
                        onTextChanged = viewModel::updateTextInput, onSendText = viewModel::sendText, onStopSpeaking = viewModel::stopSpeaking,
                        onCancelTool = viewModel::cancelTool, voiceFrame = viewModel::voiceFrame,
                        onAvatarMode = { viewModel.updateSettings(state.settings.copy(avatarMode = it)) })
                    AppPage.CONVERSATION -> ConversationScreen(state, viewModel::clearTranscript)
                    AppPage.TOOLS -> ToolsScreen(viewModel)
                    AppPage.SETTINGS -> SettingsScreen(viewModel)
                }
            }
        }
    }
}
