package com.example.omnilive.tools

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Opt-in real public-network verification of the keyless search provider. */
class WebSearcherTest {
    @Test
    fun returnsRealRankedResultsWithDirectPublicUrls() {
        assumeTrue("Set liveProbe=1 for the public-network provider check", InstrumentationRegistry.getArguments().getString("liveProbe") == "1")
        val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val text = runBlocking {
            PhoneTools(context).execute("web_search", buildJsonObject {
                put("query", "OpenAI official site")
                put("max_results", 4)
            }, manual = true)
        }
        val response = Json.parseToJsonElement(text).jsonObject
        assertEquals("Search returned an error: $response", true, response["ok"]?.jsonPrimitive?.boolean)
        val results = response["results"]?.jsonArray.orEmpty()
        assertTrue("No results: $response", results.isNotEmpty())
        assertTrue("Missing provider: $response", response["provider"].toString().isNotBlank())
        assertTrue("Missing direct result links: $response", results.any { item ->
            val url = item.jsonObject["url"] as? JsonPrimitive
            url?.content?.startsWith("https://openai.com") == true
        })
        assertTrue("No snippets: $response", results.any { item ->
            (item.jsonObject["snippet"] as? JsonPrimitive)?.content?.isNotBlank() == true
        })
    }
}
