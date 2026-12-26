package com.example.omnilive.avatar

import com.example.omnilive.model.AppSettings
import com.example.omnilive.model.MisakiProfile
import com.example.omnilive.model.ConversationLanguage
import org.junit.Assert.*
import org.junit.Test

class SpeechCuesTest {
    @Test fun hideFragmentedPerformanceCuesOnly() {
        val tag = "[excited]"
        for (size in 1..tag.length) assertEquals("", SpeechCues.parse(tag.take(size), true).text)
        val result = SpeechCues.parse("[excited] 恭喜晒！", false)
        assertEquals(Expression.DELIGHTED, result.expression)
        assertEquals("恭喜晒！", result.text)
        assertEquals("See [1] and [Appendix A]", SpeechCues.parse("See [1] and [Appendix A]", false).text)
        assertEquals("[warm", SpeechCues.parse("[warm", false).text)
        assertEquals("Hi", SpeechCues.parse("[soft, calm] Hi", false).text)
    }

    @Test fun languageDoesNotReplaceChosenOrInlineVoice() {
        val yue = AppSettings(language = ConversationLanguage.CANTONESE)
        assertEquals("my_yue_demo", MisakiProfile.voice(yue))
        assertEquals("Vivian", MisakiProfile.voice(yue.copy(referenceAudioUri = "content://audio")))
        assertEquals("chosen", MisakiProfile.voice(yue.copy(voice = "chosen")))
        assertEquals("Vivian", MisakiProfile.voice(AppSettings()))
        assertEquals("Custom style", MisakiProfile.restoreStyle("Custom style"))
        assertTrue(MisakiProfile.instructions(yue).contains("[excited]"))
        assertFalse(MisakiProfile.instructions(yue.copy(expressiveVoice = false)).contains("[excited]"))
    }
}
