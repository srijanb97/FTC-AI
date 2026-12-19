package com.localside.ai.search

import java.net.URI
import java.util.Locale

enum class HostMode {
    UNKNOWN,
    HTTP_OK,
    PREFER_WEBVIEW,
    COOLDOWN_BLOCKED
}

data class CachedPage(
    val normalizedUrl: String,
    val blocks: List<SectionBlock>,
    val fetchedAtMs: Long
)

private data class HostState(
    val mode: HostMode,
    val updatedAtMs: Long,
    val cooldownUntilMs: Long = 0L
)

/**
 * Thread-safe local page LRU cache and per-host strategy memory for FTC-Search.
 *
 * - Caches extracted [SectionBlock]s per normalized URL so follow-up queries over the same
 *   pages re-rank blocks locally in milliseconds without re-fetching.
 * - Remembers which hosts serve clean Tier-1 HTML, which legitimate SPA hosts need Tier-2
 *   WebView rendering, and which hosts returned bot challenges/403/paywalls (enforcing a
 *   cooldown so FTC-AI skips blocked hosts immediately instead of retrying them).
 */
class SearchHostMemory(
    private val maxCachedPages: Int = 64,
    private val pageCacheTtlMs: Long = 20L * 60L * 1000L,
    private val blockedCooldownMs: Long = 30L * 60L * 1000L,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private val pageCache = object : LinkedHashMap<String, CachedPage>(maxCachedPages + 4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedPage>?): Boolean {
            return size > maxCachedPages
        }
    }
    private val hostStates = mutableMapOf<String, HostState>()

    fun getCachedPage(url: String): CachedPage? = synchronized(lock) {
        val key = normalizeUrl(url)
        val entry = pageCache[key] ?: return null
        if (clock() - entry.fetchedAtMs > pageCacheTtlMs) {
            pageCache.remove(key)
            return null
        }
        entry
    }

    fun putCachedPage(url: String, blocks: List<SectionBlock>) {
        if (blocks.isEmpty()) return
        synchronized(lock) {
            val key = normalizeUrl(url)
            pageCache[key] = CachedPage(
                normalizedUrl = key,
                blocks = blocks,
                fetchedAtMs = clock()
            )
        }
    }

    fun getHostMode(host: String): HostMode = synchronized(lock) {
        val normalizedHost = normalizeHost(host)
        val state = hostStates[normalizedHost] ?: return HostMode.UNKNOWN
        if (state.mode == HostMode.COOLDOWN_BLOCKED && clock() >= state.cooldownUntilMs) {
            hostStates.remove(normalizedHost)
            return HostMode.UNKNOWN
        }
        state.mode
    }

    fun isHostBlocked(host: String): Boolean = getHostMode(host) == HostMode.COOLDOWN_BLOCKED

    fun recordHttpSuccess(host: String) = synchronized(lock) {
        val normalizedHost = normalizeHost(host)
        hostStates[normalizedHost] = HostState(
            mode = HostMode.HTTP_OK,
            updatedAtMs = clock()
        )
    }

    fun recordPreferWebView(host: String) = synchronized(lock) {
        val normalizedHost = normalizeHost(host)
        hostStates[normalizedHost] = HostState(
            mode = HostMode.PREFER_WEBVIEW,
            updatedAtMs = clock()
        )
    }

    fun recordBlocked(host: String) = synchronized(lock) {
        val normalizedHost = normalizeHost(host)
        val now = clock()
        hostStates[normalizedHost] = HostState(
            mode = HostMode.COOLDOWN_BLOCKED,
            updatedAtMs = now,
            cooldownUntilMs = now + blockedCooldownMs
        )
    }

    fun clear() = synchronized(lock) {
        pageCache.clear()
        hostStates.clear()
    }

    companion object {
        private val TRACKING_PARAMS = setOf(
            "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content",
            "fbclid", "gclid", "mc_cid", "mc_eid", "ref", "ref_src"
        )

        fun normalizeHost(hostOrUrl: String): String {
            val lower = hostOrUrl.trim().lowercase(Locale.US)
            val parsedHost = if (lower.startsWith("http://") || lower.startsWith("https://")) {
                runCatching { URI(lower).host }.getOrNull() ?: lower
            } else {
                lower
            }
            return parsedHost.removePrefix("www.")
        }

        fun normalizeUrl(rawUrl: String): String {
            return runCatching {
                val uri = URI(rawUrl.trim())
                val scheme = (uri.scheme ?: "https").lowercase(Locale.US)
                val host = (uri.host ?: "").lowercase(Locale.US).removePrefix("www.")
                val path = (uri.rawPath ?: "").trimEnd('/')
                val filteredQuery = uri.rawQuery
                    ?.split('&')
                    ?.filter { param ->
                        val key = param.substringBefore('=').lowercase(Locale.US)
                        key.isNotBlank() && key !in TRACKING_PARAMS
                    }
                    ?.sorted()
                    ?.joinToString("&")
                    .orEmpty()
                buildString {
                    append(scheme).append("://").append(host).append(path)
                    if (filteredQuery.isNotBlank()) {
                        append('?').append(filteredQuery)
                    }
                }
            }.getOrElse {
                rawUrl.trim().substringBefore('#').trimEnd('/').lowercase(Locale.US)
            }
        }
    }
}
