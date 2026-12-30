package com.localside.ai.search

import android.content.Context
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ln
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

data class WebSource(
    val title: String,
    val url: String,
    val snippet: String,
    val domain: String,
    val publishedAt: String = "",
    val pageExcerpt: String = "",
    val imageUrl: String = "",
    val subtitle: String = "",
    val distanceLabel: String = "",
    val isPlaceCard: Boolean = false
)

data class WebSearchResult(
    val query: String,
    val sources: List<WebSource>,
    val providerName: String,
    val pagesReadCount: Int = 0
)

enum class SearchIntent {
    NEWS,
    TRAVEL_CULTURE,
    CODING_TECH,
    GENERAL
}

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
                    if (s.imageUrl.isNotBlank()) put("imageUrl", s.imageUrl)
                    if (s.subtitle.isNotBlank()) put("subtitle", s.subtitle)
                    if (s.distanceLabel.isNotBlank()) put("distanceLabel", s.distanceLabel)
                    if (s.isPlaceCard) put("isPlaceCard", true)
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
                            publishedAt = obj.optString("publishedAt"),
                            imageUrl = obj.optString("imageUrl"),
                            subtitle = obj.optString("subtitle"),
                            distanceLabel = obj.optString("distanceLabel"),
                            isPlaceCard = obj.optBoolean("isPlaceCard", false)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}

/**
 * Neo Search: DonSeTch-inspired, privacy-respecting local meta-search & deep page reader
 * engineered for on-device Android LLMs.
 *
 * Pipeline:
 * 1. Conversational follow-up query rewriting + SearchIntent planning (NEWS, TRAVEL_CULTURE,
 *    CODING_TECH, GENERAL).
 * 2. Multi-engine parallel fan-out:
 *    - Zero-key default: DuckDuckGo HTML Lite + Bing RSS + intent-specific sources
 *      (Live World RSS for news; Wikivoyage + Wikipedia for travel/culture;
 *      StackOverflow + GitHub + Wikipedia for coding/tech).
 *    - Optional BYOK APIs when configured in Settings: Tavily, Brave Web Search, or SearXNG.
 * 3. Reciprocal Rank Fusion (RRF) + offline BM25+ reranking across merged indexes.
 * 4. Two-tier deep page reader with local LRU block cache ([SearchHostMemory]):
 *    - Tier 1: Fast OkHttp fetch + [HtmlBlockExtractor] structured block & BM25+ passage selection.
 *    - Tier 2: Sandboxed off-screen [WebViewPageRenderer] ONLY for legitimate SPA JS shells
 *      (max 2 per search). CAPTCHAs, bot challenges, login walls, and paywalls are strictly
 *      skipped with per-host cooldown and never bypassed.
 */
class WebSearchClient(
    context: Context? = null,
    private val hostMemory: SearchHostMemory = SearchHostMemory()
) {
    private val webViewRenderer: WebViewPageRenderer? = context?.let { WebViewPageRenderer(it) }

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
        tavilyApiKey: String = "",
        braveApiKey: String = "",
        onStatus: ((String) -> Unit)? = null
    ): Result<WebSearchResult> = withContext(Dispatchers.IO) {
        val raw = query.trim()
        if (raw.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Empty search query"))
        }

        val limit = maxResults.coerceIn(3, 8)
        val contextualQuery = rewriteQueryWithHistory(raw, recentUserTurns)
        val cleanedQuery = cleanSearchQuery(contextualQuery)
        val intent = classifyIntent(contextualQuery)

        // 1. Live Real-Time News path (RSS feeds + query-focused article reading)
        if (intent == SearchIntent.NEWS) {
            onStatus?.invoke("Fetching live news headlines...")
            val topic = extractNewsTopic(contextualQuery)
            val newsSources = fetchLiveNews(topic = topic, limit = limit)
            if (newsSources.isNotEmpty()) {
                onStatus?.invoke("Deep-reading top news articles...")
                val enriched = enrichSourcesDeeply(
                    sources = newsSources,
                    focusQuery = cleanedQuery,
                    targetReadablePages = 4
                )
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

        // 2. Optional BYOK providers (Tavily, Brave Search, SearXNG) when configured in Settings
        val tavilyKey = tavilyApiKey.trim()
        val braveKey = braveApiKey.trim()
        val searxUrl = customSearxngBaseUrl.trim()
        val hasByok = tavilyKey.isNotEmpty() ||
            braveKey.isNotEmpty() ||
            searxUrl.startsWith("https://") ||
            searxUrl.startsWith("http://")

        if (hasByok) {
            val byokLists = mutableListOf<List<WebSource>>()
            val usedLabels = mutableListOf<String>()

            coroutineScope {
                val tavilyDeferred = if (tavilyKey.isNotEmpty()) {
                    onStatus?.invoke("Searching Tavily for \"$cleanedQuery\"...")
                    async(Dispatchers.IO) {
                        runCatching { queryTavily(tavilyKey, cleanedQuery, limit + 3) }.getOrDefault(emptyList())
                    }
                } else null

                val braveDeferred = if (braveKey.isNotEmpty()) {
                    onStatus?.invoke("Searching Brave for \"$cleanedQuery\"...")
                    async(Dispatchers.IO) {
                        runCatching { queryBraveSearch(braveKey, cleanedQuery, limit + 4) }.getOrDefault(emptyList())
                    }
                } else null

                val searxDeferred = if (searxUrl.startsWith("https://") || searxUrl.startsWith("http://")) {
                    onStatus?.invoke("Searching SearXNG for \"$cleanedQuery\"...")
                    async(Dispatchers.IO) {
                        runCatching { querySearxng(searxUrl, cleanedQuery, limit + 4) }.getOrDefault(emptyList())
                    }
                } else null

                val refDeferred = async(Dispatchers.IO) {
                    fetchIntentReferenceSources(cleanedQuery, intent)
                }

                tavilyDeferred?.await()?.takeIf { it.isNotEmpty() }?.let {
                    byokLists += it
                    usedLabels += "Tavily"
                }
                braveDeferred?.await()?.takeIf { it.isNotEmpty() }?.let {
                    byokLists += it
                    usedLabels += "Brave"
                }
                searxDeferred?.await()?.takeIf { it.isNotEmpty() }?.let {
                    byokLists += it
                    usedLabels += "SearXNG"
                }
                val refs = refDeferred.await()
                if (refs.isNotEmpty()) byokLists += refs
            }

            if (byokLists.isNotEmpty()) {
                val fused = fuseAndRankResults(
                    resultLists = byokLists,
                    query = cleanedQuery,
                    hostMemory = hostMemory,
                    limit = limit + 3
                )
                onStatus?.invoke("Deep-reading top pages & extracting focused passages...")
                val enriched = enrichSourcesDeeply(
                    sources = fused,
                    focusQuery = cleanedQuery,
                    targetReadablePages = 4
                )
                val ordered = sortByEvidenceDepth(enriched).take(limit)
                return@withContext Result.success(
                    WebSearchResult(
                        query = cleanedQuery,
                        sources = ordered,
                        providerName = usedLabels.joinToString("+").ifBlank { "Neo Search" },
                        pagesReadCount = ordered.count { it.pageExcerpt.isNotBlank() }
                    )
                )
            }
        }

        // 3. Zero-key Neo Search multi-index fan-out (DDG + Bing RSS + intent reference indexes)
        val statusLabel = when (intent) {
            SearchIntent.TRAVEL_CULTURE -> "Searching web, Wikivoyage & guides for \"$cleanedQuery\"..."
            SearchIntent.CODING_TECH -> "Searching web, StackOverflow & GitHub for \"$cleanedQuery\"..."
            else -> "Multi-engine search for \"$cleanedQuery\"..."
        }
        onStatus?.invoke(statusLabel)

        val candidateLists = coroutineScope {
            val ddgDeferred = async(Dispatchers.IO) {
                runCatching { queryDuckDuckGoHtml(cleanedQuery, limit + 5) }.getOrDefault(emptyList())
            }
            val bingDeferred = async(Dispatchers.IO) {
                runCatching { queryBingRss(cleanedQuery, limit + 5) }.getOrDefault(emptyList())
            }
            val refDeferred = async(Dispatchers.IO) {
                fetchIntentReferenceSources(cleanedQuery, intent)
            }
            listOf(ddgDeferred.await(), bingDeferred.await(), refDeferred.await())
                .filter { it.isNotEmpty() }
        }

        if (candidateLists.isNotEmpty()) {
            val fused = fuseAndRankResults(
                resultLists = candidateLists,
                query = cleanedQuery,
                hostMemory = hostMemory,
                limit = limit + 4
            )
            onStatus?.invoke(
                when (intent) {
                    SearchIntent.TRAVEL_CULTURE -> "Deep-reading guides, Wikivoyage & local pages..."
                    SearchIntent.CODING_TECH -> "Deep-reading docs, answers & code blocks..."
                    else -> "Deep-reading top pages with BM25+ focus..."
                }
            )
            val enriched = enrichSourcesDeeply(
                sources = fused,
                focusQuery = cleanedQuery,
                targetReadablePages = 4
            )
            val ordered = sortByEvidenceDepth(enriched).take(limit)
            val providerTag = when (intent) {
                SearchIntent.TRAVEL_CULTURE -> "Neo Search · Guides"
                SearchIntent.CODING_TECH -> "Neo Search · Dev"
                else -> "Neo Search"
            }
            return@withContext Result.success(
                WebSearchResult(
                    query = cleanedQuery,
                    sources = ordered,
                    providerName = providerTag,
                    pagesReadCount = ordered.count { it.pageExcerpt.isNotBlank() }
                )
            )
        }

        // 4. Wikipedia API fallback + full extract reading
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

    /**
     * Public focused page reader for built-in MCP `fetch_webpage` tool.
     * Uses the exact same LRU cache, Tier-1 structured block extractor, BM25+ passage selector,
     * and safe Tier-2 SPA WebView renderer as Neo Search.
     */
    suspend fun readUrlFocused(
        url: String,
        focusQuery: String = "",
        maxChars: Int = 1800
    ): Result<String> = withContext(Dispatchers.IO) {
        val cleaned = url.trim()
        if (!cleaned.startsWith("http://") && !cleaned.startsWith("https://")) {
            return@withContext Result.failure(IllegalArgumentException("URL must start with http:// or https://"))
        }
        val domain = extractDomain(cleaned)
        if (hostMemory.isHostBlocked(domain)) {
            return@withContext Result.failure(
                IllegalStateException("$domain returned a bot challenge or access block recently and was skipped.")
            )
        }
        val text = fetchFocusedPageExcerpt(
            url = cleaned,
            focusQuery = focusQuery,
            maxChars = maxChars,
            webViewBudget = AtomicInteger(1)
        )
        if (text.isBlank()) {
            Result.failure(IllegalStateException("Could not extract readable content from $cleaned (site may require sign-in or block automated requests)."))
        } else {
            Result.success(text)
        }
    }

    private suspend fun fetchIntentReferenceSources(
        query: String,
        intent: SearchIntent
    ): List<WebSource> = coroutineScope {
        when (intent) {
            SearchIntent.TRAVEL_CULTURE -> {
                val wv = async(Dispatchers.IO) { runCatching { queryWikivoyageGuide(query) }.getOrNull() }
                val wp = async(Dispatchers.IO) { runCatching { queryWikipediaWithExtracts(query, 2) }.getOrDefault(emptyList()) }
                buildList {
                    wv.await()?.let { add(it) }
                    addAll(wp.await())
                }
            }
            SearchIntent.CODING_TECH -> {
                val so = async(Dispatchers.IO) { runCatching { queryStackOverflow(query, 3) }.getOrDefault(emptyList()) }
                val gh = async(Dispatchers.IO) { runCatching { queryGitHubRepos(query, 2) }.getOrDefault(emptyList()) }
                val wp = async(Dispatchers.IO) { runCatching { queryWikipediaWithExtracts(query, 1) }.getOrDefault(emptyList()) }
                buildList {
                    addAll(so.await())
                    addAll(gh.await())
                    addAll(wp.await())
                }
            }
            else -> emptyList()
        }
    }

    private fun sortByEvidenceDepth(sources: List<WebSource>): List<WebSource> {
        return sources.sortedByDescending { src ->
            when {
                src.pageExcerpt.length >= 260 -> 3
                src.pageExcerpt.isNotBlank() -> 2
                !isLowValueAggregatorDomain(src.domain) -> 1
                else -> 0
            }
        }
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

        val extractUrl = "https://en.wikivoyage.org/w/api.php?action=query&prop=extracts|pageimages&explaintext=1&piprop=thumbnail&pithumbsize=480&titles=" +
            URLEncoder.encode(pageTitle, "UTF-8") + "&format=json"
        val extractReq = Request.Builder().url(extractUrl).header("User-Agent", USER_AGENT).build()
        val (fullExtract, thumbUrl) = pageReaderClient.newCall(extractReq).execute().use { res ->
            if (!res.isSuccessful) return null
            val pages = JSONObject(res.body?.string().orEmpty())
                .optJSONObject("query")
                ?.optJSONObject("pages") ?: return null
            val firstKey = pages.keys().asSequence().firstOrNull() ?: return null
            val pageObj = pages.optJSONObject(firstKey) ?: return null
            val extract = pageObj.optString("extract").orEmpty()
            val img = pageObj.optJSONObject("thumbnail")?.optString("source").orEmpty()
            extract to img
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
            pageExcerpt = focusedSection,
            imageUrl = if (HtmlBlockExtractor.isUsableCardImageUrl(thumbUrl)) thumbUrl else ""
        )
    }

    private fun queryWikipediaWithExtracts(query: String, limit: Int): List<WebSource> {
        val hits = queryWikipedia(query, limit)
        if (hits.isEmpty()) return emptyList()

        return hits.map { src ->
            val (excerpt, thumbUrl) = runCatching {
                val url = "https://en.wikipedia.org/w/api.php?action=query&prop=extracts|pageimages&explaintext=1&exchars=${MAX_EXCERPT_CHARS + 150}&piprop=thumbnail&pithumbsize=480&titles=" +
                    URLEncoder.encode(src.title, "UTF-8") + "&format=json"
                val req = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
                pageReaderClient.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) return@use "" to ""
                    val pages = JSONObject(res.body?.string().orEmpty())
                        .optJSONObject("query")
                        ?.optJSONObject("pages") ?: return@use "" to ""
                    val firstKey = pages.keys().asSequence().firstOrNull() ?: return@use "" to ""
                    val pageObj = pages.optJSONObject(firstKey) ?: return@use "" to ""
                    val text = pageObj.optString("extract").orEmpty()
                        .replace(Regex("\\s+"), " ")
                        .trim()
                        .take(MAX_EXCERPT_CHARS)
                    val img = pageObj.optJSONObject("thumbnail")?.optString("source").orEmpty()
                    text to img
                }
            }.getOrDefault("" to "")
            src.copy(
                pageExcerpt = if (excerpt.isNotBlank()) excerpt else src.pageExcerpt,
                imageUrl = if (HtmlBlockExtractor.isUsableCardImageUrl(thumbUrl)) thumbUrl else src.imageUrl
            )
        }
    }

    /**
     * Zero-key StackOverflow search via StackExchange API v2.3 for programming & debugging queries.
     */
    private fun queryStackOverflow(query: String, limit: Int): List<WebSource> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://api.stackexchange.com/2.3/search/advanced?order=desc&sort=relevance&q=$encoded&site=stackoverflow&pagesize=$limit&accepted=True"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .build()

        searchClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return emptyList()
            val items = JSONObject(res.body?.string().orEmpty()).optJSONArray("items") ?: return emptyList()
            return buildList {
                for (i in 0 until minOf(items.length(), limit)) {
                    val obj = items.optJSONObject(i) ?: continue
                    val title = cleanHtml(obj.optString("title"))
                    val link = obj.optString("link")
                    val score = obj.optInt("score", 0)
                    val answerCount = obj.optInt("answer_count", 0)
                    val tagsArr = obj.optJSONArray("tags")
                    val tags = buildList {
                        if (tagsArr != null) {
                            for (t in 0 until minOf(tagsArr.length(), 4)) {
                                add(tagsArr.optString(t))
                            }
                        }
                    }.joinToString(", ")
                    if (title.isNotBlank() && link.startsWith("http")) {
                        add(
                            WebSource(
                                title = title,
                                url = link,
                                snippet = "StackOverflow · Score $score · $answerCount answers${if (tags.isNotBlank()) " · Tags: $tags" else ""}",
                                domain = "stackoverflow.com"
                            )
                        )
                    }
                }
            }
        }
    }

    /**
     * Zero-key GitHub repository search for libraries, frameworks, and open-source tools.
     */
    private fun queryGitHubRepos(query: String, limit: Int): List<WebSource> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://api.github.com/search/repositories?q=$encoded&sort=stars&order=desc&per_page=$limit"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Neo-Android/1.3")
            .header("Accept", "application/vnd.github+json")
            .build()

        searchClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return emptyList()
            val items = JSONObject(res.body?.string().orEmpty()).optJSONArray("items") ?: return emptyList()
            return buildList {
                for (i in 0 until minOf(items.length(), limit)) {
                    val obj = items.optJSONObject(i) ?: continue
                    val fullName = obj.optString("full_name")
                    val htmlUrl = obj.optString("html_url")
                    val desc = cleanHtml(obj.optString("description")).take(240)
                    val stars = obj.optInt("stargazers_count", 0)
                    val lang = obj.optString("language").ifBlank { "Multi" }
                    if (fullName.isNotBlank() && htmlUrl.startsWith("http")) {
                        val summary = "GitHub ($lang · $stars stars): $desc".trim()
                        add(
                            WebSource(
                                title = fullName,
                                url = htmlUrl,
                                snippet = summary,
                                domain = "github.com",
                                pageExcerpt = if (desc.length >= 40) summary else ""
                            )
                        )
                    }
                }
            }
        }
    }

    /**
     * Zero-key Bing Search RSS feed — fast, structured XML index with zero JavaScript required.
     */
    private fun queryBingRss(query: String, limit: Int): List<WebSource> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val req = Request.Builder()
            .url("https://www.bing.com/search?q=$encoded&format=rss&count=$limit")
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/rss+xml, application/xml, text/xml;q=0.9")
            .build()

        searchClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return emptyList()
            val xml = res.body?.string().orEmpty()
            return parseBingRssXml(xml, limit)
        }
    }

    /**
     * Optional BYOK Tavily Search API (high-signal search + clean page excerpts).
     */
    private fun queryTavily(apiKey: String, query: String, limit: Int): List<WebSource> {
        val payload = JSONObject().apply {
            put("api_key", apiKey)
            put("query", query)
            put("search_depth", "advanced")
            put("max_results", limit.coerceIn(3, 10))
            put("include_answer", false)
            put("include_raw_content", false)
        }.toString()

        val req = Request.Builder()
            .url("https://api.tavily.com/search")
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("User-Agent", USER_AGENT)
            .build()

        searchClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return emptyList()
            val arr = JSONObject(res.body?.string().orEmpty()).optJSONArray("results") ?: return emptyList()
            return buildList {
                for (i in 0 until minOf(arr.length(), limit)) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val title = cleanHtml(obj.optString("title"))
                    val link = obj.optString("url")
                    val content = cleanHtml(obj.optString("content"))
                    if (title.isNotBlank() && link.startsWith("http")) {
                        add(
                            WebSource(
                                title = title,
                                url = link,
                                snippet = content.take(300),
                                domain = extractDomain(link),
                                pageExcerpt = if (content.length >= 160) content.take(MAX_EXCERPT_CHARS) else ""
                            )
                        )
                    }
                }
            }
        }
    }

    /**
     * Optional BYOK Brave Web Search API (independent web index).
     */
    private fun queryBraveSearch(apiKey: String, query: String, limit: Int): List<WebSource> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val url = "https://api.search.brave.com/res/v1/web/search?q=$encoded&count=${limit.coerceIn(3, 10)}"
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("X-Subscription-Token", apiKey)
            .header("User-Agent", USER_AGENT)
            .build()

        searchClient.newCall(req).execute().use { res ->
            if (!res.isSuccessful) return emptyList()
            val results = JSONObject(res.body?.string().orEmpty())
                .optJSONObject("web")
                ?.optJSONArray("results") ?: return emptyList()
            return buildList {
                for (i in 0 until minOf(results.length(), limit)) {
                    val obj = results.optJSONObject(i) ?: continue
                    val title = cleanHtml(obj.optString("title"))
                    val link = obj.optString("url")
                    val desc = cleanHtml(obj.optString("description"))
                    val age = cleanHtml(obj.optString("age"))
                    if (title.isNotBlank() && link.startsWith("http")) {
                        add(
                            WebSource(
                                title = title,
                                url = link,
                                snippet = desc.take(320),
                                domain = extractDomain(link),
                                publishedAt = age.take(28)
                            )
                        )
                    }
                }
            }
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
     * Reads candidate pages in parallel using two-tier extraction + local LRU cache + per-host
     * cooldown memory so we reliably extract focused passages from [targetReadablePages] pages.
     */
    private suspend fun enrichSourcesDeeply(
        sources: List<WebSource>,
        focusQuery: String,
        targetReadablePages: Int = 4
    ): List<WebSource> = coroutineScope {
        if (sources.isEmpty()) return@coroutineScope sources

        val alreadyEnrichedCount = sources.count { it.pageExcerpt.length >= 160 }
        val needed = (targetReadablePages - alreadyEnrichedCount).coerceAtLeast(1)

        val candidateIndices = sources.indices
            .filter { idx ->
                val src = sources[idx]
                src.pageExcerpt.isBlank() &&
                    isReadableArticleUrl(src.url) &&
                    !isLowValueAggregatorDomain(src.domain) &&
                    !hostMemory.isHostBlocked(src.domain)
            }
            .take((needed * 2).coerceAtMost(8))

        if (candidateIndices.isEmpty()) return@coroutineScope sources

        val webViewBudget = AtomicInteger(MAX_WEBVIEW_PAGES_PER_SEARCH)

        val fetchedByIndex = candidateIndices.map { idx ->
            async(Dispatchers.IO) {
                var discoveredImage = ""
                val excerpt = runCatching {
                    fetchFocusedPageExcerpt(
                        url = sources[idx].url,
                        focusQuery = focusQuery,
                        maxChars = MAX_EXCERPT_CHARS,
                        webViewBudget = webViewBudget,
                        onImageFound = { img -> if (discoveredImage.isBlank()) discoveredImage = img }
                    )
                }.getOrDefault("")
                idx to (excerpt to discoveredImage)
            }
        }.awaitAll().toMap()

        sources.mapIndexed { idx, src ->
            val pair = fetchedByIndex[idx]
            val excerpt = pair?.first.orEmpty()
            val img = pair?.second.orEmpty()
            if (excerpt.isNotBlank() || (img.isNotBlank() && src.imageUrl.isBlank())) {
                src.copy(
                    pageExcerpt = if (excerpt.isNotBlank()) excerpt else src.pageExcerpt,
                    imageUrl = if (src.imageUrl.isBlank() && img.isNotBlank()) img else src.imageUrl
                )
            } else {
                src
            }
        }
    }

    /**
     * Two-tier page reader:
     * 0. Local LRU block cache check (instant BM25+ re-ranking for the current query).
     * 1. Fast OkHttp fetch + [HtmlBlockExtractor] + [PageClassification] check.
     * 2. If (and ONLY if) the page is a legitimate `JS_SHELL` (never `BLOCKED_OR_CHALLENGE`),
     *    renders the SPA DOM safely in [WebViewPageRenderer] within [webViewBudget].
     */
    private suspend fun fetchFocusedPageExcerpt(
        url: String,
        focusQuery: String,
        maxChars: Int,
        webViewBudget: AtomicInteger,
        onImageFound: (String) -> Unit = {}
    ): String {
        val domain = extractDomain(url)

        // 0. Check local LRU block cache first
        hostMemory.getCachedPage(url)?.let { cached ->
            return HtmlBlockExtractor.selectFocusedPassages(cached.blocks, focusQuery, maxChars)
        }

        if (hostMemory.isHostBlocked(domain)) return ""

        // If host is known to be a legitimate SPA that requires WebView, try WebView directly if budget allows
        if (hostMemory.getHostMode(domain) == HostMode.PREFER_WEBVIEW &&
            webViewRenderer != null &&
            webViewBudget.getAndDecrement() > 0
        ) {
            return renderAndExtractWithWebView(url, domain, focusQuery, maxChars)
        }

        // 1. Tier-1 fast HTTP fetch
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()

        val (httpCode, rawHtml) = try {
            pageReaderClient.newCall(req).execute().use { res ->
                val code = res.code
                if (code == 401 || code == 403 || code == 429 || code == 451) {
                    hostMemory.recordBlocked(domain)
                    return ""
                }
                if (!res.isSuccessful) return ""
                val contentType = res.header("Content-Type").orEmpty().lowercase(Locale.US)
                if (contentType.isNotBlank() && !contentType.contains("html") && !contentType.contains("text")) {
                    return ""
                }
                val body = res.body ?: return ""
                code to readBoundedUtf8(body.byteStream(), maxBytes = MAX_PAGE_BYTES)
            }
        } catch (_: Throwable) {
            return ""
        }

        val leadImage = HtmlBlockExtractor.extractLeadImageUrl(rawHtml)
        if (leadImage.isNotBlank()) {
            onImageFound(leadImage)
        }

        val blocks = HtmlBlockExtractor.extractBlocks(rawHtml)
        val joinedText = blocks.joinToString(" ") { it.text }
        val classification = HtmlBlockExtractor.classifyPageResponse(httpCode, rawHtml, joinedText)

        return when (classification) {
            PageClassification.BLOCKED_OR_CHALLENGE -> {
                // Strictly respect bot/CAPTCHA/paywall blocks — record cooldown and move on
                hostMemory.recordBlocked(domain)
                ""
            }
            PageClassification.CONTENT_OK -> {
                hostMemory.recordHttpSuccess(domain)
                hostMemory.putCachedPage(url, blocks)
                HtmlBlockExtractor.selectFocusedPassages(blocks, focusQuery, maxChars)
            }
            PageClassification.JS_SHELL -> {
                // Tier-2 escalation ONLY for legitimate JS-rendered SPAs
                if (webViewRenderer != null && webViewBudget.getAndDecrement() > 0) {
                    renderAndExtractWithWebView(url, domain, focusQuery, maxChars)
                } else {
                    ""
                }
            }
            PageClassification.EMPTY -> ""
        }
    }

    private suspend fun renderAndExtractWithWebView(
        url: String,
        domain: String,
        focusQuery: String,
        maxChars: Int
    ): String {
        val renderer = webViewRenderer ?: return ""
        return when (val result = renderer.renderSpaPage(url)) {
            is WebViewRenderResult.RenderedHtml -> {
                val blocks = HtmlBlockExtractor.extractBlocks(result.html)
                if (blocks.isNotEmpty()) {
                    hostMemory.recordPreferWebView(domain)
                    hostMemory.putCachedPage(url, blocks)
                    HtmlBlockExtractor.selectFocusedPassages(blocks, focusQuery, maxChars)
                } else {
                    ""
                }
            }
            WebViewRenderResult.BlockedOrChallenge -> {
                hostMemory.recordBlocked(domain)
                ""
            }
            WebViewRenderResult.Unavailable -> ""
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
        private const val MAX_EXCERPT_CHARS = 920
        private const val MAX_TOTAL_GROUNDING_CHARS = 3800
        private const val MAX_WEBVIEW_PAGES_PER_SEARCH = 2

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
        private val NEWS_INTENT_REGEX = Regex(
            """\b(breaking\s+news|latest\s+news|world\s+news|top\s+news|live\s+news|news\s+today|today'?s\s+news|headlines|top\s+stories|current\s+events|what\s+happened\s+today|what'?s\s+happening|daily\s+briefing|recent\s+news|global\s+news|news\s+from|in\s+the\s+news)\b""",
            RegexOption.IGNORE_CASE
        )
        private val TRAVEL_OR_CULTURE_REGEX = Regex(
            """\b(restaurant|restaurants|food|eat|dining|cafe|cafes|bistro|cuisine|street\s+food|museum|museums|historical|history|monument|monuments|landmark|landmarks|itinerary|trip|travel|visit|sightseeing|things\s+to\s+do|places\s+to\s+visit|neighborhood|architecture|palace|cathedral|temple|fort|gallery|galleries)\b""",
            RegexOption.IGNORE_CASE
        )
        private val CODING_TECH_REGEX = Regex(
            """\b(kotlin|java|python|javascript|typescript|rust|golang|swift|android|jetpack\s+compose|react|next\.?js|docker|kubernetes|git|github|gradle|maven|npm|pip|sql|sqlite|postgres|api|sdk|mcp|litert|tensorflow|pytorch|exception|stacktrace|compiler|error\s+code|nullpointer|coroutine|async|regex|algorithm|refactor|benchmark|debug|library|framework|documentation|docs)\b""",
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
        private val PLACE_PREPOSITION_REGEX = Regex(
            """\b(?:in|to|of|for|around|near|visiting|visit|explore)\s+([A-Z][a-zA-Z'-]+(?:\s+[A-Z][a-zA-Z'-]+){0,2})\b"""
        )
        private val PLACE_SKIP_WORDS = setOf(
            "I", "My", "Me", "The", "A", "An", "This", "That", "These", "Those", "Some",
            "Good", "Best", "Top", "Great", "Local", "Food", "Restaurants", "Museums", "History",
            "Historical", "Trip", "Day", "Days", "Week", "Plan", "Guide", "Please", "Can", "Could"
        )

        internal fun classifyIntent(query: String): SearchIntent = when {
            isNewsQuery(query) -> SearchIntent.NEWS
            isTravelOrCultureQuery(query) -> SearchIntent.TRAVEL_CULTURE
            isCodingOrTechQuery(query) -> SearchIntent.CODING_TECH
            else -> SearchIntent.GENERAL
        }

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

        internal fun isCodingOrTechQuery(query: String): Boolean {
            return CODING_TECH_REGEX.containsMatchIn(query)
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

        /**
         * Reciprocal Rank Fusion (RRF) + offline BM25+ reranker across multiple independent
         * search indexes. Deduplicates normalized URLs, rewards multi-engine consensus,
         * boosts pre-extracted reference guides, and demotes aggregators & blocked hosts.
         */
        internal fun fuseAndRankResults(
            resultLists: List<List<WebSource>>,
            query: String,
            hostMemory: SearchHostMemory? = null,
            limit: Int = 8
        ): List<WebSource> {
            val rrfK = 60.0
            data class FusedEntry(
                var bestSource: WebSource,
                var rrfScore: Double = 0.0,
                var hitCount: Int = 0
            )

            val byUrl = LinkedHashMap<String, FusedEntry>()
            for (list in resultLists) {
                list.forEachIndexed { rank, src ->
                    val normUrl = SearchHostMemory.normalizeUrl(src.url)
                    if (normUrl.isBlank()) return@forEachIndexed
                    val entry = byUrl.getOrPut(normUrl) { FusedEntry(src) }
                    entry.rrfScore += 1.0 / (rrfK + rank + 1.0)
                    entry.hitCount += 1
                    // Prefer whichever version has a richer excerpt or snippet
                    if (src.pageExcerpt.length > entry.bestSource.pageExcerpt.length ||
                        (entry.bestSource.pageExcerpt.isBlank() && src.snippet.length > entry.bestSource.snippet.length)
                    ) {
                        entry.bestSource = src
                    }
                }
            }

            if (byUrl.isEmpty()) return emptyList()

            val entries = byUrl.values.toList()
            val queryTokens = HtmlBlockExtractor.tokenize(query).toSet()
            val docTokensList = entries.map { e ->
                HtmlBlockExtractor.tokenize("${e.bestSource.title} ${e.bestSource.snippet}")
            }
            val avgLen = docTokensList.map { it.size }.average().coerceAtLeast(1.0)
            val nDocs = entries.size.toDouble()
            val dfMap = queryTokens.associateWith { qt -> docTokensList.count { it.contains(qt) } }

            val scored = entries.mapIndexed { idx, entry ->
                val src = entry.bestSource
                val docToks = docTokensList[idx]
                val tfMap = docToks.groupingBy { it }.eachCount()
                val docLen = docToks.size.coerceAtLeast(1).toDouble()

                var bm25 = 0.0
                for (qt in queryTokens) {
                    val tf = tfMap[qt]?.toDouble() ?: 0.0
                    if (tf > 0.0) {
                        val df = (dfMap[qt] ?: 0).toDouble()
                        val idf = ln(1.0 + (nDocs - df + 0.5) / (df + 0.5))
                        val tfNorm = ((tf * 2.2) / (tf + 1.2 * (0.25 + 0.75 * (docLen / avgLen)))) + 0.5
                        bm25 += idf * tfNorm
                    }
                }

                // Scale RRF into comparable range with BM25+
                var totalScore = (entry.rrfScore * 120.0) + (bm25 * 0.45)

                // Multi-engine consensus bonus
                if (entry.hitCount >= 2) {
                    totalScore += 1.2 * (entry.hitCount - 1)
                }

                // Curated reference bonus (Wikivoyage/Wikipedia/Tavily already-extracted content)
                if (src.pageExcerpt.length >= 160) {
                    totalScore += 1.4
                }
                if (src.domain.contains("wikivoyage.org") || src.domain.contains("stackoverflow.com")) {
                    totalScore += 0.6
                }

                // Penalties for blocked hosts and low-value directory aggregators
                if (hostMemory?.isHostBlocked(src.domain) == true) {
                    totalScore -= 6.0
                }
                if (isLowValueAggregatorDomain(src.domain)) {
                    totalScore -= 4.5
                }

                src to totalScore
            }

            return scored
                .sortedByDescending { it.second }
                .map { it.first }
                .take(limit)
        }

        internal fun parseBingRssXml(xml: String, limit: Int = 8): List<WebSource> {
            val out = mutableListOf<WebSource>()
            for (match in RSS_ITEM_REGEX.findAll(xml)) {
                if (out.size >= limit) break
                val block = match.groupValues[1]
                val title = cleanHtml(extractXmlTag(block, "title"))
                val rawLink = extractXmlTag(block, "link").trim()
                val desc = cleanHtml(extractXmlTag(block, "description"))
                val link = unwrapBingUrl(rawLink)
                if (title.isBlank() || !link.startsWith("http")) continue
                out += WebSource(
                    title = title,
                    url = link,
                    snippet = desc.take(300),
                    domain = extractDomain(link)
                )
            }
            return out
        }

        private fun unwrapBingUrl(rawLink: String): String {
            val unescaped = rawLink.replace("&amp;", "&")
            // Bing sometimes wraps links in /ck/a?...&u=a1<base64url> or direct URLs
            val directMatch = Regex("[?&](?:url|r)=([^&]+)").find(unescaped)
            if (directMatch != null) {
                val decoded = runCatching { URLDecoder.decode(directMatch.groupValues[1], "UTF-8") }.getOrNull()
                if (!decoded.isNullOrBlank() && decoded.startsWith("http")) return decoded
            }
            return unescaped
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

            if (extractLikelyPlace(trimmed) != null) return trimmed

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
            return raw.replace(Regex("^[A-Za-z]{3},\\s*"), "")
                .replace(Regex(":\\d{2}(\\s+)"), "$1")
                .trim()
                .take(28)
        }

        /**
         * Delegates to [HtmlBlockExtractor] for structured HTML + JSON-LD + table + code extraction.
         */
        internal fun extractReadableText(
            html: String,
            maxChars: Int = MAX_EXCERPT_CHARS,
            focusQuery: String = ""
        ): String {
            return HtmlBlockExtractor.extractFocusedPassages(html, focusQuery, maxChars)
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

        internal fun cleanHtml(input: String): String = HtmlBlockExtractor.cleanHtml(input)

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
                appendLine("Below are LIVE web pages, travel/culture guides, and focused passages read right now.")
                appendLine("INSTRUCTIONS:")
                appendLine("- Synthesize a rich, specific, detailed answer using the actual names (restaurants, dishes, museums, historical sites, neighborhoods, facts, code, dates, headlines) extracted from these pages.")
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
