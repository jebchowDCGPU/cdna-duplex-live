package com.example.omnilive.avatar

/** Decode S2-Pro delivery cues after accumulating deltas. Keep ordinary bracketed content. */
internal object SpeechCues {
    data class Caption(val text: String, val expression: Expression?)
    private val tones = mapOf(
        "calm" to Expression.CALM, "neutral" to Expression.CALM,
        "warm" to Expression.WARM, "gentle" to Expression.WARM, "soft" to Expression.WARM,
        "excited" to Expression.DELIGHTED, "happy" to Expression.DELIGHTED,
        "amused" to Expression.AMUSED, "laughing" to Expression.AMUSED, "laugh" to Expression.AMUSED,
        "curious" to Expression.CURIOUS, "surprised" to Expression.SURPRISED,
        "concerned" to Expression.CONCERNED, "sad" to Expression.CONCERNED,
        "apologetic" to Expression.APOLOGETIC
    )
    private val tag = Regex("""\[([a-zA-Z ,;/]{1,64})][ \t]*""")
    private val separators = Regex("[,;/]")

    fun parse(raw: String, streaming: Boolean): Caption {
        var mood: Expression? = null
        val clean = tag.replace(raw) { match ->
            val words = match.groupValues[1].lowercase().split(separators).map { it.trim() }
            if (words.all { it in tones }) {
                mood = mood ?: tones[words.last()]
                ""
            } else match.value
        }
        val start = clean.lastIndexOf('[')
        if (streaming && start >= 0 && clean.length - start <= 65 && clean.indexOf(']', start) == -1) {
            val partial = clean.substring(start + 1).lowercase().split(separators).last().trim()
            if (tones.keys.any { it.startsWith(partial) }) return Caption(clean.take(start).trimStart(), mood)
        }
        return Caption(clean.trimStart(), mood)
    }
}
