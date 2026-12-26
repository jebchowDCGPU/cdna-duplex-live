package com.example.omnilive.tools

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.util.concurrent.TimeUnit

data class WebSearchResult(val title: String, val url: String, val snippet: String)

/** Bounded, keyless search with direct destination URLs and no JavaScript execution. */
class WebSearcher {
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .callTimeout(16, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun search(input: String, count: Int = 5): JsonObject = withContext(Dispatchers.IO) {
        val query = input.trim()
        require(query.length in 2..240) { "Search query must contain 2 to 240 characters" }
        val limit = count.coerceIn(1, MAX_RESULTS)
        val provider = try {
            val results = fetch("https://www.bing.com/search?q=${query.urlParameter()}&format=rss") { xml ->
                parseBing(xml, limit)
            }
            if (results.isNotEmpty() && !looksLikeDictionaryNoise(query, results)) {
                return@withContext result(query, "bing_rss", results.take(limit), null)
            }
            val refined = refineFillerQuery(query)
            if (refined != null) {
                val retryResults = fetch("https://www.bing.com/search?q=${refined.urlParameter()}&format=rss") { xml ->
                    parseBing(xml, limit)
                }
                if (retryResults.isNotEmpty() && !looksLikeDictionaryNoise(refined, retryResults)) {
                    return@withContext result(query, "bing_rss", retryResults.take(limit), null)
                }
            }
            val fallback = fetch("https://html.duckduckgo.com/html/?q=${query.urlParameter()}") { html ->
                parseDuckDuckGo(html, limit)
            }
            if (fallback.isNotEmpty()) {
                return@withContext result(query, "duckduckgo_html", fallback.take(limit), null)
            }
            result(query, "bing_rss", results.take(limit), null)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            buildJsonObject {
                put("ok", false)
                put("query", query)
                put("error", "Web search is unavailable: ${error.message ?: "try again later"}")
                put("summary", "Could not search for $query. Ask for a URL to use web_fetch instead, or try a different query.")
            }
        }
        provider
    }

    private suspend fun fetch(url: String, parse: (String) -> List<WebSearchResult>): List<WebSearchResult> {
        val request = Request.Builder().url(url).get()
            .header("User-Agent", "OmniLive-Android/1.2 (+web_search)")
            .header("Accept", "application/rss+xml, text/html;q=0.9")
            .build()
        val call = http.newCall(request)
        val cancellationHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { call.cancel() }
        call.execute().use { response ->
            require(response.isSuccessful) { "Search provider returned HTTP ${response.code}" }
            val body = response.body ?: return emptyList()
            require(body.contentLength() <= MAX_SEARCH_BYTES) { "Search provider response is too large" }
            return parse(WebFetcher.readAtMost(body.byteStream(), MAX_SEARCH_BYTES).toString(Charsets.UTF_8))
        }
    }

    private fun result(query: String, provider: String, results: List<WebSearchResult>, warning: String?): JsonObject = buildJsonObject {
        put("ok", results.isNotEmpty())
        put("provider", provider)
        put("query", query)
        put("count", results.size)
        put("results", buildJsonArray {
            results.forEach { result ->
                add(buildJsonObject {
                    put("title", result.title)
                    put("url", result.url)
                    put("snippet", result.snippet)
                })
            }
        })
        warning?.let { put("warning", it) }
        put("summary", if (results.isEmpty()) {
            "No usable results for $query. Try a different query, or provide a URL to use web_fetch."
        } else {
            "Search results for $query: " + results.mapIndexed { index, result ->
                "${index + 1}. ${result.title} — ${result.url} — ${result.snippet}"
            }.joinToString("\n")
        })
    }

    internal fun parseBing(xml: String, limit: Int): List<WebSearchResult> {
        val results = mutableListOf<WebSearchResult>()
        val urls = mutableSetOf<String>()
        Jsoup.parse(xml, "", Parser.xmlParser()).select("channel > item").forEach { item ->
            val title = item.selectFirst("title")?.text().orEmpty().clean(240)
            val url = item.selectFirst("link")?.text().orEmpty()
            val snippet = item.selectFirst("description")?.text().orEmpty().clean(500)
            val safe = safeDirectUrl(url) ?: return@forEach
            if (title.isNotBlank() && urls.add(safe)) {
                results += WebSearchResult(title, safe, snippet)
                if (results.size >= limit) return results
            }
        }
        return results
    }

    internal fun parseDuckDuckGo(html: String, limit: Int): List<WebSearchResult> {
        val results = mutableListOf<WebSearchResult>()
        val urls = mutableSetOf<String>()
        Jsoup.parse(html).select("a.result__a").forEach { anchor ->
            val raw = anchor.attr("href")
            val link = runCatching {
                val absolute = if (raw.startsWith("//")) "https:$raw" else raw
                val url = absolute.toHttpUrl()
                url.queryParameter("uddg") ?: absolute
            }.getOrNull()
            val safe = link?.let { safeDirectUrl(it) } ?: return@forEach
            val title = anchor.text().clean(240)
            val snippet = anchor.closest(".result")?.selectFirst(".result__snippet")?.text().orEmpty().clean(500)
            if (title.isNotBlank() && urls.add(safe)) {
                results += WebSearchResult(title, safe, snippet)
                if (results.size >= limit) return results
            }
        }
        return results
    }

    private fun safeDirectUrl(raw: String): String? = runCatching {
        val base = WebFetcher.requireSafeWebUrl(raw)
        var destination = base.toString()
        if (base.host.endsWith("duckduckgo.com") && base.encodedPath == "/l/") {
            destination = base.queryParameter("uddg") ?: return null
        } else if (base.host.endsWith("bing.com") && base.encodedPath == "/ck/a") {
            val encoded = base.queryParameter("u") ?: return null
            require(encoded.startsWith("a1")) { "Unsupported Bing redirect" }
            destination = String(java.util.Base64.getUrlDecoder().decode(encoded.removePrefix("a1")), Charsets.UTF_8)
        }
        WebFetcher.requireSafeWebUrl(destination).toString()
    }.getOrNull()

    private fun looksLikeDictionaryNoise(query: String, results: List<WebSearchResult>): Boolean {
        val qLower = query.lowercase()
        if (listOf("define", "definition", "meaning", "dictionary").any { it in qLower }) return false
        val tokens = qLower.split(Regex("[^a-z0-9]+")).filter { it.length >= 2 }
        if (tokens.size < 2) return false
        val dictHits = results.count { r ->
            val t = r.title.lowercase()
            val u = r.url.lowercase()
            "definition" in t || "meaning" in t || "merriam-webster.com" in u || "dictionary.cambridge.org" in u
        }
        return dictHits >= 2
    }

    private fun refineFillerQuery(query: String): String? {
        val cleaned = query.replace(Regex("""\b(official|latest|current|best)\b""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        return cleaned.takeIf { it.length >= 2 && !it.equals(query, ignoreCase = true) }
    }

    companion object {
        const val MAX_RESULTS = 8
        const val MAX_SEARCH_BYTES = 256 * 1024L
        private fun String.urlParameter() = java.net.URLEncoder.encode(this, "UTF-8")
        private fun String.clean(limit: Int) = replace(Regex("\\s+"), " ").trim().take(limit)
    }
}
