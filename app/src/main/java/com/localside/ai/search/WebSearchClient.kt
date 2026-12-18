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
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun search(
        query: String,
        customSearxngBaseUrl: String = "",
        maxResults: Int = 5,
        onStatus: ((String) -> Unit)? = null
    ): Result<WebSearchResult> = withContext(Dispatchers.IO) {
        val raw = query.trim()
        if (raw.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Empty search query"))
        }

        val limit = maxResults.coerceIn(3, 8)
        val newsMode = isNewsQuery(raw)
        val cleanedQuery = cleanSearchQuery(raw)

        // 1. Live Real-Time News path (RSS feeds + parallel article extraction)
        if (newsMode) {
            onStatus?.invoke("Fetching live news headlines...")
            val topic = extractNewsTopic(raw)
            val newsSources = fetchLiveNews(topic = topic, limit = limit)
            if (newsSources.isNotEmpty()) {
                onStatus?.invoke("Reading top news articles...")
                val enriched = enrichSourcesWithPageContent(newsSources, maxPagesToRead = 3)
                val readCount = enriched.count { it.pageExcerpt.isNotBlank() }
                return@withContext Result.success(
                    WebSearchResult(
                        query = raw,
                        sources = enriched,
                        providerName = if (topic.isBlank()) "Live World News" else "Live News",
                        pagesReadCount = readCount
                    )
                )
            }
        }

        // 2. Custom SearXNG instance if configured
        val customUrl = customSearxngBaseUrl.trim()
        if (customUrl.startsWith("https://") || customUrl.startsWith("http://")) {
            onStatus?.invoke("Searching SearXNG...")
            val searx = runCatching { querySearxng(customUrl, cleanedQuery, limit) }.getOrNull()
            if (!searx.isNullOrEmpty()) {
                onStatus?.invoke("Reading top ${minOf(3, searx.size)} pages...")
                val enriched = enrichSourcesWithPageContent(searx, maxPagesToRead = 3)
                return@withContext Result.success(
                    WebSearchResult(
                        query = cleanedQuery,
                        sources = enriched,
                        providerName = "SearXNG",
                        pagesReadCount = enriched.count { it.pageExcerpt.isNotBlank() }
                    )
                )
            }
        }

        // 3. Free zero-key DuckDuckGo HTML Lite + parallel page reader
        onStatus?.invoke("Searching the web...")
        val ddg = runCatching { queryDuckDuckGoHtml(cleanedQuery, limit) }.getOrNull()
        if (!ddg.isNullOrEmpty()) {
            onStatus?.invoke("Reading top ${minOf(3, ddg.size)} web pages...")
            val enriched = enrichSourcesWithPageContent(ddg, maxPagesToRead = 3)
            return@withContext Result.success(
                WebSearchResult(
                    query = cleanedQuery,
                    sources = enriched,
                    providerName = "DuckDuckGo",
                    pagesReadCount = enriched.count { it.pageExcerpt.isNotBlank() }
                )
            )
        }

        // 4. Wikipedia Search API fallback + article intro reading
        onStatus?.invoke("Searching Wikipedia...")
        val wiki = runCatching { queryWikipedia(cleanedQuery, limit.coerceAtMost(4)) }.getOrNull()
        if (!wiki.isNullOrEmpty()) {
            val enriched = enrichSourcesWithPageContent(wiki, maxPagesToRead = 2)
            return@withContext Result.success(
                WebSearchResult(
                    query = cleanedQuery,
                    sources = enriched,
                    providerName = "Wikipedia",
                    pagesReadCount = enriched.count { it.pageExcerpt.isNotBlank() }
                )
            )
        }

        Result.failure(IllegalStateException("Web search unavailable right now (check internet connection)."))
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

    private suspend fun enrichSourcesWithPageContent(
        sources: List<WebSource>,
        maxPagesToRead: Int
    ): List<WebSource> = coroutineScope {
        if (sources.isEmpty()) return@coroutineScope sources

        val readableIndices = sources.indices
            .filter { isReadableArticleUrl(sources[it].url) }
            .take(maxPagesToRead)
            .toSet()

        if (readableIndices.isEmpty()) return@coroutineScope sources

        val fetchedByIndex = readableIndices.map { idx ->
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
        private const val MAX_PAGE_BYTES = 350 * 1024
        private const val MAX_EXCERPT_CHARS = 420
        private const val MAX_TOTAL_GROUNDING_CHARS = 2200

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
        private val STRIP_NOISE_REGEX = Regex(
            """<(script|style|noscript|svg|nav|header|footer|aside|form|iframe)\b[^>]*>.*?</\1>|<!--.*?-->""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val ARTICLE_BLOCK_REGEX = Regex(
            """<(article|main)\b[^>]*>(.*?)</\1>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val READABLE_TAG_REGEX = Regex(
            """<(h1|h2|h3|p)\b[^>]*>(.*?)</\1>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val NEWS_INTENT_REGEX = Regex(
            """\b(breaking\s+news|latest\s+news|world\s+news|top\s+news|live\s+news|news\s+today|today'?s\s+news|headlines|top\s+stories|current\s+events|what\s+happened\s+today|what'?s\s+happening|daily\s+briefing|recent\s+news|global\s+news|news\s+from|in\s+the\s+news)\b""",
            RegexOption.IGNORE_CASE
        )
        private val CONVERSATIONAL_PREFIX_REGEX = Regex(
            """^(?:please\s+|can\s+you\s+|could\s+you\s+|would\s+you\s+|provide\s+me\s+(?:with\s+)?|give\s+me\s+|tell\s+me\s+(?:about\s+)?|find\s+me\s+|search\s+(?:for\s+)?|show\s+me\s+)+""",
            RegexOption.IGNORE_CASE
        )
        private val NEWS_FILLER_REGEX = Regex(
            """\b(provide|give|tell|show|find|me|with|some|the|a|an|breaking|latest|live|real[\s-]?time|current|recent|top|world|global|international|news|headlines|stories|updates|events|from|around|across|of|in|on|about|for|today|today'?s|right|now|what|happened|is|are|happening|please|can|you|could)\b""",
            RegexOption.IGNORE_CASE
        )
        private val BOILERPLATE_REGEX = Regex(
            """^(accept\s+all|manage\s+cookies|we\s+use\s+cookies|sign\s+in|log\s+in|subscribe|advertisement|skip\s+to\s+content|all\s+rights\s+reserved|copyright\s+\d|follow\s+us|share\s+this|read\s+more)""",
            RegexOption.IGNORE_CASE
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

        internal fun extractReadableText(html: String, maxChars: Int = MAX_EXCERPT_CHARS): String {
            if (html.isBlank()) return ""
            val noNoise = STRIP_NOISE_REGEX.replace(html, " ")
            val articleCandidate = ARTICLE_BLOCK_REGEX.find(noNoise)?.groupValues?.getOrNull(2)
            val scope = if (articleCandidate != null && articleCandidate.length >= 250) {
                articleCandidate
            } else {
                noNoise
            }

            val seen = mutableSetOf<String>()
            val chunks = mutableListOf<String>()
            var totalLen = 0

            for (m in READABLE_TAG_REGEX.findAll(scope)) {
                val tag = m.groupValues[1].lowercase(Locale.US)
                val text = cleanHtml(m.groupValues[2])
                val minLen = if (tag.startsWith("h")) 20 else 45
                if (text.length < minLen) continue
                if (BOILERPLATE_REGEX.containsMatchIn(text)) continue
                val key = text.lowercase(Locale.US).take(60)
                if (!seen.add(key)) continue

                chunks += text
                totalLen += text.length + 1
                if (totalLen >= maxChars) break
            }

            return chunks.joinToString(" ").take(maxChars).trim()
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
                appendLine("Below are LIVE web pages and news articles fetched right now.")
                appendLine("INSTRUCTIONS:")
                appendLine("- Answer directly using the actual headlines, facts, and details from these fetched sources.")
                appendLine("- Do NOT just list website names or tell the user to visit news websites.")
                appendLine("- Organize key stories or findings clearly with concise bullets and cite sources inline as [1], [2], etc.")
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

                    if (src.snippet.isNotBlank() && usedChars < maxTotalContextChars) {
                        val budget = (maxTotalContextChars - usedChars).coerceAtMost(220)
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
