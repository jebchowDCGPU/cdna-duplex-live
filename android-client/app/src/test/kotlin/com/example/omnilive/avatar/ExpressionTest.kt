package com.example.omnilive.avatar

import com.example.omnilive.model.CallState
import com.example.omnilive.model.LiveUiState
import com.example.omnilive.model.TranscriptEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class ExpressionTest {
    @Test fun negativeCuesOverrideCelebration() {
        for (s in listOf("It worked but failed again!", "Not happy", "唔開心", "失败了")) {
            assertEquals(Expression.CONCERNED, ExpressionPolicy.classify(s))
        }
        assertEquals(Expression.DELIGHTED, ExpressionPolicy.classify("搞掂咗！"))
        assertEquals(Expression.CURIOUS, ExpressionPolicy.classify("為什麼？"))
        assertEquals(Expression.CALM, ExpressionPolicy.classify("<function=happy>"))
    }

    @Test fun matchAudibleTurnEvenWhenNextTurnHasStarted() {
        val state = LiveUiState(active = true, callState = CallState.LISTENING,
            currentCaption = "Actual tool output: amazing",
            transcripts = listOf(TranscriptEntry("1", "assistant", "Haha!", responseId = "one"),
                TranscriptEntry("2", "assistant", "Sorry.", responseId = "two")))
        assertEquals(Expression.CALM, ExpressionPolicy.forTurn(state, null))
        assertEquals(Expression.AMUSED, ExpressionPolicy.forTurn(state.copy(activeResponseId = "two"), "one"))
        assertEquals(Expression.APOLOGETIC, ExpressionPolicy.forTurn(state, "two"))
        assertEquals(Expression.CALM, ExpressionPolicy.forTurn(state.copy(callState = CallState.RECONNECTING), "two"))
    }
}
