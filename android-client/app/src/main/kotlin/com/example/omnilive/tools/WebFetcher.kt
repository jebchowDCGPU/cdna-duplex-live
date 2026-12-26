package com.example.omnilive.tools

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import java.net.InetAddress
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

data class ReadableContent(val title: String, val text: String, val truncated: Boolean)

/** Converts a bounded HTML/text document into model-friendly plain text without running scripts. */
object ReadableWebContent {
    const val MAX_TEXT_CHARS = 3_000

    fun extract(content: String, contentType: String, finalUrl: String): ReadableContent {
        if (contentType.contains("html", ignoreCase = true)) {
            val document = Jsoup.parse(content, finalUrl)
            document.select("script, style, noscript, svg, iframe, form, button, nav").remove()
            val title = document.title().ifBlank { finalUrl.toHttpUrl().host }
            val root = document.selectFirst("main, article") ?: document.body() ?: document
            return bounded(title, root.text())
        }
        val title = finalUrl.toHttpUrl().pathSegments.lastOrNull { it.isNotBlank() } ?: finalUrl.toHttpUrl().host
        return bounded(title, content)
    }

    private fun bounded(title: String, text: String): ReadableContent {
        val compact = text.replace(Regex("[\\t\\x0B\\f\\r ]+"), " ")
            .replace(Regex(" *\\n+ *"), "\n")
            .trim()
        val truncated = compact.length > MAX_TEXT_CHARS
        return ReadableContent(title.take(300), if (truncated) compact.take(MAX_TEXT_CHARS) else compact, truncated)
    }
}

class WebFetcher {
    suspend fun fetch(input: String): JsonObject = withContext(Dispatchers.IO) {
        val pinnedHosts = mutableMapOf<String, List<InetAddress>>()
        val client = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> = pinnedHosts[hostname] ?: throw UnknownHostException("Unverified redirect host")
            })
            .build()
        var current = requireSafeWebUrl(input)
        try {
            repeat(MAX_REDIRECTS + 1) { redirect ->
                pinnedHosts[current.host] = resolvePublicAddresses(current)
                val request = Request.Builder().url(current).get()
                    .header("User-Agent", "OmniLive-Android/1.1 (+on-device web_fetch)")
                    .header("Accept", "text/html, application/xhtml+xml, application/json, text/plain;q=0.9, */*;q=0.1")
                    .build()
                client.newCall(request).execute().use { response ->
                    if (response.code in 300..399) {
                        require(redirect < MAX_REDIRECTS) { "Too many redirects" }
                        val location = response.header("Location") ?: error("Redirect has no Location header")
                        current = requireSafeWebUrl(current.resolve(location)?.toString() ?: error("Invalid redirect URL"))
                        return@use
                    }
                    require(response.isSuccessful) { "Web fetch returned HTTP ${response.code}" }
                    val body = response.body ?: error("Server returned an empty response body")
                    val declaredLength = body.contentLength()
                    val contentType = body.contentType()?.toString()?.substringBefore(';')?.lowercase() ?: "text/plain"
                    val downloaded = readAtMost(body.byteStream(), MAX_BODY_BYTES + 1)
                    val downloadTruncated = declaredLength > MAX_BODY_BYTES || downloaded.size > MAX_BODY_BYTES
                    // HTML parsers tolerate a bounded prefix of a large article.
                    // Do not turn an incomplete JSON/XML document into a false success.
                    require(!downloadTruncated || contentType.contains("html", ignoreCase = true)) { "Response is larger than 512 KiB" }
                    val bytes = if (downloaded.size > MAX_BODY_BYTES) downloaded.copyOf(MAX_BODY_BYTES.toInt()) else downloaded
                    require(contentType.startsWith("text/") || contentType.contains("html") || contentType.contains("json") || contentType == "application/xml") {
                        "Unsupported content type $contentType; use a public HTML, text, JSON, or XML URL"
                    }
                    val charset = body.contentType()?.charset(StandardCharsets.UTF_8) ?: StandardCharsets.UTF_8
                    val readable = ReadableWebContent.extract(String(bytes, charset), contentType, current.toString())
                    val preview = readable.text.take(420) + if (readable.text.length > 420) "…" else ""
                    return@withContext buildJsonObject {
                        put("ok", true)
                        put("summary", "Fetched ${readable.title}${if (downloadTruncated) " (download truncated)" else ""}: $preview")
                        put("title", readable.title)
                        put("url", current.toString())
                        put("content_type", contentType)
                        put("text", readable.text)
                        put("characters", readable.text.length)
                        put("truncated", readable.truncated || downloadTruncated)
                        put("download_truncated", downloadTruncated)
                    }
                }
            }
            error("Too many redirects")
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            android.util.Log.w("OmniWebFetch", "Public web fetch failed", error)
            val rawMessage = error.message ?: error::class.simpleName ?: "Web fetch failed"
            val message = if (error is java.io.EOFException || rawMessage == "EOFException") "Connection ended before the response completed. Check the phone's network and try again" else rawMessage
            buildJsonObject { put("ok", false); put("error", message); put("summary", "web_fetch failed: $message") }
        }
    }

    companion object {
        private const val MAX_BODY_BYTES = 512 * 1024L
        private const val MAX_REDIRECTS = 3

        /** Reads up to limit bytes without requiring EOF to occur exactly at the limit. */
        internal fun readAtMost(input: java.io.InputStream, limit: Long): ByteArray {
            require(limit >= 0)
            val output = java.io.ByteArrayOutputStream(minOf(limit.toInt(), 16_384))
            val buffer = ByteArray(16_384)
            input.use { stream ->
                while (output.size() < limit) {
                    val count = stream.read(buffer, 0, minOf(buffer.size.toLong(), limit - output.size()).toInt())
                    if (count == -1) break
                    if (count > 0) output.write(buffer, 0, count)
                }
            }
            return output.toByteArray()
        }

        /** Pure schema/host allowlist checks; DNS is separately pinned to public addresses during fetch. */
        fun requireSafeWebUrl(input: String): HttpUrl {
            var raw = input.trim()
            require(raw.isNotEmpty()) { "URL is required" }
            require(raw.length <= 2048) { "URL is too long" }
            if (!raw.contains("://")) raw = "https://$raw"
            val url = runCatching { raw.toHttpUrl() }.getOrElse { throw IllegalArgumentException("Invalid HTTP/HTTPS URL") }
            require(url.scheme == "http" || url.scheme == "https") { "Only HTTP and HTTPS URLs are allowed" }
            require(url.username.isEmpty() && url.password.isEmpty()) { "URLs containing credentials are not allowed" }
            val host = url.host.lowercase()
            require(host.contains('.')) { "Use a fully qualified public hostname" }
            require(host != "localhost" && !host.endsWith(".localhost") && !host.endsWith(".local") && !host.endsWith(".internal")) {
                "Local-network targets are not allowed"
            }
            if (host.matches(Regex("^[0-9.]+$")) || host.contains(':')) {
                val address = runCatching { InetAddress.getByName(host) }.getOrElse { throw IllegalArgumentException("Invalid IP address") }
                requirePublicAddress(address)
            }
            return url
        }

        private fun resolvePublicAddresses(url: HttpUrl): List<InetAddress> {
            val addresses = runCatching { InetAddress.getAllByName(url.host) }.getOrElse {
                throw UnknownHostException("Could not resolve ${url.host}")
            }
            require(addresses.isNotEmpty()) { "Host did not resolve" }
            addresses.forEach(::requirePublicAddress)
            return addresses.asList()
        }

        private fun requirePublicAddress(address: InetAddress) {
            val bytes = address.address
            val ipv4Reserved = bytes.size == 4 && (
                (bytes[0].toInt() and 0xff) in listOf(0, 10, 127) ||
                    (bytes[0].toInt() and 0xff) == 100 && (bytes[1].toInt() and 0xff) in 64..127 ||
                    (bytes[0].toInt() and 0xff) == 169 && (bytes[1].toInt() and 0xff) == 254 ||
                    (bytes[0].toInt() and 0xff) == 172 && (bytes[1].toInt() and 0xff) in 16..31 ||
                    (bytes[0].toInt() and 0xff) == 192 && (bytes[1].toInt() and 0xff) == 168 ||
                    (bytes[0].toInt() and 0xff) == 198 && (bytes[1].toInt() and 0xff) in 18..19
                )
            val ipv6Local = bytes.size == 16 && ((bytes[0].toInt() and 0xfe) == 0xfc || (bytes[0].toInt() and 0xff) == 0xfe && (bytes[1].toInt() and 0xc0) == 0x80)
            require(!address.isAnyLocalAddress && !address.isLoopbackAddress && !address.isLinkLocalAddress &&
                !address.isSiteLocalAddress && !address.isMulticastAddress && !ipv4Reserved && !ipv6Local) {
                "Local, private, or reserved network targets are not allowed"
            }
        }
    }
}
