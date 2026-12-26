package com.example.omnilive.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WebFetcherTest {
    @Test fun normalizesPublicUrlsAndRejectsLocalTargets() {
        assertEquals("https", WebFetcher.requireSafeWebUrl("example.com").scheme)
        assertTrue(WebFetcher.requireSafeWebUrl("https://example.com/docs").isHttps)
        listOf(
            "file:///etc/passwd", "http://localhost", "http://foo.local",
            "http://127.0.0.1", "http://192.168.12.10", "http://10.0.0.2",
            "https://user:secret@example.com", "https://intranet",
        ).forEach { assertThrows(it, IllegalArgumentException::class.java) { WebFetcher.requireSafeWebUrl(it) } }
    }

    @Test fun extractsReadableHtmlWithoutExecutableOrNavigationContent() {
        val parsed = ReadableWebContent.extract(
            """<html><head><title>Example headline</title><style>hidden</style></head><body><nav>navigation</nav><main><h1>Current news</h1><p>Useful text.</p><script>alert(1)</script></main></body></html>""",
            "text/html", "https://example.com/page",
        )
        assertEquals("Example headline", parsed.title)
        assertTrue(parsed.text.contains("Current news"))
        assertTrue(parsed.text.contains("Useful text."))
        assertFalse(parsed.text.contains("alert"))
        assertFalse(parsed.text.contains("navigation"))
        assertFalse(parsed.truncated)
    }

    @Test fun capsExtractedModelText() {
        val parsed = ReadableWebContent.extract("x".repeat(ReadableWebContent.MAX_TEXT_CHARS + 100), "text/plain", "https://example.com/a.txt")
        assertEquals(ReadableWebContent.MAX_TEXT_CHARS, parsed.text.length)
        assertTrue(parsed.truncated)
    }

    @Test fun boundedStreamAcceptsShortPagesAndDetectsOversize() {
        assertEquals("Example Domain", String(WebFetcher.readAtMost("Example Domain".byteInputStream(), 1024)))
        val oversized = WebFetcher.readAtMost("short".byteInputStream(), 4)
        assertEquals(4, oversized.size)
        assertEquals("shor", String(oversized))
    }
}
