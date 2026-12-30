package com.localside.ai.search

import java.util.Locale
import kotlin.math.ln
import org.json.JSONArray
import org.json.JSONObject

/**
 * A structured content block extracted from an HTML document, annotated with its nearest
 * section heading breadcrumb so on-device LLMs receive coherent, labeled context.
 */
data class SectionBlock(
    val heading: String,
    val text: String,
    val isStructured: Boolean = false,
    val order: Int = 0
)

/**
 * Result of inspecting an HTTP/HTML page response to decide whether Tier-1 text is usable,
 * whether a legitimate SPA shell can be rendered cleanly in Tier-2, or whether the site
 * requires login / shows a bot challenge / paywall (in which case we strictly stop and skip).
 */
enum class PageClassification {
    CONTENT_OK,
    JS_SHELL,
    BLOCKED_OR_CHALLENGE,
    EMPTY
}

/**
 * DonSift-inspired structured HTML block extractor + offline BM25+ query-focused passage ranker.
 *
 * Designed specifically for mobile on-device LLMs (2K–8K context):
 * - Extracts structured JSON-LD entities (restaurants, museums, FAQs, recipes, item lists),
 *   HTML tables, `<pre><code>` blocks, headings, paragraphs, and list items under section headings.
 * - Scores blocks against the user's query with BM25+ + heading/phrase/structure boosts so
 *   relevant sections mid-page win over generic webpage introductions.
 * - Strictly classifies bot challenges, CAPTCHAs, paywalls, and login walls as
 *   [PageClassification.BLOCKED_OR_CHALLENGE] so the fetcher never retries or bypasses them.
 */
object HtmlBlockExtractor {

    private val JSON_LD_REGEX = Regex(
        """<script[^>]*type=["']application/ld\+json["'][^>]*>(.*?)</script>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val STRIP_NOISE_REGEX = Regex(
        """<(script|style|noscript|svg|nav|header|footer|aside|form|iframe|template)\b[^>]*>.*?</\1>|<!--.*?-->""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val ARTICLE_BLOCK_REGEX = Regex(
        """<(article|main)\b[^>]*>(.*?)</\1>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val BLOCK_ELEMENT_REGEX = Regex(
        """<(h1|h2|h3|h4|p|li|dd|pre|table)\b[^>]*>(.*?)</\1>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val TABLE_ROW_REGEX = Regex(
        """<tr\b[^>]*>(.*?)</tr>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val TABLE_CELL_REGEX = Regex(
        """<(th|td)\b[^>]*>(.*?)</\1>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val BOILERPLATE_REGEX = Regex(
        """^(accept\s+all|manage\s+cookies|we\s+use\s+cookies|sign\s+in|log\s+in|subscribe|advertisement|skip\s+to\s+content|all\s+rights\s+reserved|copyright\s+\d|follow\s+us|share\s+this|read\s+more|privacy\s+policy|terms\s+of\s+use|cookie\s+policy|cookie\s+settings|consent\s+preferences)""",
        RegexOption.IGNORE_CASE
    )
    private val META_TAG_REGEX = Regex(
        """<meta\b[^>]{1,600}>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val META_CONTENT_REGEX = Regex(
        """\bcontent\s*=\s*["']([^"']{8,600})["']""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Extracts a clean high-signal lead image URL (`og:image` or `twitter:image`) from raw HTML
     * while filtering out favicons, tiny SVG badges, and tracking pixels.
     */
    fun extractLeadImageUrl(rawHtml: String): String {
        if (rawHtml.isBlank()) return ""
        val headSlice = rawHtml.take(28_000)
        var fallbackTwitter = ""
        for (match in META_TAG_REGEX.findAll(headSlice)) {
            val tag = match.value
            val lower = tag.lowercase(Locale.US)
            val isOgImage = lower.contains("property=\"og:image\"") ||
                lower.contains("property='og:image'") ||
                lower.contains("name=\"og:image\"") ||
                lower.contains("name='og:image'")
            val isTwitterImage = !isOgImage && (
                lower.contains("name=\"twitter:image\"") ||
                    lower.contains("name='twitter:image'") ||
                    lower.contains("property=\"twitter:image\"")
                )
            if (!isOgImage && !isTwitterImage) continue

            val rawUrl = META_CONTENT_REGEX.find(tag)?.groupValues?.get(1)?.trim().orEmpty()
                .replace("&amp;", "&")
            if (!isUsableCardImageUrl(rawUrl)) continue
            if (isOgImage) return rawUrl
            if (fallbackTwitter.isEmpty()) fallbackTwitter = rawUrl
        }
        return fallbackTwitter
    }

    internal fun isUsableCardImageUrl(url: String): Boolean {
        if (!url.startsWith("https://", ignoreCase = true) && !url.startsWith("http://", ignoreCase = true)) {
            return false
        }
        val lower = url.lowercase(Locale.US)
        if (lower.endsWith(".svg") || lower.contains(".svg?") ||
            lower.endsWith(".ico") || lower.contains("favicon") ||
            lower.contains("logo-default") || lower.contains("pixel.") ||
            lower.contains("1x1") || lower.contains("spacer.")
        ) {
            return false
        }
        return true
    }

    private val CHALLENGE_OR_BLOCK_MARKERS = listOf(
        "cf-browser-verification",
        "cf-challenge",
        "challenges.cloudflare.com",
        "cdn-cgi/challenge-platform",
        "just a moment...",
        "checking your browser before accessing",
        "attention required! | cloudflare",
        "g-recaptcha",
        "h-captcha",
        "hcaptcha.com",
        "cf-turnstile",
        "verify you are human",
        "are you a robot",
        "bot detection",
        "px-captcha",
        "datadome",
        "access denied",
        "enable cookies to continue",
        "please sign in to continue",
        "log in to continue reading",
        "subscribe to continue reading",
        "create a free account to continue"
    )

    private val JS_SPA_MARKERS = listOf(
        "id=\"root\"",
        "id='root'",
        "id=\"app\"",
        "id='app'",
        "id=\"__next\"",
        "id=\"__nuxt\"",
        "data-reactroot",
        "ng-app",
        "__next_data__",
        "__nuxt__",
        "you need to enable javascript",
        "please enable javascript",
        "javascript is required to view",
        "this app works best with javascript"
    )

    private val STOP_WORDS = setOf(
        "a", "an", "and", "are", "as", "at", "be", "been", "being", "by", "can", "could",
        "did", "do", "does", "for", "from", "get", "give", "had", "has", "have", "how",
        "i", "if", "in", "into", "is", "it", "its", "just", "like", "me", "more", "most",
        "my", "no", "not", "of", "on", "or", "our", "out", "please", "provide", "show",
        "some", "tell", "than", "that", "the", "their", "them", "then", "there", "these",
        "they", "this", "those", "to", "too", "up", "us", "very", "was", "we", "were",
        "what", "when", "where", "which", "who", "why", "will", "with", "would", "you", "your"
    )

    /**
     * Classifies an HTTP/HTML page response.
     * Any CAPTCHA, bot verification, login wall, paywall, or 401/403/429 status is strictly
     * labeled [PageClassification.BLOCKED_OR_CHALLENGE] and must never be bypassed.
     */
    fun classifyPageResponse(
        httpCode: Int,
        rawHtml: String,
        extractedText: String = extractBlocks(rawHtml).joinToString(" ") { it.text }
    ): PageClassification {
        if (httpCode == 401 || httpCode == 403 || httpCode == 429 || httpCode == 451) {
            return PageClassification.BLOCKED_OR_CHALLENGE
        }

        val lowerHtml = rawHtml.take(80_000).lowercase(Locale.US)
        val hasChallengeMarker = CHALLENGE_OR_BLOCK_MARKERS.any { lowerHtml.contains(it) }
        if (hasChallengeMarker && extractedText.length < 400) {
            return PageClassification.BLOCKED_OR_CHALLENGE
        }

        if (extractedText.length >= 200) {
            return PageClassification.CONTENT_OK
        }

        if (httpCode in 200..299 && rawHtml.length >= 200) {
            val hasSpaMarker = JS_SPA_MARKERS.any { lowerHtml.contains(it) }
            val scriptCount = Regex("<script\\b", RegexOption.IGNORE_CASE).findAll(lowerHtml).take(4).count()
            if (hasSpaMarker || (scriptCount >= 2 && extractedText.length < 140)) {
                return PageClassification.JS_SHELL
            }
        }

        return if (extractedText.length >= 60) PageClassification.CONTENT_OK else PageClassification.EMPTY
    }

    /**
     * Extracts structured, heading-annotated blocks from raw HTML.
     */
    fun extractBlocks(html: String): List<SectionBlock> {
        if (html.isBlank()) return emptyList()

        val blocks = mutableListOf<SectionBlock>()
        val seenKeys = mutableSetOf<String>()
        var order = 0

        fun addBlock(heading: String, rawText: String, isStructured: Boolean) {
            val clean = rawText.replace(Regex("\\s+"), " ").trim()
            if (clean.length < 18) return
            if (BOILERPLATE_REGEX.containsMatchIn(clean)) return
            val key = clean.lowercase(Locale.US).take(72)
            if (!seenKeys.add(key)) return
            blocks += SectionBlock(
                heading = heading.trim(),
                text = clean,
                isStructured = isStructured,
                order = order++
            )
        }

        // 1. Structured JSON-LD entities (Restaurant, Museum, TouristAttraction, ItemList, FAQPage, HowTo, Recipe)
        for (m in JSON_LD_REGEX.findAll(html)) {
            if (blocks.size >= 18) break
            val rawJson = m.groupValues[1].trim()
            extractJsonLdEntries(rawJson).forEach { (section, entry) ->
                addBlock(section, entry, isStructured = true)
            }
        }

        // 2. Main content scope (prefer <article> or <main> if substantial)
        val noNoise = STRIP_NOISE_REGEX.replace(html, " ")
        val articleCandidate = ARTICLE_BLOCK_REGEX.find(noNoise)?.groupValues?.getOrNull(2)
        val scope = if (articleCandidate != null && articleCandidate.length >= 260) {
            articleCandidate
        } else {
            noNoise
        }

        var currentHeading = ""
        for (m in BLOCK_ELEMENT_REGEX.findAll(scope)) {
            if (blocks.size >= 120) break
            val tag = m.groupValues[1].lowercase(Locale.US)
            val inner = m.groupValues[2]

            when (tag) {
                "h1", "h2", "h3", "h4" -> {
                    val headingText = cleanHtml(inner).take(90)
                    if (headingText.length >= 3 && !BOILERPLATE_REGEX.containsMatchIn(headingText)) {
                        currentHeading = headingText
                        if (headingText.length >= 16) {
                            addBlock(headingText, headingText, isStructured = false)
                        }
                    }
                }
                "table" -> {
                    val tableText = extractTableSummary(inner)
                    if (tableText.length >= 24) {
                        addBlock(currentHeading.ifBlank { "Table" }, tableText, isStructured = true)
                    }
                }
                "pre" -> {
                    val codeText = cleanCodeBlock(inner)
                    if (codeText.length >= 20) {
                        addBlock(currentHeading.ifBlank { "Code" }, codeText.take(360), isStructured = true)
                    }
                }
                "li", "dd" -> {
                    val itemText = cleanHtml(inner)
                    if (itemText.length >= 22) {
                        addBlock(currentHeading, itemText, isStructured = true)
                    }
                }
                "p" -> {
                    val paraText = cleanHtml(inner)
                    if (paraText.length >= 38) {
                        addBlock(currentHeading, paraText, isStructured = false)
                    }
                }
            }
        }

        return blocks
    }

    /**
     * Selects the highest-signal passages for [query] using offline BM25+ scoring across
     * extracted [SectionBlock]s, returning them in natural reading order with `[Heading]` labels.
     */
    fun extractFocusedPassages(
        html: String,
        query: String,
        maxChars: Int = 950
    ): String {
        val blocks = extractBlocks(html)
        return selectFocusedPassages(blocks, query, maxChars)
    }

    fun selectFocusedPassages(
        blocks: List<SectionBlock>,
        query: String,
        maxChars: Int = 950
    ): String {
        if (blocks.isEmpty()) return ""

        val queryTokens = tokenize(query)
        if (queryTokens.isEmpty()) {
            return formatSelectedBlocks(blocks, maxChars)
        }

        val queryBigrams = queryTokens.zipWithNext { a, b -> "$a $b" }.toSet()
        val blockTokens = blocks.map { tokenize("${it.heading} ${it.text}") }
        val avgDocLen = blockTokens.map { it.size }.average().coerceAtLeast(1.0)
        val nDocs = blocks.size.toDouble()

        // Document frequency per query token
        val dfMap = mutableMapOf<String, Int>()
        for (qt in queryTokens.toSet()) {
            dfMap[qt] = blockTokens.count { toks -> toks.contains(qt) }
        }

        val k1 = 1.2
        val b = 0.75
        val delta = 0.5

        val scored = blocks.mapIndexed { idx, block ->
            val toks = blockTokens[idx]
            val docLen = toks.size.coerceAtLeast(1).toDouble()
            val tfMap = toks.groupingBy { it }.eachCount()
            val headingLower = block.heading.lowercase(Locale.US)
            val combinedLower = "${block.heading} ${block.text}".lowercase(Locale.US)

            var bm25 = 0.0
            var matchedTerms = 0
            for (qt in queryTokens.toSet()) {
                val tf = tfMap[qt]?.toDouble() ?: 0.0
                if (tf > 0.0) {
                    matchedTerms++
                    val df = (dfMap[qt] ?: 0).toDouble()
                    val idf = ln(1.0 + (nDocs - df + 0.5) / (df + 0.5))
                    val tfNorm = ((tf * (k1 + 1.0)) / (tf + k1 * (1.0 - b + b * (docLen / avgDocLen)))) + delta
                    bm25 += idf * tfNorm
                }
                if (headingLower.contains(qt)) {
                    bm25 += 0.9
                }
            }

            // Phrase (bigram) match boost
            for (bg in queryBigrams) {
                if (combinedLower.contains(bg)) {
                    bm25 += 1.4
                }
            }

            // Structured entities (JSON-LD, lists, tables, code) carry high concrete fact density
            if (block.isStructured && matchedTerms > 0) {
                bm25 += 0.65
            }

            // Slight preference for multi-term coverage over repeating a single word
            val coverageBonus = if (queryTokens.size >= 2 && matchedTerms >= 2) {
                matchedTerms.toDouble() / queryTokens.toSet().size
            } else {
                0.0
            }

            ScoredBlock(block = block, score = bm25 + coverageBonus, matchedTerms = matchedTerms)
        }

        val anyMatched = scored.any { it.matchedTerms > 0 }
        if (!anyMatched) {
            return formatSelectedBlocks(blocks, maxChars)
        }

        // Pick top-scoring blocks up to maxChars budget
        val chosen = mutableListOf<SectionBlock>()
        var usedChars = 0
        for (sb in scored.sortedByDescending { it.score }) {
            if (sb.matchedTerms == 0 && usedChars >= (maxChars * 0.65).toInt()) break
            val formattedLen = sb.block.text.length + sb.block.heading.length + 6
            if (usedChars + formattedLen > maxChars && chosen.isNotEmpty()) {
                if (maxChars - usedChars < 90) break
                chosen += sb.block.copy(text = sb.block.text.take((maxChars - usedChars - 16).coerceAtLeast(60)))
                break
            }
            chosen += sb.block
            usedChars += formattedLen
            if (usedChars >= maxChars) break
        }

        // Restore natural document order so the LLM reads coherent sections top-to-bottom
        return formatSelectedBlocks(chosen.sortedBy { it.order }, maxChars)
    }

    private fun formatSelectedBlocks(blocks: List<SectionBlock>, maxChars: Int): String {
        val sb = StringBuilder()
        var lastHeading = ""
        for (block in blocks) {
            if (sb.length >= maxChars) break
            val prefix = if (block.heading.isNotBlank() &&
                !block.heading.equals(lastHeading, ignoreCase = true) &&
                !block.text.equals(block.heading, ignoreCase = true)
            ) {
                lastHeading = block.heading
                "[${block.heading}] "
            } else {
                ""
            }
            val piece = "$prefix${block.text}"
            if (sb.isNotEmpty()) sb.append(" ")
            val remaining = maxChars - sb.length
            if (remaining <= 20) break
            sb.append(piece.take(remaining))
        }
        return sb.toString().trim().take(maxChars)
    }

    private fun extractTableSummary(tableHtml: String): String {
        val rows = mutableListOf<String>()
        for (rowMatch in TABLE_ROW_REGEX.findAll(tableHtml).take(8)) {
            val cells = TABLE_CELL_REGEX.findAll(rowMatch.groupValues[1])
                .map { cleanHtml(it.groupValues[2]).take(60) }
                .filter { it.isNotBlank() }
                .toList()
            if (cells.size >= 2) {
                rows += cells.joinToString(" | ")
            }
        }
        return rows.joinToString("; ").take(420)
    }

    private fun cleanCodeBlock(rawPreHtml: String): String {
        return rawPreHtml
            .replace(Regex("<[^>]+>"), "")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace(Regex("[ \\t]+"), " ")
            .replace(Regex("\\n{2,}"), "\n")
            .trim()
    }

    private fun extractJsonLdEntries(rawJson: String): List<Pair<String, String>> {
        if (rawJson.isBlank() || rawJson.length > 100_000) return emptyList()
        val results = mutableListOf<Pair<String, String>>()

        fun inspectObj(obj: JSONObject) {
            val type = obj.opt("@type")?.toString().orEmpty().lowercase(Locale.US)
            when {
                type.contains("itemlist") -> {
                    val elements = obj.optJSONArray("itemListElement")
                    if (elements != null) {
                        for (i in 0 until minOf(elements.length(), 12)) {
                            val elem = elements.optJSONObject(i) ?: continue
                            val item = elem.optJSONObject("item") ?: elem
                            val name = cleanHtml(item.optString("name"))
                            val desc = cleanHtml(item.optString("description")).take(130)
                            if (name.length >= 3) {
                                results += "List" to (if (desc.isNotBlank()) "$name — $desc" else name)
                            }
                        }
                    }
                }
                type.contains("faqpage") -> {
                    val mainEntity = obj.optJSONArray("mainEntity")
                    if (mainEntity != null) {
                        for (i in 0 until minOf(mainEntity.length(), 6)) {
                            val qObj = mainEntity.optJSONObject(i) ?: continue
                            val q = cleanHtml(qObj.optString("name"))
                            val a = cleanHtml(qObj.optJSONObject("acceptedAnswer")?.optString("text").orEmpty()).take(180)
                            if (q.length >= 6 && a.length >= 12) {
                                results += "FAQ" to "$q: $a"
                            }
                        }
                    }
                }
                type.contains("howto") || type.contains("recipe") -> {
                    val title = cleanHtml(obj.optString("name")).ifBlank { "Guide" }
                    val steps = obj.optJSONArray("step") ?: obj.optJSONArray("recipeInstructions")
                    if (steps != null) {
                        val stepTexts = mutableListOf<String>()
                        for (i in 0 until minOf(steps.length(), 6)) {
                            val sObj = steps.optJSONObject(i)
                            val sText = if (sObj != null) cleanHtml(sObj.optString("text")) else cleanHtml(steps.optString(i))
                            if (sText.length >= 10) stepTexts += sText.take(120)
                        }
                        if (stepTexts.isNotEmpty()) {
                            results += title to stepTexts.joinToString(" -> ")
                        }
                    }
                }
                type.contains("restaurant") ||
                    type.contains("foodestablishment") ||
                    type.contains("museum") ||
                    type.contains("touristattraction") ||
                    type.contains("place") -> {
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
                        results += "Place" to (if (details.isNotBlank()) "$name ($details)" else name)
                    }
                }
            }
            obj.optJSONArray("@graph")?.let { graph ->
                for (i in 0 until minOf(graph.length(), 14)) {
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

        // Pure-Kotlin regex fallback for JVM unit tests (where org.json is an Android stub) or malformed JSON-LD
        if (!parsedOk || results.isEmpty()) {
            val lower = rawJson.lowercase(Locale.US)
            if (lower.contains("itemlist") ||
                lower.contains("restaurant") ||
                lower.contains("foodestablishment") ||
                lower.contains("museum") ||
                lower.contains("touristattraction") ||
                lower.contains("place") ||
                lower.contains("faqpage")
            ) {
                val pairRegex = Regex(
                    """"name"\s*:\s*"([^"]{3,90})"(?:[^{}]{0,220}?"(?:description|text)"\s*:\s*"([^"]{8,180})")?"""
                )
                for (m in pairRegex.findAll(rawJson).take(10)) {
                    val name = cleanHtml(m.groupValues[1])
                    val desc = cleanHtml(m.groupValues[2]).take(130)
                    if (name.length >= 3) {
                        results += "Structured" to (if (desc.isNotBlank()) "$name — $desc" else name)
                    }
                }
            }
        }

        return results
    }

    internal fun tokenize(text: String): List<String> {
        return text.lowercase(Locale.US)
            .split(Regex("[^a-z0-9+#.-]+"))
            .map { it.trim('.', '-', '+') }
            .filter { it.length >= 2 && it !in STOP_WORDS }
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

    private data class ScoredBlock(
        val block: SectionBlock,
        val score: Double,
        val matchedTerms: Int
    )
}
