package com.example.omnilive.avatar

import com.example.omnilive.model.CallState
import com.example.omnilive.model.LiveUiState

enum class Expression(val smile: Float, val lift: Float, val tilt: Float) {
    CALM(.08f, 0f, 0f),
    WARM(.72f, .25f, -2f),
    DELIGHTED(1f, .55f, 3f),
    AMUSED(.95f, .15f, -4.5f),
    CURIOUS(.2f, .6f, 5f),
    SURPRISED(.03f, 1f, -2.5f),
    CONCERNED(-.46f, -.7f, -3.5f),
    APOLOGETIC(-.2f, -.95f, 2f)
}

internal object ExpressionPolicy {
    private val concern = Regex("""\b(not (so |very )?(good|great|happy|working|okay)|sad|failed|failure|broke[n]?|worried|upset|frustrating|terrible|hurt|lost|unhappy|struggling|difficult)\b|唔開心|唔得|難過|难过|失敗|失败|壞咗|不好|不开心|不開心|擔心|担心|辛苦""")
    private val apology = Regex("""\b(sorry|apologi[zs]e|my mistake)\b|對不起|对不起|抱歉|唔好意思""")
    private val joy = Regex("""\b(congrat[\w]*|amazing|fantastic|awesome|great news|we did it|it worked|wonderful|hooray)\b|太好了|好開心|搞掂咗|成功了|恭喜|太棒|🎉""")
    private val laughter = Regex("""\b(ha(ha)+|lol|hilarious|funny)\b|哈哈|好笑|😂|🤣""")
    private val surprise = Regex("""\b(wow|whoa|really|incredible|unexpected)\b|竟然|嘩|哇|居然|😮""")
    private val warm = Regex("""\b(hello|hey|hi|thanks?|thank you|happy|glad|welcome|lovely|nice|good morning)\b|多謝|谢谢|謝謝|你好|早晨|開心|开心|😊""")
    private val question = Regex("""[?？]|\b(why|how|what|which|where|when|curious)\b|點解|咩|為什麼|为什么|嗎|吗""")

    fun classify(text: String): Expression {
        val line = text.takeLast(240).lowercase()
        return when {
            "<function" in line || "tool_calls" in line -> Expression.CALM
            concern.containsMatchIn(line) -> Expression.CONCERNED
            apology.containsMatchIn(line) -> Expression.APOLOGETIC
            laughter.containsMatchIn(line) -> Expression.AMUSED
            joy.containsMatchIn(line) -> Expression.DELIGHTED
            surprise.containsMatchIn(line) -> Expression.SURPRISED
            question.containsMatchIn(line) -> Expression.CURIOUS
            warm.containsMatchIn(line) -> Expression.WARM
            else -> Expression.CALM
        }
    }

    fun forTurn(state: LiveUiState, audibleId: String?): Expression {
        if (!state.active) return Expression.WARM
        if (state.callState in listOf(CallState.RECONNECTING, CallState.CONNECTING, CallState.ERROR)) return Expression.CALM
        val id = audibleId ?: state.activeResponseId
        val line = if (id != null) {
            state.transcripts.lastOrNull { it.role == "assistant" && it.responseId == id }
        } else null
        val user = state.transcripts.lastOrNull()?.takeIf { it.role == "user" }
        return when {
            line != null -> line.delivery ?: classify(line.text)
            user != null -> classify(user.text)
            else -> Expression.CALM
        }
    }
}
