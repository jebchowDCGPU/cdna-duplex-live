package com.example.omnilive

import android.app.Application
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.example.omnilive.model.CallState
import com.example.omnilive.model.ConversationLanguage
import com.example.omnilive.settings.SettingsStore
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in LAN probes. Use only fixture audio and the calculator. Never open the mic or save settings. */
class LiveCompanionTest {
    private fun session(language: ConversationLanguage = ConversationLanguage.AUTO, test: LiveViewModel.() -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("liveProbe") == "1")
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val settings = SettingsStore(app).load().copy(enabledTools = setOf("calculator"), language = language,
            voice = "Vivian", referenceAudioUri = "", referenceText = "", reconnect = false)
        val model = LiveViewModel(app, settings)
        try {
            model.startCall(streamMicrophone = false)
            model.waitFor("connection") { model.state.value.callState == CallState.LISTENING }
            model.test()
            assertFalse(model.state.value.microphoneActive)
            assertFalse(model.state.value.transcripts.any { it.text.contains("Omni session context") })
        } finally {
            model.stopCall()
        }
    }

    private fun LiveViewModel.waitFor(what: String, test: () -> Boolean) {
        val start = SystemClock.elapsedRealtime()
        do {
            if (test()) return
            if (state.value.error != null) break
            Thread.sleep(20)
        } while (SystemClock.elapsedRealtime() - start < 30000)
        val s = state.value
        error("Waiting for $what, ${s.error}, ${s.callState}, ${s.currentCaption.take(200)}, ${s.tools.map { it.status }}, ${s.diagnostics.takeLast(5)}")
    }

    private fun LiveViewModel.say(text: String): String {
        waitFor("composer") { !state.value.sendingText }
        val before = state.value.transcripts.size
        val start = SystemClock.elapsedRealtime()
        updateTextInput(text)
        sendText()
        waitFor("audible reply") { voiceFrame() != null }
        val first = SystemClock.elapsedRealtime() - start
        waitFor("drain") { state.value.activeResponseId == null && voiceFrame() == null && state.value.transcripts.size > before }
        val last = state.value.transcripts.last { it.role == "assistant" }
        Log.i("MisakiProbe", "First playback ${first}ms, total ${SystemClock.elapsedRealtime()-start}ms, ${last.delivery}, ${last.text.take(200)}")
        assertFalse(last.text.contains("[warm]"))
        return last.text
    }

    @Test fun identityAndFollowup() = session {
        val answer = say("Tell me your name and one hobby in one short sentence.")
        assertTrue(answer, answer.contains("Misaki", true))
        val second = say("Which dessert is your favorite?")
        assertTrue(second, second.contains("yuzu", true))
    }

    @Test fun cantonese() = session(ConversationLanguage.CANTONESE) {
        val reply = say("我今日終於考到車牌喇，考咗三次先得呀！")
        assertTrue(reply, reply.any { it in '\u4e00'..'\u9fff' })
    }

    @Test fun spokenCalculatorResult() = session {
        updateTextInput("Use the calculator tool for 137 times 83. Tell me the final answer in digits.")
        sendText()
        waitFor("local result") { state.value.tools.any { it.name == "calculator" && it.status == "done" && it.detail.contains("11371") } }
        waitFor("result readback") {
            val id = voiceFrame()?.responseId
            id != null && state.value.transcripts.any { it.role == "assistant" && it.responseId == id && it.text.replace(",", "").contains("11371") }
        }
        Log.i("MisakiProbe", "Calculator readback: ${state.value.currentCaption}")
    }

    @Test fun interruptAndResume() = session {
        updateTextInput("Please count slowly from one to twenty.")
        sendText()
        waitFor("audible reply") { voiceFrame() != null }
        val start = SystemClock.elapsedRealtime()
        stopSpeaking()
        waitFor("stop") { voiceFrame() == null && state.value.callState == CallState.LISTENING }
        Log.i("MisakiProbe", "Local stop ${SystemClock.elapsedRealtime() - start}ms")
        Thread.sleep(600)
        assertNull(voiceFrame())
        say("Say only the word ready.")
    }

    @Test fun spokenFixture() = session {
        assumeTrue(canRecordAudio)
        replayTestClip("response_required_16k.wav")
        waitFor("voice response") { voiceFrame() != null }
        val m = state.value.latencyMeasurements.first()
        Log.i("MisakiProbe", "Fixture audio ${(m.firstAudioAtNs - m.speechEndNs)/1000000}ms. ${state.value.currentCaption}")
        waitFor("drain") { state.value.activeResponseId == null && voiceFrame() == null }
        Log.i("MisakiProbe", "Fixture reply: ${state.value.currentCaption}, ${state.value.transcripts.lastOrNull()?.delivery}")
    }
}
