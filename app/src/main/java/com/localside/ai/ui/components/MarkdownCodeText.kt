package com.localside.ai.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localside.ai.engine.LocalInferenceEngine
import com.localside.ai.search.WebSource
import com.localside.ai.ui.theme.CodeBgDark
import com.localside.ai.ui.theme.CodeBgLight
import com.localside.ai.ui.theme.CodeBorderDark
import com.localside.ai.ui.theme.CodeBorderLight
import com.localside.ai.ui.theme.CodeHeaderDark
import com.localside.ai.ui.theme.CodeHeaderLight
import com.localside.ai.ui.theme.CodeTextDark
import com.localside.ai.ui.theme.CodeTextLight
import com.localside.ai.ui.theme.GoogleSansCodeFamily
import kotlinx.coroutines.delay

sealed interface ContentSegment {
    data class Thought(val text: String) : ContentSegment
    data class Prose(val text: String) : ContentSegment
    data class MathBlock(val latex: String) : ContentSegment
    data class CodeBlock(val language: String, val code: String) : ContentSegment
}

object MarkdownSegmentParser {
    private val HEADING_LINE_REGEX = Regex("""^\s*(?:#{1,6}\s+|#{2,6}\s*)(.*?)\s*#*\s*$""")
    private val BARE_HASH_PREFIX_REGEX = Regex("""^\s*#{1,6}\s*$""")
    private val HORIZONTAL_RULE_REGEX = Regex("""^\s*([-*_])\s*\1\s*\1[\s\-*_]*$""")
    private val BULLET_LINE_REGEX = Regex("""^(\s*)[*+-]\s+(.*)$""")
    private val BLOCKQUOTE_PREFIX_REGEX = Regex("""^\s*>\s?""")
    private val MULTI_HASH_REGEX = Regex("""#{2,}\s*""")
    private val MARKDOWN_LINK_AT_START_REGEX = Regex("""^\[([^\[\]\n]{1,120})]\((https?://[^\s)\n]+)\)""")
    private val CITATION_AT_START_REGEX = Regex("""^\[(\d+(?:\s*,\s*\d+)*)]""")
    private val BARE_URL_AT_START_REGEX = Regex("""^(https?://[^\s<>()\[\]"']+)""")
    private val TRAILING_URL_PUNCT = setOf('.', ',', ';', ':', '!', '?', ')', ']')

    fun stripThinking(raw: String): String {
        val (_, answer) = LocalInferenceEngine.splitThoughtAndAnswer("", raw)
        return toCleanPlainText(answer).trim()
    }

    /**
     * Converts raw markdown prose (outside fenced code blocks) into clean readable plain text
     * with zero raw `**`, `__`, `#`, or raw LaTeX markers — safe both during live streaming and on copy.
     */
    fun toCleanPlainText(raw: String): String {
        if (raw.isEmpty()) return ""
        val segments = parse(raw)
        return buildString {
            segments.forEachIndexed { idx, seg ->
                if (idx > 0) append("\n\n")
                when (seg) {
                    is ContentSegment.Thought -> Unit
                    is ContentSegment.CodeBlock -> append(seg.code)
                    is ContentSegment.MathBlock -> append(LatexMathParser.toPlainUnicode(seg.latex))
                    is ContentSegment.Prose -> append(formatCleanProse(seg.text).text)
                }
            }
        }.trim()
    }

    fun cleanProsePlain(rawProse: String): String = formatCleanProse(rawProse).text

    fun parse(raw: String): List<ContentSegment> {
        if (raw.isEmpty()) return emptyList()
        val segments = mutableListOf<ContentSegment>()

        val (thoughtText, remainder) = LocalInferenceEngine.splitThoughtAndAnswer("", raw)
        if (thoughtText.isNotEmpty()) {
            segments += ContentSegment.Thought(thoughtText)
        }
        if (remainder.isBlank()) {
            return segments
        }

        val normalizedRemainder = CodeBlockNormalizer.normalizeCodeFences(remainder)
        val lines = normalizedRemainder.lines()
        val proseBuffer = StringBuilder()
        val codeBuffer = StringBuilder()
        val mathBuffer = StringBuilder()
        var inCode = false
        var codeLang = ""
        var inMathBlock = false
        var mathCloseDelim = "$$"

        fun flushProse() {
            val text = proseBuffer.toString().trim('\n')
            if (text.isNotBlank()) {
                segments += ContentSegment.Prose(text)
            }
            proseBuffer.clear()
        }

        fun flushCode() {
            segments += ContentSegment.CodeBlock(
                language = codeLang.ifBlank { "code" },
                code = codeBuffer.toString().trimEnd('\n')
            )
            codeBuffer.clear()
            codeLang = ""
        }

        fun flushMath() {
            val latex = mathBuffer.toString().trim()
            if (latex.isNotEmpty()) {
                segments += ContentSegment.MathBlock(latex)
            }
            mathBuffer.clear()
        }

        for (line in lines) {
            val trimmed = line.trim()
            val trimmedStart = line.trimStart()

            if (!inMathBlock && trimmedStart.startsWith("```")) {
                if (!inCode) {
                    flushProse()
                    inCode = true
                    codeLang = trimmedStart.removePrefix("```").trim()
                } else {
                    flushCode()
                    inCode = false
                }
                continue
            }

            if (inCode) {
                codeBuffer.append(line).append('\n')
                continue
            }

            if (inMathBlock) {
                val closeIdx = line.indexOf(mathCloseDelim)
                if (closeIdx >= 0) {
                    val before = line.substring(0, closeIdx)
                    if (before.isNotBlank()) {
                        mathBuffer.append(before).append('\n')
                    }
                    flushMath()
                    inMathBlock = false
                    val after = line.substring(closeIdx + mathCloseDelim.length).trim()
                    if (after.isNotEmpty()) {
                        proseBuffer.append(after).append('\n')
                    }
                } else {
                    mathBuffer.append(line).append('\n')
                }
                continue
            }

            // Single-line display math: $$...$$
            if (trimmed.startsWith("$$") && trimmed.endsWith("$$") && trimmed.length > 4) {
                flushProse()
                val inner = trimmed.removePrefix("$$").removeSuffix("$$").trim()
                if (inner.isNotEmpty()) {
                    segments += ContentSegment.MathBlock(inner)
                }
                continue
            }

            // Single-line display math: \[...\]
            if (trimmed.startsWith("\\[") && trimmed.endsWith("\\]") && trimmed.length > 4) {
                flushProse()
                val inner = trimmed.removePrefix("\\[").removeSuffix("\\]").trim()
                if (inner.isNotEmpty()) {
                    segments += ContentSegment.MathBlock(inner)
                }
                continue
            }

            // Multi-line display math start: $$ ... (or bare $$)
            if (trimmed.startsWith("$$")) {
                flushProse()
                inMathBlock = true
                mathCloseDelim = "$$"
                val firstBody = trimmed.removePrefix("$$").trim()
                if (firstBody.isNotEmpty()) {
                    mathBuffer.append(firstBody).append('\n')
                }
                continue
            }

            // Multi-line display math start: \[ ... (or bare \[)
            if (trimmed.startsWith("\\[")) {
                flushProse()
                inMathBlock = true
                mathCloseDelim = "\\]"
                val firstBody = trimmed.removePrefix("\\[").trim()
                if (firstBody.isNotEmpty()) {
                    mathBuffer.append(firstBody).append('\n')
                }
                continue
            }

            proseBuffer.append(line).append('\n')
        }

        when {
            inCode -> flushCode()
            inMathBlock -> flushMath()
            else -> flushProse()
        }
        return segments
    }

    /**
     * Renders prose into an [AnnotatedString] with clean typography, zero raw markdown symbols,
     * and clickable [LinkAnnotation.Url] links for:
     * - Inline web search citations `[1]`, `[2]`, `[1, 2]` (ONLY when [sources] is non-empty)
     * - Markdown links `[Title](https://...)`
     * - Bare `https://...` / `http://...` URLs
     */
    internal fun formatCleanProse(
        input: String,
        sources: List<WebSource> = emptyList(),
        linkColor: Color = Color(0xFF2563EB),
        linkListener: LinkInteractionListener? = null
    ): AnnotatedString = buildAnnotatedString {
        val rawLines = input.lines()
        var firstEmitted = true

        for (rawLine in rawLines) {
            // Skip bare streaming '#' prefix or markdown horizontal rules (--- / ***)
            if (BARE_HASH_PREFIX_REGEX.matches(rawLine) || HORIZONTAL_RULE_REGEX.matches(rawLine)) {
                continue
            }

            if (!firstEmitted) {
                append('\n')
            }
            firstEmitted = false

            val dequoted = BLOCKQUOTE_PREFIX_REGEX.replace(rawLine, "")
            val headingMatch = HEADING_LINE_REGEX.matchEntire(dequoted)
            if (headingMatch != null) {
                val headingBody = headingMatch.groupValues[1].trim()
                if (headingBody.isNotEmpty()) {
                    val hashCount = dequoted.trimStart().takeWhile { it == '#' }.length
                    val headingSize = if (hashCount <= 2) 16.sp else 15.sp
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, fontSize = headingSize)) {
                        appendCleanInline(headingBody, defaultBold = true, sources = sources, linkColor = linkColor, linkListener = linkListener)
                    }
                }
                continue
            }

            val bulletMatch = BULLET_LINE_REGEX.matchEntire(dequoted)
            if (bulletMatch != null) {
                val indent = bulletMatch.groupValues[1]
                val itemBody = bulletMatch.groupValues[2]
                append(indent)
                append("• ")
                appendCleanInline(itemBody, defaultBold = false, sources = sources, linkColor = linkColor, linkListener = linkListener)
                continue
            }

            appendCleanInline(dequoted, defaultBold = false, sources = sources, linkColor = linkColor, linkListener = linkListener)
        }
    }

    private fun AnnotatedString.Builder.appendCleanInline(
        line: String,
        defaultBold: Boolean,
        sources: List<WebSource>,
        linkColor: Color,
        linkListener: LinkInteractionListener?
    ) {
        // Strip accidental multi-hash markdown markers (e.g. "### ") while keeping "#1" or "C#"
        val sanitized = MULTI_HASH_REGEX.replace(line, "")
        var i = 0
        val len = sanitized.length

        val urlLinkStyle = TextLinkStyles(
            style = SpanStyle(
                color = linkColor,
                fontWeight = FontWeight.Medium,
                textDecoration = TextDecoration.Underline
            )
        )
        val mapsLinkStyle = TextLinkStyles(
            style = SpanStyle(
                color = linkColor,
                fontWeight = FontWeight.SemiBold,
                textDecoration = TextDecoration.Underline,
                background = linkColor.copy(alpha = 0.16f)
            )
        )
        val citationLinkStyle = TextLinkStyles(
            style = SpanStyle(
                color = linkColor,
                fontWeight = FontWeight.SemiBold,
                background = linkColor.copy(alpha = 0.14f)
            )
        )

        while (i < len) {
            when {
                // Markdown link: [Label](https://...)
                sanitized[i] == '[' && MARKDOWN_LINK_AT_START_REGEX.find(sanitized.substring(i)) != null -> {
                    val m = MARKDOWN_LINK_AT_START_REGEX.find(sanitized.substring(i))!!
                    val label = m.groupValues[1].trim()
                    val url = m.groupValues[2].trim()
                    val isMaps = isGoogleMapsUrl(url)
                    withLink(
                        LinkAnnotation.Url(
                            url = url,
                            styles = if (isMaps) mapsLinkStyle else urlLinkStyle,
                            linkInteractionListener = linkListener
                        )
                    ) {
                        if (isMaps) append("\u2009$label\u2009") else append(label)
                    }
                    i += m.value.length
                }

                // Inline web search citation: [1], [2], [1, 2] -> clickable link(s) to source URL
                sanitized[i] == '[' && sources.isNotEmpty() && CITATION_AT_START_REGEX.find(sanitized.substring(i)) != null -> {
                    val m = CITATION_AT_START_REGEX.find(sanitized.substring(i))!!
                    val nums = m.groupValues[1].split(',').mapNotNull { it.trim().toIntOrNull() }
                    val validSources = nums.mapNotNull { n ->
                        sources.getOrNull(n - 1)?.let { src -> n to src }
                    }
                    if (validSources.isNotEmpty()) {
                        validSources.forEachIndexed { idx, (num, src) ->
                            if (idx > 0) append(" ")
                            withLink(
                                LinkAnnotation.Url(
                                    url = src.url,
                                    styles = citationLinkStyle,
                                    linkInteractionListener = linkListener
                                )
                            ) {
                                append("[$num]")
                            }
                        }
                        i += m.value.length
                    } else {
                        append('[')
                        i++
                    }
                }

                // Bare URL: https://... or http://...
                (sanitized.startsWith("https://", i) || sanitized.startsWith("http://", i)) &&
                    BARE_URL_AT_START_REGEX.find(sanitized.substring(i)) != null -> {
                    val m = BARE_URL_AT_START_REGEX.find(sanitized.substring(i))!!
                    var rawUrl = m.groupValues[1]
                    while (rawUrl.isNotEmpty() && rawUrl.last() in TRAILING_URL_PUNCT) {
                        rawUrl = rawUrl.dropLast(1)
                    }
                    if (rawUrl.length > 10) {
                        val isMaps = isGoogleMapsUrl(rawUrl)
                        withLink(
                            LinkAnnotation.Url(
                                url = rawUrl,
                                styles = if (isMaps) mapsLinkStyle else urlLinkStyle,
                                linkInteractionListener = linkListener
                            )
                        ) {
                            if (isMaps) {
                                append("\u2009Open in Google Maps\u2009")
                            } else {
                                append(rawUrl)
                            }
                        }
                        i += rawUrl.length
                    } else {
                        append(sanitized[i])
                        i++
                    }
                }

                // Bold + Italic (***text***) or streaming unclosed ***text
                sanitized.startsWith("***", i) -> {
                    val end = sanitized.indexOf("***", i + 3)
                    val style = SpanStyle(fontWeight = FontWeight.SemiBold, fontStyle = FontStyle.Italic)
                    if (end > i + 3) {
                        withStyle(style) { appendCleanInline(sanitized.substring(i + 3, end), defaultBold = true, sources = sources, linkColor = linkColor, linkListener = linkListener) }
                        i = end + 3
                    } else {
                        val rest = sanitized.substring(i + 3).trimEnd('*')
                        if (rest.isNotEmpty()) {
                            withStyle(style) { appendCleanInline(rest, defaultBold = true, sources = sources, linkColor = linkColor, linkListener = linkListener) }
                        }
                        i = len
                    }
                }

                // Bold (**text**) or streaming unclosed **text
                sanitized.startsWith("**", i) -> {
                    val end = sanitized.indexOf("**", i + 2)
                    val style = SpanStyle(fontWeight = FontWeight.SemiBold)
                    if (end > i + 2) {
                        withStyle(style) { appendCleanInline(sanitized.substring(i + 2, end), defaultBold = true, sources = sources, linkColor = linkColor, linkListener = linkListener) }
                        i = end + 2
                    } else {
                        // Streaming mid-bold or stray **: strip the ** and style the inner text cleanly
                        val rest = sanitized.substring(i + 2).trimEnd('*')
                        if (rest.isNotEmpty()) {
                            withStyle(style) { appendCleanInline(rest, defaultBold = true, sources = sources, linkColor = linkColor, linkListener = linkListener) }
                        }
                        i = len
                    }
                }

                // Underscore bold (__text__) or streaming unclosed __text
                sanitized.startsWith("__", i) -> {
                    val end = sanitized.indexOf("__", i + 2)
                    val style = SpanStyle(fontWeight = FontWeight.SemiBold)
                    if (end > i + 2) {
                        withStyle(style) { appendCleanInline(sanitized.substring(i + 2, end), defaultBold = true, sources = sources, linkColor = linkColor, linkListener = linkListener) }
                        i = end + 2
                    } else {
                        val rest = sanitized.substring(i + 2).trimEnd('_')
                        if (rest.isNotEmpty()) {
                            withStyle(style) { appendCleanInline(rest, defaultBold = true, sources = sources, linkColor = linkColor, linkListener = linkListener) }
                        }
                        i = len
                    }
                }

                // Escaped dollar sign (\$) -> literal '$'
                sanitized.startsWith("\\$", i) -> {
                    append('$')
                    i += 2
                }

                // Inline LaTeX: \( ... \)
                sanitized.startsWith("\\(", i) -> {
                    val end = sanitized.indexOf("\\)", i + 2)
                    if (end > i + 2) {
                        append(
                            LatexMathParser.toInlineAnnotatedString(
                                latex = sanitized.substring(i + 2, end),
                                baseBold = defaultBold
                            )
                        )
                        i = end + 2
                    } else {
                        val partial = sanitized.substring(i + 2)
                        if (partial.isNotEmpty()) {
                            append(LatexMathParser.toInlineAnnotatedString(partial, baseBold = defaultBold))
                        }
                        i = len
                    }
                }

                // Inline double-dollar math: $$ ... $$ inside a prose line
                sanitized.startsWith("$$", i) -> {
                    val end = sanitized.indexOf("$$", i + 2)
                    if (end > i + 2) {
                        append(
                            LatexMathParser.toInlineAnnotatedString(
                                latex = sanitized.substring(i + 2, end),
                                baseBold = defaultBold
                            )
                        )
                        i = end + 2
                    } else {
                        val partial = sanitized.substring(i + 2).trimEnd('$')
                        if (partial.isNotEmpty()) {
                            append(LatexMathParser.toInlineAnnotatedString(partial, baseBold = defaultBold))
                        }
                        i = len
                    }
                }

                // Inline single-dollar math: $ ... $ (preserving prices like $100 or $5 to $10)
                sanitized[i] == '$' -> {
                    val end = findClosingSingleDollar(sanitized, i + 1)
                    if (end > i + 1) {
                        val candidate = sanitized.substring(i + 1, end)
                        if (LatexMathParser.isLikelyInlineMath(candidate)) {
                            append(
                                LatexMathParser.toInlineAnnotatedString(
                                    latex = candidate,
                                    baseBold = defaultBold
                                )
                            )
                            i = end + 1
                        } else {
                            append('$')
                            i++
                        }
                    } else {
                        append('$')
                        i++
                    }
                }

                // Inline code (`code`) or streaming unclosed `code
                sanitized[i] == '`' -> {
                    val end = sanitized.indexOf('`', i + 1)
                    val style = SpanStyle(
                        fontFamily = GoogleSansCodeFamily,
                        background = Color(0x2664748B)
                    )
                    if (end > i + 1) {
                        withStyle(style) { append(sanitized.substring(i + 1, end)) }
                        i = end + 1
                    } else {
                        val rest = sanitized.substring(i + 1)
                        if (rest.isNotEmpty()) {
                            withStyle(style) { append(rest) }
                        }
                        i = len
                    }
                }

                // Single '*' emphasis (*italic*) or stray trailing '*' while streaming "**",
                // while preserving multiplication like "3 * 4" (surrounded by spaces/digits)
                sanitized[i] == '*' -> {
                    val prevIsSpaceOrStart = (i == 0) || sanitized[i - 1].isWhitespace() || sanitized[i - 1] in "([{"
                    val nextIsNonSpace = (i + 1 < len) && !sanitized[i + 1].isWhitespace() && sanitized[i + 1] != '*'
                    if (i == len - 1) {
                        // Stray trailing '*' at end of streaming chunk: drop cleanly
                        i++
                    } else if (prevIsSpaceOrStart && nextIsNonSpace) {
                        val end = sanitized.indexOf('*', i + 1)
                        if (end > i + 1 && !sanitized[end - 1].isWhitespace()) {
                            val style = if (defaultBold) {
                                SpanStyle(fontWeight = FontWeight.SemiBold, fontStyle = FontStyle.Italic)
                            } else {
                                SpanStyle(fontStyle = FontStyle.Italic)
                            }
                            withStyle(style) {
                                appendCleanInline(
                                    line = sanitized.substring(i + 1, end),
                                    defaultBold = defaultBold,
                                    sources = sources,
                                    linkColor = linkColor,
                                    linkListener = linkListener
                                )
                            }
                            i = end + 1
                        } else {
                            // Unclosed streaming *italic — drop the leading '*'
                            i++
                        }
                    } else {
                        // Keep legitimate math / literal asterisk like "3 * 4"
                        append('*')
                        i++
                    }
                }

                else -> {
                    append(sanitized[i])
                    i++
                }
            }
        }
    }

    internal fun isGoogleMapsUrl(url: String): Boolean {
        val lower = url.trim().lowercase()
        return lower.contains("google.com/maps") ||
            lower.contains("maps.google.") ||
            lower.contains("maps.app.goo.gl") ||
            lower.contains("goo.gl/maps")
    }

    private fun findClosingSingleDollar(text: String, startIndex: Int): Int {
        var idx = startIndex
        while (idx < text.length) {
            if (text[idx] == '\\' && idx + 1 < text.length) {
                idx += 2
                continue
            }
            if (text[idx] == '$') {
                // Skip accidental "$$" inside a single-dollar scan
                if (idx + 1 < text.length && text[idx + 1] == '$') {
                    idx += 2
                    continue
                }
                return idx
            }
            idx++
        }
        return -1
    }
}

@Composable
fun MarkdownCodeText(
    text: String,
    modifier: Modifier = Modifier,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    isStreaming: Boolean = false,
    sources: List<WebSource> = emptyList()
) {
    val context = LocalContext.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val linkColor = if (isDark) Color(0xFF60A5FA) else Color(0xFF1A73E8)
    val linkListener = remember(context) {
        LinkInteractionListener { annotation ->
            if (annotation is LinkAnnotation.Url) {
                runCatching {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(annotation.url)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                }
            }
        }
    }

    val segments = remember(text) { MarkdownSegmentParser.parse(text) }
    val thoughtSegment = remember(segments) {
        segments.filterIsInstance<ContentSegment.Thought>().firstOrNull()
    }
    val outputSegments = remember(segments) {
        segments.filterNot { it is ContentSegment.Thought }
    }

    SelectionContainer(modifier = modifier) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (thoughtSegment != null) {
                val stillThinking = isStreaming && outputSegments.isEmpty()
                CollapsibleThoughtBlock(
                    thought = thoughtSegment.text,
                    isStillThinking = stillThinking
                )
            }

            if (thoughtSegment != null && outputSegments.isNotEmpty()) {
                HorizontalDivider(
                    thickness = 0.6.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
                )
            }

            if (outputSegments.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    outputSegments.forEach { segment ->
                        when (segment) {
                            is ContentSegment.Prose -> {
                                val styled = remember(segment.text, sources, linkColor, linkListener) {
                                    MarkdownSegmentParser.formatCleanProse(
                                        input = segment.text,
                                        sources = sources,
                                        linkColor = linkColor,
                                        linkListener = linkListener
                                    )
                                }
                                if (styled.text.isNotBlank()) {
                                    Text(
                                        text = styled,
                                        color = textColor,
                                        style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 21.sp)
                                    )
                                }
                            }
                            is ContentSegment.MathBlock -> {
                                MathBlockCard(
                                    latex = segment.latex,
                                    textColor = textColor
                                )
                            }
                            is ContentSegment.CodeBlock -> {
                                CodeBlockCard(
                                    language = segment.language,
                                    code = segment.code,
                                    isStreaming = isStreaming
                                )
                            }
                            is ContentSegment.Thought -> Unit
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CollapsibleThoughtBlock(
    thought: String,
    isStillThinking: Boolean
) {
    var expanded by remember { mutableStateOf(false) }
    val cleanedThought = remember(thought, expanded, isStillThinking) {
        if (expanded || !isStillThinking) MarkdownSegmentParser.cleanProsePlain(thought) else ""
    }
    val wordCount = remember(cleanedThought, isStillThinking) {
        if (isStillThinking) {
            0
        } else {
            cleanedThought.trim().split(Regex("\\s+")).count { it.isNotBlank() }
        }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        border = BorderStroke(0.7.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (isStillThinking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(13.dp),
                            strokeWidth = 1.6.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Psychology,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                    Text(
                        text = if (isStillThinking) {
                            "Thinking..."
                        } else {
                            "Thinking · $wordCount words"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                // Clear dedicated arrow button beside "Thinking" to toggle visibility
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
                    border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.size(24.dp)
                ) {
                    IconButton(
                        onClick = { expanded = !expanded },
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(
                            imageVector = if (expanded) {
                                Icons.Default.KeyboardArrowUp
                            } else {
                                Icons.Default.KeyboardArrowDown
                            },
                            contentDescription = if (expanded) "Hide thinking" else "Show thinking",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(
                        thickness = 0.6.dp,
                        color = MaterialTheme.colorScheme.outlineVariant
                    )
                    Text(
                        text = cleanedThought,
                        style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CodeBlockCard(language: String, code: String, isStreaming: Boolean = false) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f

    val cardBg = if (isDark) CodeBgDark else CodeBgLight
    val headerBg = if (isDark) CodeHeaderDark else CodeHeaderLight
    val borderColor = if (isDark) CodeBorderDark else CodeBorderLight
    val baseTextColor = if (isDark) CodeTextLight else CodeTextDark
    val headerTextColor = if (isDark) Color(0xFF94A3B8) else Color(0xFF475569)
    val copySuccessColor = if (isDark) Color(0xFF34D399) else Color(0xFF059669)

    // Skip expensive per-frame syntax highlighting while actively streaming tokens;
    // render clean monospace immediately and colorize once generation completes.
    val highlightedCode = remember(code, language, isDark, isStreaming) {
        if (isStreaming) {
            AnnotatedString(code)
        } else {
            runCatching {
                CodeSyntaxHighlighter.highlight(code = code, language = language, isDark = isDark)
            }.getOrElse {
                AnnotatedString(code)
            }
        }
    }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1600)
            copied = false
        }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp)),
        shape = RoundedCornerShape(10.dp),
        color = cardBg,
        border = BorderStroke(if (isDark) 0.8.dp else 1.dp, borderColor),
        tonalElevation = 0.dp
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(headerBg)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Code,
                        contentDescription = null,
                        tint = headerTextColor,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = language.lowercase().ifBlank { "code" },
                        color = headerTextColor,
                        fontWeight = FontWeight.Medium,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = GoogleSansCodeFamily)
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            clipboard.setText(AnnotatedString(code))
                            copied = true
                        }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                        contentDescription = "Copy code",
                        tint = if (copied) copySuccessColor else headerTextColor,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = if (copied) "Copied" else "Copy",
                        color = if (copied) copySuccessColor else headerTextColor,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
            HorizontalDivider(thickness = 0.7.dp, color = borderColor)
            Text(
                text = highlightedCode,
                color = baseTextColor,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = GoogleSansCodeFamily,
                    lineHeight = 19.sp
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            )
        }
    }
}
