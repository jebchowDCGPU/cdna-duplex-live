package com.example.omnilive.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.omnilive.model.CallState
import com.example.omnilive.model.LiveUiState
import com.example.omnilive.ui.theme.OmniLiveTheme
import org.junit.Rule
import androidx.compose.ui.test.assertIsEnabled
import org.junit.Test

class LiveScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test fun welcomeScreenStartsConversation() {
        compose.setContent { OmniLiveTheme { LiveScreen(LiveUiState(), {}, {}, {}, {}, {}) } }
        compose.onNodeWithText("Start live conversation").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Voice visualizer: Ready").assertIsDisplayed()
    }

    @Test fun previewWithoutAMicrophoneOrConnection() {
        var started = false
        compose.setContent { OmniLiveTheme { LiveScreen(LiveUiState(), { started = true }, {}, {}, {}, {}) } }
        compose.onNodeWithText("Preview").performClick()
        compose.onNodeWithText("Silent preview", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Stop preview").performClick()
        compose.onNodeWithText("Preview").assertIsDisplayed()
        compose.runOnIdle { org.junit.Assert.assertFalse(started) }
    }

    @Test fun avatarMenuOffersReducedMotionAndClassicOrb() {
        var chosen = ""
        compose.setContent { OmniLiveTheme { LiveScreen(LiveUiState(), {}, {}, {}, {}, {},
            onAvatarMode = { chosen = it.label }) } }
        compose.onNodeWithContentDescription("Avatar settings").performClick()
        compose.onNodeWithText("Reduced motion").assertIsDisplayed()
        compose.onNodeWithText("Classic orb").performClick()
        compose.runOnIdle { org.junit.Assert.assertEquals("Classic orb", chosen) }
    }

    @Test fun fishCameraIsVisibleButDisabled() {
        compose.setContent { OmniLiveTheme { LiveScreen(LiveUiState(active = true, callState = CallState.LISTENING), {}, {}, {}, {}, {}) } }
        compose.onNodeWithContentDescription("Camera").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText("Camera is disabled for this audio-only Fish model").assertIsDisplayed()
    }

    @Test fun audioWaveformCanInterruptWithoutEndingTheCall() {
        var interrupted = false
        compose.setContent { OmniLiveTheme { LiveScreen(LiveUiState(active = true, callState = CallState.SPEAKING, activeResponseId = "resp_test", currentCaption = "A response"), {}, {}, {}, {}, {}, onStopSpeaking = { interrupted = true }) } }
        compose.onNodeWithContentDescription("Stop assistant audio").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        compose.runOnIdle { org.junit.Assert.assertTrue(interrupted) }
    }

    @Test fun textComposerOffersInputWithoutAnActiveCall() {
        compose.setContent { OmniLiveTheme { LiveScreen(LiveUiState(textInput = "Hello"), {}, {}, {}, {}, {}) } }
        compose.onNodeWithText("Hello").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Send text message").assertIsEnabled()
    }

    @Test fun textSessionDoesNotOfferAnActiveMuteControl() {
        compose.setContent { OmniLiveTheme { LiveScreen(LiveUiState(active = true, callState = CallState.LISTENING), {}, {}, {}, {}, {}) } }
        compose.onNodeWithText("Text session • no microphone").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Text only").assertIsDisplayed().assertIsNotEnabled()
    }

    @Test fun conversationHeaderKeepsClearActionVisible() {
        compose.setContent { OmniLiveTheme { ConversationScreen(LiveUiState(), {}) } }
        compose.onNodeWithText("Conversation").assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear conversation").assertIsDisplayed()
    }
}
