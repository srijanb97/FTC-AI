package com.localside.ai.search

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

data class WebSource(
    val title: String,
    val url: String,
    val snippet: String,
    val domain: String,
    val publishedAt: String = "",
    val pageExcerpt: String = ""
)

data class WebSearchResult(
    val query: String,
    val sources: List<WebSource>,
    val providerName: String,
    val pagesReadCount: Int = 0
)

object WebSourceSerializer {
    fun toJson(sources: List<WebSource>): String {
        if (sources.isEmpty()) return ""
        val arr = JSONArray()
        sources.forEach { s ->
            arr.put(
                JSONObject().apply {
                    put("title", s.title)
                    put("url", s.url)
                    put("snippet", s.snippet)
                    put("domain", s.domain)
                    if (s.publishedAt.isNotBlank()) put("publishedAt", s.publishedAt)
                }
            )
        }
        return arr.toString()
    }

    fun fromJson(raw: String?): List<WebSource> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        WebSource(
                            title = obj.optString("title"),
                            url = obj.optString("url"),
                            snippet = obj.optString("snippet"),
                            domain = obj.optString("domain"),
                            publishedAt = obj.optString("publishedAt")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}

/**
 * Privacy-respecting, opt-in live web & breaking-news grounding client for local LLMs.
 *
 * Pipeline:
 * 1. Detects real-time news queries and fetches live RSS feeds (BBC World, Al Jazeera, NPR, Google News)
 *    instead of getting stuck on generic news homepage directory links.
 * 2. For general web queries, queries custom SearXNG (if set), DuckDuckGo HTML Lite, or Wikipedia.
 * 3. Fetches and extracts readable article paragraphs in parallel from top source URLs so the
 *    on-device LLM can synthesize actual facts and headlines rather than repeating website names.
 */
class WebSearchClient {
    private val searchClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val pageReaderClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun search(
        query: String,
        customSearxngBaseUrl: String = "",
        maxResults: Int = 5,
        recentUserTurns: List<String> = emptyList(),
        onStatus: ((String) -> Unit)? = null
    ): Result<WebSearchResult> = withContext(Dispatchers.IO) {
        val raw = query.trim()
        if (raw.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Empty search query"))
        }

        val limit = maxResults.coerceIn(3, 8)
        val contextualQuery = rewriteQueryWithHistory(raw, recentUserTurns)
        val newsMode = isNewsQuery(contextualQuery)
        val cleanedQuery = cleanSearchQuery(contextualQuery)

        // 1. Live Real-Time News path (RSS feeds + parallel article extraction)
        if (newsMode) {
            onStatus?.invoke("Fetching live news headlines...")
            val topic = extractNewsTopic(contextualQuery)
            val newsSources = fetchLiveNews(topic = topic, limit = limit)
            if (newsSources.isNotEmpty()) {
                onStatus?.invoke("Reading top news articles...")
                val enriched = enrichSourcesDeeply(newsSources, targetReadablePages = 4)
                val readCount = enriched.count { it.pageExcerpt.isNotBlank() }
                return@withContext Result.success(
                    WebSearchResult(
                        query = contextualQuery,
                        sources = enriched,
                        providerName = if (topic.isBlank()) "Live World News" else "Live News",
                        pagesReadCount = readCount
                    )
                )
            }
        }

        val travelOrCultureMode = isTravelOrCultureQuery(cleanedQuery)

        // 2. Custom SearXNG instance if configured
        val customUrl = customSearxngBaseUrl.trim()
        if (customUrl.startsWith("https://") || customUrl.startsWith("http://")) {
            onStatus?.invoke("Searching SearXNG for \"$cleanedQuery\"...")
            val searx = runCatching { querySearxng(customUrl, cleanedQuery, limit + 5) }.getOrNull()
            if (!searx.isNullOrEmpty()) {
                onStatus?.invoke("Deep-reading top guides & articles...")
                val merged = mergeWithReferenceGuides(
                    primary = prioritizeReadableSources(searx),
                    query = cleanedQuery,
                    enableTravelGuides = travelOrCultureMode,
                    limit = limit
                )
                val enriched = enrichSourcesDeeply(merged, targetReadablePages = 4)
                return@withContext Result.success(
                    WebSearchResult(
                        query = cleanedQuery,
                        sources = enriched.take(limit),
                        providerName = "SearXNG Deep Read",
                        pagesReadCount = enriched.take(limit).count { it.pageExcerpt.isNotBlank() }
                    )
                )
            }
        }

        // 3. Free zero-key DuckDuckGo HTML Lite + Wikivoyage/Wikipedia deep reading
        onStatus?.invoke("Searching web for \"$cleanedQuery\"...")
        val ddgCandidates = runCatching { queryDuckDuckGoHtml(cleanedQuery, limit + 6) }.getOrNull().orEmpty()
        val prioritizedDdg = prioritizeReadableSources(ddgCandidates)

        val combined = if (prioritizedDdg.isNotEmpty() || travelOrCultureMode) {
            onStatus?.invoke(
                if (travelOrCultureMode) {
                    "Deep-reading guides, Wikivoyage & local articles..."
                } else {
                    "Deep-reading top web pages..."
                }
            )
            mergeWithReferenceGuides(
                primary = prioritizedDdg,
                query = cleanedQuery,
                enableTravelGuides = travelOrCultureMode,
                limit = limit + 2
            )
        } else {
            emptyList()
        }

        if (combined.isNotEmpty()) {
            val enriched = enrichSourcesDeeply(combined, targetReadablePages = 4)
            // Keep pages with rich extracted content first so the LLM gets concrete details
            val ordered = enriched
                .sortedByDescending { src ->
                    when {
                        src.pageExcerpt.length >= 250 -> 3
                        src.pageExcerpt.isNotBlank() -> 2
                        !isLowValueAggregatorDomain(src.domain) -> 1
                        else -> 0
                    }
                }
                .take(limit)
            return@withContext Result.success(
                WebSearchResult(
                    query = cleanedQuery,
                    sources = ordered,
                    providerName = if (travelOrCultureMode) "Deep Web + Guides" else "Deep Web",
                    pagesReadCount = ordered.count { it.pageExcerpt.isNotBlank() }
                )
            )
        }

        // 4. Wikipedia Search API fallback + full extract reading
        onStatus?.invoke("Reading Wikipedia articles...")
        val wiki = runCatching { queryWikipediaWithExtracts(cleanedQuery, limit.coerceAtMost(4)) }.getOrNull()
        if (!wiki.isNullOrEmpty()) {
            return@withContext Result.success(
                WebSearchResult(
                    query = cleanedQuery,
                    sources = wiki,
                    providerName = "Wikipedia",
                    pagesReadCount = wiki.count { it.pageExcerpt.isNotBlank() }
                )
            )
        }

        Result.failure(IllegalStateException("Web search unavailable right now (check internet connection)."))
    }

    private suspend fun mergeWithReferenceGuides(
        primary: List<WebSource>,
        query: String,
        enableTravelGuides: Boolean,
        limit: Int
    ): List<WebSource> = coroutineScope {
        if (!enableTravelGuides) return@coroutineScope primary.take(limit + 3)

        val wikivoyageDeferred = async(Dispatchers.IO) {
            runCatching { queryWikivoyageGuide(query) }.getOrNull()
        }
        val wikiDeferred = async(Dispatchers.IO) {
            runCatching { queryWikipediaWithExtracts(query, 2) }.getOrDefault(emptyList())
        }

        val guide = wikivoyageDeferred.await()
        val wikiArticles = wikiDeferred.await()

        val out = mutableListOf<WebSource>()
        val seenUrls = mutableSetOf<String>()
        fun addUnique(src: WebSource) {
            if (seenUrls.add(src.url.lowercase(Locale.US))) {
                out += src
            }
        }

        // Place curated Wikivoyage guide (already extracted cleanly!) right near the top
        if (guide != null) addUnique(guide)
        // Interleave top editorial web articles
        primary.filterNot { isLowValueAggregatorDomain(it.domain) }.take(limit + 2).forEach { addUnique(it) }
        // Add Wikipedia extracts for historical/museum depth
        wikiArticles.forEach { addUnique(it) }
        // Only fall back to aggregator results if we still have very few sources
        if (out.size < 3) {
            primary.take(limit).forEach { addUnique(it) }
        }
        out
    }

    /**
     * Fetches human-curated Wikivoyage guide sections (Eat, Drink, See, Do, Understand) for a
     * destination query with zero bot-blocking and concrete restaurant/museum/neighborhood names.
     */
    private fun queryWikivoyageGuide(query: String): WebSource? {
        val destination = extractLikelyPlace(query) ?: query.split(Regex("\\s+")).take(3).joinToString(" ")
        if (destination.isBlank()) return null

        val encoded = URLEncoder.encode(destination, "UTF-8")
        val searchUrl = "https://en.wikivoyage.org/w/api.php?action=query&list=search&srsearch=$encoded&srlimit=2&format=json"
        val searchReq = Request.Builder().url(searchUrl).header("User-Agent", USER_AGENT).build()
        val pageTitle = searchClient.newCall(searchReq).execute().use { res ->
            if (!res.isSuccessful) return null
            val arr = JSONObject(res.body?.string().orEmpty())
                .optJSONObject("query")
                ?.optJSONArray("search") ?: return null
            if (arr.length() == 0) return null
            arr.getJSONObject(0).optString("title")
        }
        if (pageTitle.isBlank()) return null

        val extractUrl = "https://en.wikivoyage.org/w/api.php?action=query&prop=extracts&explaintext=1&titles=" +
            URLEncoder.encode(pageTitle, "UTF-8") + "&format=json"
        val extractReq = Request.Builder().url(extractUrl).header("User-Agent", USER_AGENT).build()
        val fullExtract = pageReaderClient.newCall(extractReq).execute().use { res ->
            if (!res.isSuccessful) return null
            val pages = JSONObject(res.body?.string().orEmpty())
                .optJSONObject("query")
                ?.optJSONObject("pages") ?: return null
            val firstKey = pages.keys().asSequence().firstOrNull() ?: return null
            pages.optJSONObject(firstKey)?.optString("extract").orEmpty()
        }
        if (fullExtract.isBlank()) return null

        val focusedSection = selectRelevantWikivoyageSections(fullExtract, query, maxChars = MAX_EXCERPT_CHARS + 250)
        if (focusedSection.length < 100) return null

        val pageUrl = "https://en.wikivoyage.org/wiki/${URLEncoder.encode(pageTitle.replace(' ', '_'), "UTF-8")}"
        return WebSource(
            title = "$pageTitle Travel Guide (Wikivoyage)",
            url = pageUrl,
            snippet = "Curated guide for $pageTitle covering local places, food, history, and sights.",
            domain = "en.wikivoyage.org",
            pageExcerpt = focusedSection
        )
    }

    private fun queryWikipediaWithExtracts(query: String, limit: Int): List<WebSource> {
        val hits = queryWikipedia(query, limit)
        if (hits.isEmpty()) return emptyList()

        return hits.map { src ->
            val excerpt = runCatching {
                val url = "https://en.wikipedia.org/w/api.php?action=query&prop=extracts&explaintext=1&exchars=${MAX_EXCERPT_CHARS + 150}&titles=" +
                    URLEncoder.encode(src.title, "UTF-8") + "&format=json"
                val req = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
                pageReaderClient.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) return@use ""
                    val pages = JSONObject(res.body?.string().orEmpty())
                        .optJSONObject("query")
                        ?.optJSONObject("pages") ?: return@use ""
                    val firstKey = pages.keys().asSequence().firstOrNull() ?: return@use ""
                    pages.optJSONObject(firstKey)?.optString("extract").orEmpty()
                        .replace(Regex("\\s+"), " ")
                        .trim()
                        .take(MAX_EXCERPT_CHARS)
                }
            }.getOrDefault("")
            if (excerpt.isNotBlank()) src.copy(pageExcerpt = excerpt) else src
        }
    }

    private suspend fun fetchLiveNews(topic: String, limit: Int): List<WebSource> = coroutineScope {
        val feeds: List<Pair<String, String>> = if (topic.isBlank()) {
            listOf(
                "BBC World" to "https://feeds.bbci.co.uk/news/world/rss.xml",
                "Al Jazeera" to "https://www.aljazeera.com/xml/rss/all.xml",
                "NPR World" to "https://feeds.npr.org/1004/rss.xml",
                "Google News" to "https://news.google.com/rss?hl=en-US&gl=US&ceid=US:en"
            )
        } else {
            val encoded = URLEncoder.encode(topic, "UTF-8")
            listOf(
                "Google News" to "https://news.google.com/rss/search?q=$encoded&hl=en-US&gl=US&ceid=US:en",
                "BBC World" to "https://feeds.bbci.co.uk/news/world/rss.xml"
            )
        }

        val perFeedLists = feeds.map { (sourceLabel, feedUrl) ->
            async(Dispatchers.IO) {
                runCatching {
                    val items = fetchRssFeed(feedUrl, fallbackPublisher = sourceLabel, limit = limit)
                    if (topic.isNotBlank() && sourceLabel == "BBC World") {
                        val tokens = topic.lowercase(Locale.US).split(Regex("\\s+")).filter { it.length >= 3 }
                        items.filter { item ->
                            val hay = "${item.title} ${item.snippet}".lowercase(Locale.US)
                            tokens.any { tok -> hay.contains(tok) }
                        }
                    } else {
                        items
                    }
                }.getOrDefault(emptyList())
            }
        }.awaitAll()

        // Interleave top headlines across outlets so breaking news covers multiple global sources
        val merged = mutableListOf<WebSource>()
        val seenTitles = mutableSetOf<String>()
        var round = 0
        while (merged.size < limit && round < limit) {
            var addedThisRound = false
            for (list in perFeedLists) {
                if (round < list.size) {
                    val item = list[round]
                    val normalizedTitle = item.title.lowercase(Locale.US)
                        .replace(Regex("[^a-z0-9]+"), " ")
                        .trim()
                        .take(50)
                    if (normalizedTitle.isNotEmpty() && seenTitles.add(normalizedTitle)) {
                        merged += item
                        addedThisRound = true
                        if (merged.size >= limit) break
                    }
                }
            }
            if (!addedThisRound) break
            round++
        }
        merged
    }

    private fun fetchRssFeed(feedUrl: String, fallbackPublisher: String, limit: Int): List<WebSource> {
        val req = Request.Builder()
            .url(feedUrl)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/rss+xml, application/xml, text/xml;q=0.9, */*;q=0.8")
            .build()

        searchClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return emptyList()
            val xml = res.body?.string().orEmpty()
            return parseRssXml(xml, fallbackPublisher = fallbackPublisher, limit = limit)
        }
    }

    /**
     * Reads candidate pages in parallel (skipping already-enriched guides and blocked aggregator walls)
     * so we reliably obtain [targetReadablePages] content-rich extracts even when some sites return 403.
     */
    private suspend fun enrichSourcesDeeply(
        sources: List<WebSource>,
        targetReadablePages: Int = 4
    ): List<WebSource> = coroutineScope {
        if (sources.isEmpty()) return@coroutineScope sources

        val alreadyEnrichedCount = sources.count { it.pageExcerpt.length >= 160 }
        val needed = (targetReadablePages - alreadyEnrichedCount).coerceAtLeast(1)

        // Probe up to (needed * 2) candidate pages in parallel so 403/Cloudflare misses still yield rich results
        val candidateIndices = sources.indices
            .filter { idx ->
                val src = sources[idx]
                src.pageExcerpt.isBlank() &&
                    isReadableArticleUrl(src.url) &&
                    !isLowValueAggregatorDomain(src.domain)
            }
            .take((needed * 2).coerceAtMost(8))

        if (candidateIndices.isEmpty()) return@coroutineScope sources

        val fetchedByIndex = candidateIndices.map { idx ->
            async(Dispatchers.IO) {
                val excerpt = runCatching { fetchPageExcerpt(sources[idx].url) }.getOrDefault("")
                idx to excerpt
            }
        }.awaitAll().toMap()

        sources.mapIndexed { idx, src ->
            val excerpt = fetchedByIndex[idx].orEmpty()
            if (excerpt.isNotBlank()) {
                src.copy(pageExcerpt = excerpt)
            } else {
                src
            }
        }
    }

    private fun fetchPageExcerpt(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()

        pageReaderClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return ""
            val contentType = res.header("Content-Type").orEmpty().lowercase(Locale.US)
            if (contentType.isNotBlank() && !contentType.contains("html") && !contentType.contains("text")) {
                return ""
            }
            val body = res.body ?: return ""
            val rawHtml = readBoundedUtf8(body.byteStream(), maxBytes = MAX_PAGE_BYTES)
            return extractReadableText(rawHtml, maxChars = MAX_EXCERPT_CHARS)
        }
    }

    private fun readBoundedUtf8(stream: java.io.InputStream, maxBytes: Int): String {
        val buffer = ByteArray(8192)
        val out = java.io.ByteArrayOutputStream()
        var total = 0
        stream.use { input ->
            while (total < maxBytes) {
                val read = input.read(buffer, 0, minOf(buffer.size, maxBytes - total))
                if (read <= 0) break
                out.write(buffer, 0, read)
                total += read
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun querySearxng(baseUrl: String, query: String, limit: Int): List<WebSource> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val normalizedBase = baseUrl.trimEnd('/')
        val url = if (normalizedBase.contains("search")) {
            val sep = if (normalizedBase.contains("?")) "&" else "?"
            "${normalizedBase}${sep}q=$encoded&format=json"
        } else {
            "$normalizedBase/search?q=$encoded&format=json"
        }

        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .build()

        searchClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return emptyList()
            val body = res.body?.string().orEmpty()
            val root = JSONObject(body)
            val results = root.optJSONArray("results") ?: return emptyList()
            return buildList {
                for (i in 0 until minOf(results.length(), limit)) {
                    val item = results.getJSONObject(i)
                    val link = item.optString("url")
                    val title = cleanHtml(item.optString("title"))
                    val snippet = cleanHtml(item.optString("content"))
                    val pubDate = cleanHtml(item.optString("publishedDate"))
                    if (link.isNotBlank() && title.isNotBlank()) {
                        add(
                            WebSource(
                                title = title,
                                url = link,
                                snippet = snippet.take(300),
                                domain = extractDomain(link),
                                publishedAt = pubDate.take(32)
                            )
                        )
                    }
                }
            }
        }
    }

    private fun queryDuckDuckGoHtml(query: String, limit: Int): List<WebSource> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val req = Request.Builder()
            .url("https://html.duckduckgo.com/html/?q=$encoded")
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html")
            .build()

        searchClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return emptyList()
            val html = res.body?.string().orEmpty()
            return parseDuckDuckGoHtml(html, limit)
        }
    }

    private fun queryWikipedia(query: String, limit: Int): List<WebSource> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=$encoded&srlimit=$limit&format=json"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()

        searchClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return emptyList()
            val body = res.body?.string().orEmpty()
            val searchArr = JSONObject(body)
                .optJSONObject("query")
                ?.optJSONArray("search") ?: return emptyList()
            return buildList {
                for (i in 0 until searchArr.length()) {
                    val obj = searchArr.getJSONObject(i)
                    val title = obj.optString("title")
                    val snippet = cleanHtml(obj.optString("snippet"))
                    val pageUrl = "https://en.wikipedia.org/wiki/${URLEncoder.encode(title.replace(' ', '_'), "UTF-8")}"
                    if (title.isNotBlank()) {
                        add(WebSource(title, pageUrl, snippet.take(300), "en.wikipedia.org"))
                    }
                }
            }
        }
    }

    companion object {
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 16; Pixel 11) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
        private const val MAX_PAGE_BYTES = 450 * 1024
        private const val MAX_EXCERPT_CHARS = 850
        private const val MAX_TOTAL_GROUNDING_CHARS = 3600

        private val LOW_VALUE_AGGREGATOR_DOMAINS = setOf(
            "zomato.com", "swiggy.com", "tripadvisor.com", "tripadvisor.in", "yelp.com",
            "opentable.com", "doordash.com", "ubereats.com", "justeat.com", "deliveroo.com",
            "booking.com", "expedia.com", "agoda.com", "makemytrip.com", "kayak.com",
            "instagram.com", "facebook.com", "tiktok.com", "pinterest.com", "x.com",
            "twitter.com", "quora.com", "reddit.com", "linkedin.com"
        )

        private val DDG_LINK_REGEX = Regex(
            """<a[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val DDG_SNIPPET_REGEX = Regex(
            """<(?:a|div)[^>]*class="[^"]*result__snippet[^"]*"[^>]*>(.*?)</(?:a|div)>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val RSS_ITEM_REGEX = Regex(
            """<item\b[^>]*>(.*?)</item>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val JSON_LD_REGEX = Regex(
            """<script[^>]*type=["']application/ld\+json["'][^>]*>(.*?)</script>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val STRIP_NOISE_REGEX = Regex(
            """<(script|style|noscript|svg|nav|header|footer|aside|form|iframe)\b[^>]*>.*?</\1>|<!--.*?-->""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val ARTICLE_BLOCK_REGEX = Regex(
            """<(article|main)\b[^>]*>(.*?)</\1>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val READABLE_TAG_REGEX = Regex(
            """<(h1|h2|h3|h4|p|li|dd)\b[^>]*>(.*?)</\1>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val NEWS_INTENT_REGEX = Regex(
            """\b(breaking\s+news|latest\s+news|world\s+news|top\s+news|live\s+news|news\s+today|today'?s\s+news|headlines|top\s+stories|current\s+events|what\s+happened\s+today|what'?s\s+happening|daily\s+briefing|recent\s+news|global\s+news|news\s+from|in\s+the\s+news)\b""",
            RegexOption.IGNORE_CASE
        )
        private val TRAVEL_OR_CULTURE_REGEX = Regex(
            """\b(restaurant|restaurants|food|eat|dining|cafe|cafes|bistro|cuisine|street\s+food|museum|museums|historical|history|monument|monuments|landmark|landmarks|itinerary|trip|travel|visit|sightseeing|things\s+to\s+do|places\s+to\s+visit|neighborhood|architecture|palace|cathedral|temple|fort|gallery|galleries)\b""",
            RegexOption.IGNORE_CASE
        )
        private val CONVERSATIONAL_PREFIX_REGEX = Regex(
            """^(?:please\s+|can\s+you\s+|could\s+you\s+|would\s+you\s+|provide\s+me\s+(?:with\s+)?|give\s+me\s+|tell\s+me\s+(?:about\s+)?|find\s+me\s+|search\s+(?:for\s+)?|show\s+me\s+|recommend\s+(?:some\s+)?)+""",
            RegexOption.IGNORE_CASE
        )
        private val NEWS_FILLER_REGEX = Regex(
            """\b(provide|give|tell|show|find|me|with|some|the|a|an|breaking|latest|live|real[\s-]?time|current|recent|top|world|global|international|news|headlines|stories|updates|events|from|around|across|of|in|on|about|for|today|today'?s|right|now|what|happened|is|are|happening|please|can|you|could)\b""",
            RegexOption.IGNORE_CASE
        )
        private val BOILERPLATE_REGEX = Regex(
            """^(accept\s+all|manage\s+cookies|we\s+use\s+cookies|sign\s+in|log\s+in|subscribe|advertisement|skip\s+to\s+content|all\s+rights\s+reserved|copyright\s+\d|follow\s+us|share\s+this|read\s+more|privacy\s+policy|terms\s+of\s+use|cookie\s+policy)""",
            RegexOption.IGNORE_CASE
        )
        private val PLACE_PREPOSITION_REGEX = Regex(
            """\b(?:in|to|of|for|around|near|visiting|visit|explore)\s+([A-Z][a-zA-Z'-]+(?:\s+[A-Z][a-zA-Z'-]+){0,2})\b"""
        )
        private val PLACE_SKIP_WORDS = setOf(
            "I", "My", "Me", "The", "A", "An", "This", "That", "These", "Those", "Some",
            "Good", "Best", "Top", "Great", "Local", "Food", "Restaurants", "Museums", "History",
            "Historical", "Trip", "Day", "Days", "Week", "Plan", "Guide", "Please", "Can", "Could"
        )

        internal fun isNewsQuery(query: String): Boolean {
            val trimmed = query.trim()
            if (NEWS_INTENT_REGEX.containsMatchIn(trimmed)) return true
            val lower = trimmed.lowercase(Locale.US)
            return lower.contains("news") &&
                (lower.contains("today") || lower.contains("latest") || lower.contains("breaking") ||
                    lower.contains("world") || lower.contains("global") || lower.contains("live") ||
                    lower.contains("real time") || lower.contains("realtime") || lower.contains("update"))
        }

        internal fun isTravelOrCultureQuery(query: String): Boolean {
            return TRAVEL_OR_CULTURE_REGEX.containsMatchIn(query)
        }

        internal fun isLowValueAggregatorDomain(domain: String): Boolean {
            val d = domain.lowercase(Locale.US).removePrefix("www.")
            return LOW_VALUE_AGGREGATOR_DOMAINS.any { blocked ->
                d == blocked || d.endsWith(".$blocked")
            }
        }

        internal fun prioritizeReadableSources(sources: List<WebSource>): List<WebSource> {
            val editorial = sources.filterNot { isLowValueAggregatorDomain(it.domain) }
            val aggregators = sources.filter { isLowValueAggregatorDomain(it.domain) }
            return editorial + aggregators
        }

        internal fun extractLikelyPlace(text: String): String? {
            // 1. Prefer explicit preposition + Capitalized Place ("trip to Paris", "museums in Rome")
            for (m in PLACE_PREPOSITION_REGEX.findAll(text)) {
                val candidate = m.groupValues[1].trim()
                val firstWord = candidate.substringBefore(' ')
                if (firstWord !in PLACE_SKIP_WORDS && candidate.length >= 3) {
                    return candidate
                }
            }
            // 2. Fallback: capitalized non-initial proper noun
            val words = text.split(Regex("\\s+"))
            for (i in 1 until words.size) {
                val clean = words[i].replace(Regex("[^A-Za-z'-]"), "")
                if (clean.length >= 3 && clean[0].isUpperCase() && clean !in PLACE_SKIP_WORDS) {
                    return clean
                }
            }
            return null
        }

        /**
         * Rewrites underspecified follow-up queries (e.g., "recommendations for food and restaurants"
         * right after "plan a 7 day trip to Paris") into a self-contained search query ("Paris food and
         * restaurants recommendations") so search engines return results for the right city/topic.
         */
        internal fun rewriteQueryWithHistory(
            rawQuery: String,
            recentUserTurns: List<String>
        ): String {
            val trimmed = rawQuery.trim()
            if (trimmed.isEmpty() || recentUserTurns.isEmpty()) return trimmed
            if (isNewsQuery(trimmed)) return trimmed

            // If the current query already names a specific place/entity, keep it as-is
            if (extractLikelyPlace(trimmed) != null) return trimmed

            // Find the most recent place/topic anchor from prior user turns
            val anchor = recentUserTurns
                .asReversed()
                .firstNotNullOfOrNull { extractLikelyPlace(it) }
                ?: return trimmed

            if (trimmed.contains(anchor, ignoreCase = true)) return trimmed

            val cleaned = cleanSearchQuery(trimmed)
            return "$anchor $cleaned".trim()
        }

        internal fun selectRelevantWikivoyageSections(
            fullExtract: String,
            query: String,
            maxChars: Int = MAX_EXCERPT_CHARS + 250
        ): String {
            val lowerQ = query.lowercase(Locale.US)
            val desiredHeaders = buildList {
                if (lowerQ.contains("food") || lowerQ.contains("restaurant") || lowerQ.contains("eat") ||
                    lowerQ.contains("dining") || lowerQ.contains("cafe") || lowerQ.contains("cuisine") ||
                    lowerQ.contains("bistro")
                ) {
                    add("eat")
                    add("drink")
                }
                if (lowerQ.contains("museum") || lowerQ.contains("histor") || lowerQ.contains("monument") ||
                    lowerQ.contains("landmark") || lowerQ.contains("sight") || lowerQ.contains("visit") ||
                    lowerQ.contains("see") || lowerQ.contains("gallery") || lowerQ.contains("trip") ||
                    lowerQ.contains("itinerary")
                ) {
                    add("see")
                    add("understand")
                    add("do")
                }
                if (isEmpty()) {
                    add("understand")
                    add("see")
                    add("eat")
                }
            }

            // Split Wikivoyage plaintext by top-level "== Heading ==" markers
            val sectionRegex = Regex("""(?m)^==\s*([^=]+?)\s*==\s*$""")
            val matches = sectionRegex.findAll(fullExtract).toList()
            if (matches.isEmpty()) {
                return fullExtract.replace(Regex("\\s+"), " ").trim().take(maxChars)
            }

            val sections = mutableListOf<Pair<String, String>>()
            for (i in matches.indices) {
                val heading = matches[i].groupValues[1].trim()
                val start = matches[i].range.last + 1
                val end = if (i + 1 < matches.size) matches[i + 1].range.first else fullExtract.length
                val body = fullExtract.substring(start, end)
                    .replace(Regex("===+([^=]+)===+"), "$1:")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                if (body.length >= 60) {
                    sections += heading to body
                }
            }

            val picked = sections.filter { (heading, _) ->
                val h = heading.lowercase(Locale.US)
                desiredHeaders.any { want -> h.contains(want) }
            }
            val chosen = if (picked.isNotEmpty()) picked else sections.take(2)
            return chosen.joinToString(" | ") { (h, b) -> "$h: ${b.take(maxChars / chosen.size.coerceAtLeast(1))}" }
                .take(maxChars)
                .trim()
        }

        internal fun extractNewsTopic(query: String): String {
            val cleaned = NEWS_FILLER_REGEX.replace(query, " ")
                .replace(Regex("[^a-zA-Z0-9\\s+-]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            return if (cleaned.length >= 2) cleaned else ""
        }

        internal fun cleanSearchQuery(query: String): String {
            val stripped = CONVERSATIONAL_PREFIX_REGEX.replace(query.trim(), "").trim()
            return stripped.ifBlank { query.trim() }
        }

        internal fun isReadableArticleUrl(url: String): Boolean {
            val lower = url.lowercase(Locale.US)
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
            // Skip Google News encrypted redirect wrappers (RSS item already has headline + publisher + timestamp)
            if (lower.contains("news.google.com/rss/articles")) return false
            if (lower.endsWith(".pdf") || lower.endsWith(".jpg") || lower.endsWith(".png") || lower.endsWith(".mp4")) {
                return false
            }
            return true
        }

        internal fun parseRssXml(
            xml: String,
            fallbackPublisher: String = "News",
            limit: Int = 6
        ): List<WebSource> {
            val out = mutableListOf<WebSource>()
            for (match in RSS_ITEM_REGEX.findAll(xml)) {
                if (out.size >= limit) break
                val block = match.groupValues[1]
                val rawTitle = extractXmlTag(block, "title")
                val link = extractXmlTag(block, "link").trim()
                val rawDesc = extractXmlTag(block, "description")
                val pubDate = extractXmlTag(block, "pubDate").trim()
                val sourceTag = extractXmlTag(block, "source").trim()

                val title = cleanHtml(rawTitle)
                val description = cleanHtml(rawDesc)
                if (title.isBlank() || link.isBlank()) continue

                val domain = if (sourceTag.isNotBlank()) {
                    sourceTag
                } else {
                    extractDomain(link).ifBlank { fallbackPublisher }
                }
                // Avoid repeating exact title as description (common in Google News RSS)
                val cleanSnippet = if (description.equals(title, ignoreCase = true) ||
                    description.startsWith(title, ignoreCase = true) && description.length < title.length + 30
                ) {
                    ""
                } else {
                    description.take(320)
                }

                out += WebSource(
                    title = title,
                    url = link,
                    snippet = cleanSnippet,
                    domain = domain,
                    publishedAt = formatShortPubDate(pubDate)
                )
            }
            return out
        }

        private fun extractXmlTag(block: String, tag: String): String {
            val regex = Regex(
                """<$tag\b[^>]*>(.*?)</$tag>""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
            )
            val raw = regex.find(block)?.groupValues?.getOrNull(1).orEmpty()
            return raw
                .replace("<![CDATA[", "")
                .replace("]]>", "")
                .trim()
        }

        private fun formatShortPubDate(raw: String): String {
            if (raw.isBlank()) return ""
            // Standard RSS pubDate: "Fri, 18 Dec 2026 08:45:00 GMT" -> "18 Dec 2026 08:45 GMT"
            return raw.replace(Regex("^[A-Za-z]{3},\\s*"), "")
                .replace(Regex(":\\d{2}(\\s+)"), "$1")
                .trim()
                .take(28)
        }

        /**
         * Extracts rich text from HTML including JSON-LD structured entities (restaurants, museums,
         * item lists) + headings, paragraphs, and list items.
         */
        internal fun extractReadableText(html: String, maxChars: Int = MAX_EXCERPT_CHARS): String {
            if (html.isBlank()) return ""

            val seen = mutableSetOf<String>()
            val chunks = mutableListOf<String>()
            var totalLen = 0

            fun appendChunk(rawText: String) {
                val clean = rawText.replace(Regex("\\s+"), " ").trim()
                if (clean.length < 18) return
                if (BOILERPLATE_REGEX.containsMatchIn(clean)) return
                val key = clean.lowercase(Locale.US).take(60)
                if (!seen.add(key)) return
                chunks += clean
                totalLen += clean.length + 1
            }

            // 1. Pull structured JSON-LD entities (Restaurant, Museum, TouristAttraction, ItemList)
            for (m in JSON_LD_REGEX.findAll(html)) {
                if (totalLen >= maxChars / 2) break
                val rawJson = m.groupValues[1].trim()
                extractJsonLdSummary(rawJson).forEach { entry ->
                    if (totalLen < maxChars / 2) appendChunk(entry)
                }
            }

            // 2. Pull readable headings, paragraphs, and list items
            val noNoise = STRIP_NOISE_REGEX.replace(html, " ")
            val articleCandidate = ARTICLE_BLOCK_REGEX.find(noNoise)?.groupValues?.getOrNull(2)
            val scope = if (articleCandidate != null && articleCandidate.length >= 250) {
                articleCandidate
            } else {
                noNoise
            }

            for (m in READABLE_TAG_REGEX.findAll(scope)) {
                val tag = m.groupValues[1].lowercase(Locale.US)
                val text = cleanHtml(m.groupValues[2])
                val minLen = when {
                    tag.startsWith("h") -> 14
                    tag == "li" || tag == "dd" -> 22
                    else -> 40
                }
                if (text.length < minLen) continue
                appendChunk(text)
                if (totalLen >= maxChars) break
            }

            return chunks.joinToString(" ").take(maxChars).trim()
        }

        private fun extractJsonLdSummary(rawJson: String): List<String> {
            if (rawJson.isBlank() || rawJson.length > 100_000) return emptyList()
            val results = mutableListOf<String>()

            fun inspectObj(obj: JSONObject) {
                val type = obj.opt("@type")?.toString().orEmpty().lowercase(Locale.US)
                if (type.contains("itemlist")) {
                    val elements = obj.optJSONArray("itemListElement")
                    if (elements != null) {
                        for (i in 0 until minOf(elements.length(), 10)) {
                            val elem = elements.optJSONObject(i) ?: continue
                            val item = elem.optJSONObject("item") ?: elem
                            val name = cleanHtml(item.optString("name"))
                            val desc = cleanHtml(item.optString("description")).take(120)
                            if (name.length >= 3) {
                                results += if (desc.isNotBlank()) "$name — $desc" else name
                            }
                        }
                    }
                } else if (type.contains("restaurant") ||
                    type.contains("foodestablishment") ||
                    type.contains("museum") ||
                    type.contains("touristattraction") ||
                    type.contains("place")
                ) {
                    val name = cleanHtml(obj.optString("name"))
                    val desc = cleanHtml(obj.optString("description")).take(140)
                    val cuisine = cleanHtml(obj.optString("servesCuisine"))
                    val locality = obj.optJSONObject("address")?.optString("addressLocality").orEmpty()
                    if (name.length >= 3) {
                        val details = listOfNotNull(
                            cuisine.takeIf { it.isNotBlank() },
                            locality.takeIf { it.isNotBlank() },
                            desc.takeIf { it.isNotBlank() }
                        ).joinToString(", ")
                        results += if (details.isNotBlank()) "$name ($details)" else name
                    }
                }
                obj.optJSONArray("@graph")?.let { graph ->
                    for (i in 0 until minOf(graph.length(), 12)) {
                        graph.optJSONObject(i)?.let { inspectObj(it) }
                    }
                }
            }

            val parsedOk = runCatching {
                val trimmed = rawJson.trim()
                if (trimmed.startsWith("[")) {
                    val arr = JSONArray(trimmed)
                    for (i in 0 until minOf(arr.length(), 6)) {
                        arr.optJSONObject(i)?.let { inspectObj(it) }
                    }
                } else if (trimmed.startsWith("{")) {
                    inspectObj(JSONObject(trimmed))
                }
            }.isSuccess

            if (!parsedOk || results.isEmpty()) {
                val lower = rawJson.lowercase(Locale.US)
                if (lower.contains("itemlist") ||
                    lower.contains("restaurant") ||
                    lower.contains("foodestablishment") ||
                    lower.contains("museum") ||
                    lower.contains("touristattraction") ||
                    lower.contains("place")
                ) {
                    val pairRegex = Regex(
                        """"name"\s*:\s*"([^"]{3,90})"(?:[^{}]{0,220}?"description"\s*:\s*"([^"]{8,180})")?"""
                    )
                    for (m in pairRegex.findAll(rawJson).take(10)) {
                        val name = cleanHtml(m.groupValues[1])
                        val desc = cleanHtml(m.groupValues[2]).take(120)
                        if (name.length >= 3) {
                            results += if (desc.isNotBlank()) "$name — $desc" else name
                        }
                    }
                }
            }
            return results
        }

        internal fun parseDuckDuckGoHtml(html: String, limit: Int = 5): List<WebSource> {
            val links = DDG_LINK_REGEX.findAll(html).toList()
            val snippets = DDG_SNIPPET_REGEX.findAll(html).map { cleanHtml(it.groupValues[1]) }.toList()
            val out = mutableListOf<WebSource>()

            for (i in links.indices) {
                if (out.size >= limit) break
                val rawHref = links[i].groupValues[1]
                val realUrl = unwrapDdgUrl(rawHref)
                val title = cleanHtml(links[i].groupValues[2])
                val snippet = snippets.getOrNull(i).orEmpty()
                if (realUrl.startsWith("http") && title.isNotBlank()) {
                    out += WebSource(
                        title = title,
                        url = realUrl,
                        snippet = snippet.take(300),
                        domain = extractDomain(realUrl)
                    )
                }
            }
            return out
        }

        internal fun unwrapDdgUrl(rawHref: String): String {
            val unescaped = rawHref.replace("&amp;", "&")
            val uddgMatch = Regex("[?&]uddg=([^&]+)").find(unescaped)
            return if (uddgMatch != null) {
                runCatching { URLDecoder.decode(uddgMatch.groupValues[1], "UTF-8") }.getOrDefault(unescaped)
            } else if (unescaped.startsWith("//")) {
                "https:$unescaped"
            } else {
                unescaped
            }
        }

        internal fun cleanHtml(input: String): String {
            return input
                .replace(Regex("<[^>]+>"), " ")
                .replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&#x27;", "'")
                .replace("&apos;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&nbsp;", " ")
                .replace("&#8217;", "'")
                .replace("&#8220;", "\"")
                .replace("&#8221;", "\"")
                .replace("&#8211;", "–")
                .replace("&#8212;", "—")
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        internal fun extractDomain(url: String): String {
            return runCatching {
                URI(url).host?.removePrefix("www.") ?: url
            }.getOrDefault(url)
        }

        fun buildGroundedPrompt(
            userPrompt: String,
            sources: List<WebSource>,
            currentDateText: String = SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.US).format(Date()),
            maxTotalContextChars: Int = MAX_TOTAL_GROUNDING_CHARS
        ): String {
            if (sources.isEmpty()) return userPrompt
            return buildString {
                appendLine("Current date: $currentDateText.")
                appendLine("Below are LIVE web pages, travel/culture guides, and articles read right now.")
                appendLine("INSTRUCTIONS:")
                appendLine("- Synthesize a rich, specific, detailed answer using the actual names (restaurants, dishes, museums, historical sites, neighborhoods, facts, dates, headlines) extracted from these pages.")
                appendLine("- Do NOT just list website names or tell the user to visit Zomato, Yelp, TripAdvisor, or news websites.")
                appendLine("- Organize your answer clearly with concise sections/bullets and cite sources inline as [1], [2], etc.")
                appendLine()
                var usedChars = 0
                sources.forEachIndexed { idx, src ->
                    if (usedChars >= maxTotalContextChars) return@forEachIndexed
                    val meta = if (src.publishedAt.isNotBlank()) {
                        "${src.domain} · ${src.publishedAt}"
                    } else {
                        src.domain
                    }
                    val header = "[${idx + 1}] ${src.title} ($meta)"
                    appendLine(header)
                    usedChars += header.length

                    if (src.snippet.isNotBlank() && src.pageExcerpt.isBlank() && usedChars < maxTotalContextChars) {
                        val budget = (maxTotalContextChars - usedChars).coerceAtMost(240)
                        val line = "    Summary: ${src.snippet.take(budget)}"
                        appendLine(line)
                        usedChars += line.length
                    }
                    if (src.pageExcerpt.isNotBlank() && usedChars < maxTotalContextChars) {
                        val budget = (maxTotalContextChars - usedChars).coerceAtMost(MAX_EXCERPT_CHARS)
                        if (budget >= 80) {
                            val line = "    Article text: ${src.pageExcerpt.take(budget)}"
                            appendLine(line)
                            usedChars += line.length
                        }
                    }
                }
                appendLine()
                append("User question: ")
                append(userPrompt)
            }
        }
    }
}
