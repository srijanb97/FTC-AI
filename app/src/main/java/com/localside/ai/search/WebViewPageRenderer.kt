package com.localside.ai.search

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed class WebViewRenderResult {
    data class RenderedHtml(val html: String) : WebViewRenderResult()
    data object BlockedOrChallenge : WebViewRenderResult()
    data object Unavailable : WebViewRenderResult()
}

/**
 * Sandboxed, ephemeral off-screen Android WebView renderer used ONLY as Tier-2 fallback
 * for legitimate JavaScript-rendered SPA pages (e.g., React/Next/Vite documentation or travel
 * guides whose Tier-1 HTML body was an empty JS shell).
 *
 * Safety & platform boundaries:
 * - Never clicks, solves, or bypasses CAPTCHAs, bot challenges, login walls, or paywalls.
 * - Immediately re-classifies the rendered DOM via [HtmlBlockExtractor.classifyPageResponse] and
 *   returns [WebViewRenderResult.BlockedOrChallenge] if any challenge/gate appears.
 * - Images, file access, content access, and third-party cookies are disabled.
 * - Always destroys the WebView cleanly in `finally`.
 */
class WebViewPageRenderer(context: Context) {
    private val appContext = context.applicationContext
    private val renderMutex = Mutex()

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun renderSpaPage(
        url: String,
        timeoutMs: Long = 4_500L,
        settleDelayMs: Long = 700L
    ): WebViewRenderResult = renderMutex.withLock {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return@withLock WebViewRenderResult.Unavailable
        }

        withContext(Dispatchers.Main) {
            var webView: WebView? = null
            try {
                val wv = WebView(appContext)
                webView = wv
                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    loadsImagesAutomatically = false
                    blockNetworkImage = true
                    allowFileAccess = false
                    allowContentAccess = false
                    cacheMode = WebSettings.LOAD_DEFAULT
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    mediaPlaybackRequiresUserGesture = true
                }
                runCatching {
                    CookieManager.getInstance().setAcceptThirdPartyCookies(wv, false)
                }

                val pageLoaded = CompletableDeferred<Boolean>()
                wv.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                        if (!pageLoaded.isCompleted) {
                            pageLoaded.complete(true)
                        }
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?
                    ) {
                        if (request?.isForMainFrame == true && !pageLoaded.isCompleted) {
                            pageLoaded.complete(false)
                        }
                    }
                }

                wv.loadUrl(url)
                val loadedOk = withTimeoutOrNull(timeoutMs) { pageLoaded.await() } ?: false
                if (!loadedOk) {
                    return@withContext WebViewRenderResult.Unavailable
                }

                delay(settleDelayMs)

                val htmlDeferred = CompletableDeferred<String>()
                wv.evaluateJavascript(
                    "(function(){ return document.documentElement ? document.documentElement.outerHTML : ''; })();"
                ) { rawJsString ->
                    if (!htmlDeferred.isCompleted) {
                        htmlDeferred.complete(decodeJsString(rawJsString.orEmpty()))
                    }
                }

                val renderedHtml = withTimeoutOrNull(1_500L) { htmlDeferred.await() }.orEmpty()
                if (renderedHtml.isBlank()) {
                    return@withContext WebViewRenderResult.Unavailable
                }

                val classification = HtmlBlockExtractor.classifyPageResponse(
                    httpCode = 200,
                    rawHtml = renderedHtml
                )
                when (classification) {
                    PageClassification.BLOCKED_OR_CHALLENGE -> WebViewRenderResult.BlockedOrChallenge
                    PageClassification.CONTENT_OK -> WebViewRenderResult.RenderedHtml(renderedHtml)
                    else -> WebViewRenderResult.Unavailable
                }
            } catch (_: Throwable) {
                WebViewRenderResult.Unavailable
            } finally {
                runCatching {
                    webView?.stopLoading()
                    webView?.loadUrl("about:blank")
                    webView?.clearHistory()
                    webView?.removeAllViews()
                    webView?.destroy()
                }
            }
        }
    }

    companion object {
        internal fun decodeJsString(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed == "null" || trimmed.isEmpty()) return ""
            val unwrapped = if (trimmed.length >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
                trimmed.substring(1, trimmed.length - 1)
            } else {
                trimmed
            }
            val sb = StringBuilder(unwrapped.length)
            var i = 0
            while (i < unwrapped.length) {
                val c = unwrapped[i]
                if (c == '\\' && i + 1 < unwrapped.length) {
                    when (val next = unwrapped[i + 1]) {
                        'n' -> { sb.append('\n'); i += 2 }
                        'r' -> { sb.append('\r'); i += 2 }
                        't' -> { sb.append('\t'); i += 2 }
                        '"' -> { sb.append('"'); i += 2 }
                        '\\' -> { sb.append('\\'); i += 2 }
                        '/' -> { sb.append('/'); i += 2 }
                        'u' -> {
                            if (i + 5 < unwrapped.length) {
                                val hex = unwrapped.substring(i + 2, i + 6)
                                val code = hex.toIntOrNull(16)
                                if (code != null) {
                                    sb.append(code.toChar())
                                    i += 6
                                } else {
                                    sb.append(c); i++
                                }
                            } else {
                                sb.append(c); i++
                            }
                        }
                        else -> { sb.append(next); i += 2 }
                    }
                } else {
                    sb.append(c)
                    i++
                }
            }
            return sb.toString()
        }
    }
}
