package com.localside.ai.search

import com.localside.ai.mcp.BuiltInDeviceMcpTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FtcSearchEngineTest {

    @Test
    fun `HtmlBlockExtractor picks query-focused mid-page section via BM25+ instead of generic intro`() {
        val html = """
            <html><body>
            <nav><a href="/">Home</a><a href="/about">About</a></nav>
            <article>
              <h1>Complete Guide to Visiting Kyoto</h1>
              <p>Welcome to our travel blog! We love sharing stories, packing checklists, airport transfer tips, and hotel discounts for international travelers planning their vacation.</p>
              <p>Before booking flights, make sure your passport is valid for six months and reserve pocket Wi-Fi at Kansai Airport for smooth transit.</p>
              <h2>Getting Around by Train</h2>
              <p>Purchase an ICOCA smart card at Kyoto Station to ride local buses and subways conveniently across every ward of the city.</p>
              <h2>Best Ramen and Street Food in Nishiki Market</h2>
              <ul>
                <li><strong>Gogyo Kyoto</strong>: Famous for burnt miso ramen (Kogashi Miso) served in a quiet machiya townhouse near Nishiki Market.</li>
                <li><strong>Nishiki Warai</strong>: Beloved neighborhood spot serving sizzling Kyoto-style okonomiyaki and grilled yuba skewers.</li>
              </ul>
              <table>
                <tr><th>Dish</th><th>Price</th><th>Area</th></tr>
                <tr><td>Kogashi Miso Ramen</td><td>1100 JPY</td><td>Nakagyo Ward</td></tr>
                <tr><td>Matcha Parfait</td><td>950 JPY</td><td>Gion</td></tr>
              </table>
            </article>
            <footer>Copyright 2026 Travel Blog. Privacy Policy.</footer>
            </body></html>
        """.trimIndent()

        val focused = HtmlBlockExtractor.extractFocusedPassages(
            html = html,
            query = "Kyoto burnt miso ramen Nishiki Market food",
            maxChars = 420
        )

        assertTrue("Expected Gogyo Kyoto ramen block, got: $focused", focused.contains("Gogyo Kyoto"))
        assertTrue("Expected section heading label, got: $focused", focused.contains("Nishiki Market"))
        assertTrue("Expected structured table or dish detail, got: $focused", focused.contains("Kogashi Miso"))
        assertFalse("Should not waste budget on generic passport intro, got: $focused", focused.contains("passport is valid"))
    }

    @Test
    fun `HtmlBlockExtractor preserves code blocks for developer queries`() {
        val html = """
            <html><body><main>
              <h1>Kotlin Coroutines Timeout</h1>
              <p>Introductory notes about structured concurrency in modern Kotlin applications.</p>
              <h2>Using withTimeoutOrNull</h2>
              <pre><code>val result = withTimeoutOrNull(3000L) { fetchRemoteData() }</code></pre>
            </main></body></html>
        """.trimIndent()

        val focused = HtmlBlockExtractor.extractFocusedPassages(
            html = html,
            query = "Kotlin withTimeoutOrNull example",
            maxChars = 400
        )

        assertTrue("Expected code block preserved, got: $focused", focused.contains("withTimeoutOrNull(3000L)"))
    }

    @Test
    fun `HtmlBlockExtractor strictly distinguishes JS_SHELL from BLOCKED_OR_CHALLENGE`() {
        val spaShell = """
            <!doctype html><html><head><title>App</title></head><body>
            <div id="root"></div>
            <noscript>You need to enable JavaScript to run this app.</noscript>
            <script src="/bundle.js"></script><script src="/vendor.js"></script>
            </body></html>
        """.trimIndent()

        val cloudflareChallenge = """
            <html><head><title>Just a moment...</title></head><body>
            <div class="cf-browser-verification">Checking your browser before accessing example.com</div>
            <script src="/cdn-cgi/challenge-platform/scripts/jsd/main.js"></script>
            </body></html>
        """.trimIndent()

        val turnstileChallenge = """
            <html><body><div class="cf-turnstile"></div><p>Verify you are human</p></body></html>
        """.trimIndent()

        assertEquals(PageClassification.JS_SHELL, HtmlBlockExtractor.classifyPageResponse(200, spaShell))
        assertEquals(PageClassification.BLOCKED_OR_CHALLENGE, HtmlBlockExtractor.classifyPageResponse(200, cloudflareChallenge))
        assertEquals(PageClassification.BLOCKED_OR_CHALLENGE, HtmlBlockExtractor.classifyPageResponse(200, turnstileChallenge))
        assertEquals(PageClassification.BLOCKED_OR_CHALLENGE, HtmlBlockExtractor.classifyPageResponse(403, "<html><body>Forbidden</body></html>"))
        assertEquals(PageClassification.BLOCKED_OR_CHALLENGE, HtmlBlockExtractor.classifyPageResponse(429, "<html><body>Rate limited</body></html>"))
    }

    @Test
    fun `WebSearchClient RRF and BM25+ fusion rewards consensus and demotes aggregators and blocked hosts`() {
        val memory = SearchHostMemory()
        memory.recordBlocked("blocked-site.example")

        val ddgResults = listOf(
            WebSource("Top 10 Paris Restaurants", "https://www.zomato.com/paris?utm_source=ddg", "Directory listing on Zomato", "zomato.com"),
            WebSource("Blocked Site Paris", "https://blocked-site.example/paris-food", "Paris bistro guide", "blocked-site.example"),
            WebSource("Best Bistros in Paris Le Marais", "https://eater.com/paris-bistros?utm_medium=social", "Septime, Clamato, and Bouillon Chartier in Paris", "eater.com")
        )
        val bingResults = listOf(
            WebSource("Best Bistros in Paris Le Marais", "https://eater.com/paris-bistros/", "Detailed Paris bistro and neighborhood food guide", "eater.com"),
            WebSource("Paris Hidden Bakeries", "https://davidlebovitz.com/paris-bakeries", "Poilane and Du Pain et des Idees croissants", "davidlebovitz.com")
        )

        val fused = WebSearchClient.fuseAndRankResults(
            resultLists = listOf(ddgResults, bingResults),
            query = "Paris best bistros and food",
            hostMemory = memory,
            limit = 5
        )

        // Consensus editorial source must rank #1 and be deduplicated despite utm_medium & trailing slash
        assertEquals("eater.com", fused.first().domain)
        assertEquals(1, fused.count { it.domain == "eater.com" })
        // Aggregator and blocked host should be pushed below readable editorial guides
        val eaterIdx = fused.indexOfFirst { it.domain == "eater.com" }
        val davidIdx = fused.indexOfFirst { it.domain == "davidlebovitz.com" }
        val zomatoIdx = fused.indexOfFirst { it.domain == "zomato.com" }
        val blockedIdx = fused.indexOfFirst { it.domain == "blocked-site.example" }
        assertTrue(eaterIdx < zomatoIdx && davidIdx < zomatoIdx)
        assertTrue(davidIdx < blockedIdx)
    }

    @Test
    fun `WebSearchClient parses Bing RSS and classifies search intents`() {
        val bingXml = """
            <rss version="2.0"><channel>
              <item>
                <title>Jetpack Compose State Guide</title>
                <link>https://developer.android.com/develop/ui/compose/state</link>
                <description>Learn remember, mutableStateOf, and StateFlow in Jetpack Compose.</description>
              </item>
            </channel></rss>
        """.trimIndent()

        val parsed = WebSearchClient.parseBingRssXml(bingXml, limit = 5)
        assertEquals(1, parsed.size)
        assertEquals("developer.android.com", parsed[0].domain)
        assertTrue(parsed[0].snippet.contains("StateFlow"))

        assertEquals(SearchIntent.NEWS, WebSearchClient.classifyIntent("breaking news from around the world"))
        assertEquals(SearchIntent.TRAVEL_CULTURE, WebSearchClient.classifyIntent("best museums and bistros in Paris"))
        assertEquals(SearchIntent.CODING_TECH, WebSearchClient.classifyIntent("kotlin coroutine StateFlow vs SharedFlow"))
        assertEquals(SearchIntent.GENERAL, WebSearchClient.classifyIntent("how does photosynthesis work"))
    }

    @Test
    fun `SearchHostMemory normalizes URLs, enforces TTL cache, and expires blocked cooldown`() {
        var now = 1_000_000L
        val memory = SearchHostMemory(
            maxCachedPages = 2,
            pageCacheTtlMs = 10_000L,
            blockedCooldownMs = 30_000L,
            clock = { now }
        )

        val blocks = listOf(SectionBlock("History", "Louvre opened as a museum in 1793 in Paris.", false, 0))
        memory.putCachedPage("https://www.example.org/louvre/?utm_source=test#top", blocks)

        // Lookup with different tracking query & without www hits same cache entry
        val cached = memory.getCachedPage("https://example.org/louvre")
        assertNotNull(cached)
        assertEquals(1, cached!!.blocks.size)

        // Expire cache TTL
        now += 15_000L
        assertNull(memory.getCachedPage("https://example.org/louvre"))

        // Host cooldown behavior
        memory.recordBlocked("https://www.paywall.example/article")
        assertTrue(memory.isHostBlocked("paywall.example"))
        now += 31_000L
        assertFalse(memory.isHostBlocked("paywall.example"))
    }

    @Test
    fun `WebViewPageRenderer decodes JSON-escaped HTML strings cleanly`() {
        val raw = "\"<html><body><h1>Hello \\\"World\\\"</h1>\\n<p>Line\\u00202</p></body></html>\""
        val decoded = WebViewPageRenderer.decodeJsString(raw)
        assertEquals("<html><body><h1>Hello \"World\"</h1>\n<p>Line 2</p></body></html>", decoded)
        assertEquals("", WebViewPageRenderer.decodeJsString("null"))
    }

    @Test
    fun `BuiltInDeviceMcpTools exposes web_search and focused fetch_webpage`() {
        val names = BuiltInDeviceMcpTools.definitions.map { it.name }
        assertTrue(names.contains("web_search"))
        assertTrue(names.contains("fetch_webpage"))
        val fetchTool = BuiltInDeviceMcpTools.definitions.first { it.name == "fetch_webpage" }
        assertTrue(fetchTool.inputSchemaJson.contains("\"focus\""))
    }
}
