package com.example.omnilive.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSearcherTest {
    private val searcher = WebSearcher()

    @Test fun parsesRankedBingResultsWithoutLosingQueryText() {
        val results = searcher.parseBing("""
            <rss><channel>
              <item><title>AI overview</title><link>https://example.com/ai?a=1&amp;b=2</link><description>Useful overview</description></item>
              <item><title>AI overview duplicate</title><link>https://example.com/ai?a=1&amp;b=2</link><description>Duplicate</description></item>
            </channel></rss>
        """.trimIndent(), limit = 5)
        assertEquals(1, results.size)
        assertEquals("AI overview", results.single().title)
        assertEquals("https://example.com/ai?a=1&b=2", results.single().url)
        assertEquals("Useful overview", results.single().snippet)
    }

    @Test fun unwrapsDuckDuckGoRedirectAndRejectsPrivateTargets() {
        val html = """
            <div class="result"><a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.com%2Fdoc%3Fa%3D1%26b%3D2">Example document</a><span class="result__snippet">A good source</span></div>
            <div class="result"><a class="result__a" href="//duckduckgo.com/l/?uddg=http%3A%2F%2F192.168.1.10%2Fprivate">Private source</a></div>
        """.trimIndent()
        val results = searcher.parseDuckDuckGo(html, limit = 5)
        assertEquals(1, results.size)
        assertEquals("https://example.com/doc?a=1&b=2", results.single().url)
        assertEquals("A good source", results.single().snippet)
        assertFalse(results.single().url.contains("duckduckgo.com"))
    }

    @Test fun unwrapsBingClickRedirectToDirectPublicUrl() {
        val destination = "https://example.com/path?value=1"
        val encoded = "a1" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(destination.toByteArray())
        val result = searcher.parseBing("<rss><channel><item><title>Direct source</title><link>https://www.bing.com/ck/a?u=$encoded</link><description>Text</description></item></channel></rss>", 1)
        assertEquals(destination, result.single().url)
        assertTrue(result.single().url.startsWith("https://example.com/"))
    }
}
