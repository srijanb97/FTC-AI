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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localside.ai.engine.LocalInferenceEngine
import com.localside.ai.ui.theme.CodeBgDark
import com.localside.ai.ui.theme.CodeHeaderDark
import com.localside.ai.ui.theme.CodeTextLight
import com.localside.ai.ui.theme.GoogleSansCodeFamily
import kotlinx.coroutines.delay

sealed interface ContentSegment {
    data class Thought(val text: String) : ContentSegment
    data class Prose(val text: String) : ContentSegment
    data class CodeBlock(val language: String, val code: String) : ContentSegment
}

object MarkdownSegmentParser {
    private val HEADING_LINE_REGEX = Regex("""^\s*(?:#{1,6}\s+|#{2,6}\s*)(.*?)\s*#*\s*$""")
    private val BARE_HASH_PREFIX_REGEX = Regex("""^\s*#{1,6}\s*$""")
    private val HORIZONTAL_RULE_REGEX = Regex("""^\s*([-*_])\s*\1\s*\1[\s\-*_]*$""")
    private val BULLET_LINE_REGEX = Regex("""^(\s*)[*+-]\s+(.*)$""")
    private val BLOCKQUOTE_PREFIX_REGEX = Regex("""^\s*>\s?""")
    private val MULTI_HASH_REGEX = Regex("""#{2,}\s*""")

    fun stripThinking(raw: String): String {
        val (_, answer) = LocalInferenceEngine.splitThoughtAndAnswer("", raw)
        return toCleanPlainText(answer).trim()
    }

    /**
     * Converts raw markdown prose (outside fenced code blocks) into clean readable plain text
     * with zero raw `**`, `__`, or `#` heading markers — safe both during live streaming and on copy.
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

        val lines = remainder.lines()
        val proseBuffer = StringBuilder()
        val codeBuffer = StringBuilder()
        var inCode = false
        var codeLang = ""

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

        for (line in lines) {
            val trimmed = line.trimStart()
            if (trimmed.startsWith("```")) {
                if (!inCode) {
                    flushProse()
                    inCode = true
                    codeLang = trimmed.removePrefix("```").trim()
                } else {
                    flushCode()
                    inCode = false
                }
            } else if (inCode) {
                codeBuffer.append(line).append('\n')
            } else {
                proseBuffer.append(line).append('\n')
            }
        }

        if (inCode) {
            flushCode()
        } else {
            flushProse()
        }
        return segments
    }

    /**
     * Renders prose into an [AnnotatedString] with clean typography and zero raw markdown symbols
     * (`**`, `***`, `__`, `#`, `##`, `###`, stray `*` wrappers, or `---` rules), even mid-stream.
     */
    internal fun formatCleanProse(input: String): AnnotatedString = buildAnnotatedString {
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
                        appendCleanInline(headingBody, defaultBold = true)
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
                appendCleanInline(itemBody, defaultBold = false)
                continue
            }

            appendCleanInline(dequoted, defaultBold = false)
        }
    }

    private fun AnnotatedString.Builder.appendCleanInline(line: String, defaultBold: Boolean) {
        // Strip accidental multi-hash markdown markers (e.g. "### ") while keeping "#1" or "C#"
        val sanitized = MULTI_HASH_REGEX.replace(line, "")
        var i = 0
        val len = sanitized.length

        while (i < len) {
            when {
                // Bold + Italic (***text***) or streaming unclosed ***text
                sanitized.startsWith("***", i) -> {
                    val end = sanitized.indexOf("***", i + 3)
                    val style = SpanStyle(fontWeight = FontWeight.SemiBold, fontStyle = FontStyle.Italic)
                    if (end > i + 3) {
                        withStyle(style) { appendCleanInline(sanitized.substring(i + 3, end), defaultBold = true) }
                        i = end + 3
                    } else {
                        val rest = sanitized.substring(i + 3).trimEnd('*')
                        if (rest.isNotEmpty()) {
                            withStyle(style) { appendCleanInline(rest, defaultBold = true) }
                        }
                        i = len
                    }
                }

                // Bold (**text**) or streaming unclosed **text
                sanitized.startsWith("**", i) -> {
                    val end = sanitized.indexOf("**", i + 2)
                    val style = SpanStyle(fontWeight = FontWeight.SemiBold)
                    if (end > i + 2) {
                        withStyle(style) { appendCleanInline(sanitized.substring(i + 2, end), defaultBold = true) }
                        i = end + 2
                    } else {
                        // Streaming mid-bold or stray **: strip the ** and style the inner text cleanly
                        val rest = sanitized.substring(i + 2).trimEnd('*')
                        if (rest.isNotEmpty()) {
                            withStyle(style) { appendCleanInline(rest, defaultBold = true) }
                        }
                        i = len
                    }
                }

                // Underscore bold (__text__) or streaming unclosed __text
                sanitized.startsWith("__", i) -> {
                    val end = sanitized.indexOf("__", i + 2)
                    val style = SpanStyle(fontWeight = FontWeight.SemiBold)
                    if (end > i + 2) {
                        withStyle(style) { appendCleanInline(sanitized.substring(i + 2, end), defaultBold = true) }
                        i = end + 2
                    } else {
                        val rest = sanitized.substring(i + 2).trimEnd('_')
                        if (rest.isNotEmpty()) {
                            withStyle(style) { appendCleanInline(rest, defaultBold = true) }
                        }
                        i = len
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
                            withStyle(style) { append(sanitized.substring(i + 1, end)) }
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
}

@Composable
fun MarkdownCodeText(
    text: String,
    modifier: Modifier = Modifier,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    isStreaming: Boolean = false
) {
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
                                val styled = remember(segment.text) {
                                    MarkdownSegmentParser.formatCleanProse(segment.text)
                                }
                                if (styled.text.isNotBlank()) {
                                    Text(
                                        text = styled,
                                        color = textColor,
                                        style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 21.sp)
                                    )
                                }
                            }
                            is ContentSegment.CodeBlock -> {
                                CodeBlockCard(
                                    language = segment.language,
                                    code = segment.code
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
    val cleanedThought = remember(thought) { MarkdownSegmentParser.cleanProsePlain(thought) }
    val wordCount = remember(cleanedThought) {
        cleanedThought.trim().split(Regex("\\s+")).count { it.isNotBlank() }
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
private fun CodeBlockCard(language: String, code: String) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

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
        color = CodeBgDark,
        tonalElevation = 0.dp
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CodeHeaderDark)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = language.lowercase(),
                    color = Color(0xFF94A3B8),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = GoogleSansCodeFamily)
                )
                IconButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(code))
                        copied = true
                    },
                    modifier = Modifier.size(26.dp)
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                        contentDescription = "Copy code",
                        tint = if (copied) Color(0xFF34D399) else Color(0xFFCBD5E1),
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
            Text(
                text = code,
                color = CodeTextLight,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = GoogleSansCodeFamily,
                    lineHeight = 18.sp
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(12.dp)
            )
        }
    }
}
