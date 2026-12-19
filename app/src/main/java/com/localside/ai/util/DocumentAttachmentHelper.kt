package com.localside.ai.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class DocumentChunk(
    val label: String,
    val pageNumber: Int,
    val text: String
)

data class AttachedDocument(
    val id: String,
    val displayName: String,
    val extension: String,
    val sizeBytes: Long,
    val pageCount: Int,
    val chunks: List<DocumentChunk>,
    val renderedPageImagePaths: List<String> = emptyList(),
    val isScannedPdf: Boolean = false
) {
    val totalChars: Int
        get() = chunks.sumOf { it.text.length }

    val summaryLabel: String
        get() = buildString {
            append(displayName)
            when {
                isScannedPdf && renderedPageImagePaths.isNotEmpty() ->
                    append(" · Scanned PDF (${renderedPageImagePaths.size} pg image)")
                pageCount > 1 -> append(" · $pageCount pages")
                chunks.isNotEmpty() -> append(" · ${chunks.size} section${if (chunks.size == 1) "" else "s"}")
            }
        }
}

/**
 * Offline document extractor & lightweight BM25-style chunk retriever for PDFs, DOCX, TXT, MD,
 * CSV, JSON, HTML, and source code files.
 *
 * - Selectable PDFs: extracted page-by-page via PDFBox-Android (Apache 2.0).
 * - Scanned / image-only PDFs: automatically rendered via Android's built-in PdfRenderer so
 *   Gemma 4 Vision can read them without external OCR engines.
 * - Multi-page files stay attached to the chat session; on each turn only the most relevant
 *   chunks are injected so we never blow up the on-device 4K context window.
 */
object DocumentAttachmentHelper {
    private const val DOCS_DIR_NAME = "attached_docs"
    private const val MAX_RAW_FILE_BYTES = 20 * 1024 * 1024 // 20 MB cap
    private const val MAX_TEXT_BYTES = 1_500_000 // 1.5 MB text cap
    private const val MAX_PDF_PAGES = 120
    private const val MAX_SCANNED_RENDER_PAGES = 2
    private const val CHUNK_TARGET_CHARS = 1100

    private val STOP_WORDS = setOf(
        "a", "an", "the", "and", "or", "but", "in", "on", "at", "to", "for", "of", "with", "by",
        "from", "as", "is", "was", "are", "were", "be", "been", "being", "have", "has", "had",
        "do", "does", "did", "will", "would", "could", "should", "can", "may", "might", "must",
        "this", "that", "these", "those", "it", "its", "what", "which", "who", "where", "when",
        "why", "how", "about", "into", "through", "during", "before", "after", "above", "below",
        "between", "under", "again", "further", "then", "once", "here", "there", "all", "any",
        "both", "each", "more", "most", "other", "some", "such", "no", "not", "only", "own",
        "same", "so", "than", "too", "very", "just", "please", "tell", "me", "explain", "give",
        "file", "pdf", "document", "doc", "attached"
    )

    private val OVERVIEW_INTENT_REGEX = Regex(
        """\b(summarize|summary|overview|tl;?dr|main\s+idea|key\s+points|what\s+is\s+this|about\s+this|gist|takeaways|highlights|describe\s+this)\b""",
        RegexOption.IGNORE_CASE
    )

    private val PAGE_REF_REGEX = Regex("""\b(?:page|pg|p\.?)\s*(\d{1,3})\b""", RegexOption.IGNORE_CASE)

    fun cleanupOldTempDocs(context: Context) {
        runCatching {
            val dir = File(context.cacheDir, DOCS_DIR_NAME)
            if (dir.exists()) {
                dir.listFiles()?.forEach { runCatching { it.delete() } }
            }
        }
    }

    fun cleanupDocumentAssets(doc: AttachedDocument?) {
        doc?.renderedPageImagePaths?.forEach { path ->
            runCatching { File(path).delete() }
        }
    }

    suspend fun loadDocument(context: Context, uri: Uri): Result<AttachedDocument> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            var displayName = "document.txt"
            var reportedSize = 0L

            resolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) displayName = cursor.getString(nameIdx) ?: displayName
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) reportedSize = cursor.getLong(sizeIdx)
                }
            }

            if (reportedSize > MAX_RAW_FILE_BYTES) {
                throw IllegalArgumentException("File is larger than 20 MB. Please choose a smaller document.")
            }

            val mimeType = resolver.getType(uri).orEmpty().lowercase(Locale.US)
            val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US).ifBlank {
                when {
                    mimeType.contains("pdf") -> "pdf"
                    mimeType.contains("wordprocessingml") -> "docx"
                    mimeType.contains("csv") -> "csv"
                    mimeType.contains("json") -> "json"
                    mimeType.contains("markdown") -> "md"
                    else -> "txt"
                }
            }

            val docsDir = File(context.cacheDir, DOCS_DIR_NAME).apply { mkdirs() }
            val docId = UUID.randomUUID().toString().take(8)
            val tempFile = File(docsDir, "doc_${docId}.$ext")

            resolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var copied = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        copied += read
                        if (copied > MAX_RAW_FILE_BYTES) {
                            throw IllegalArgumentException("File exceeds 20 MB limit.")
                        }
                        output.write(buffer, 0, read)
                    }
                }
            } ?: throw IllegalStateException("Could not open selected file.")

            val actualSize = tempFile.length()

            try {
                when (ext) {
                    "pdf" -> extractPdfDocument(
                        docsDir = docsDir,
                        docId = docId,
                        tempPdf = tempFile,
                        displayName = displayName,
                        sizeBytes = actualSize
                    )
                    "docx" -> {
                        val text = extractDocxText(tempFile)
                        if (text.isBlank()) {
                            throw IllegalStateException("No readable text found inside $displayName.")
                        }
                        val chunks = splitIntoChunks(text)
                        AttachedDocument(
                            id = docId,
                            displayName = displayName,
                            extension = ext,
                            sizeBytes = actualSize,
                            pageCount = chunks.size,
                            chunks = chunks
                        )
                    }
                    else -> {
                        val rawText = readBoundedUtf8(tempFile, MAX_TEXT_BYTES)
                        if (rawText.isBlank()) {
                            throw IllegalStateException("Selected file appears to be empty or binary ($displayName).")
                        }
                        val chunks = splitIntoChunks(rawText)
                        AttachedDocument(
                            id = docId,
                            displayName = displayName,
                            extension = ext,
                            sizeBytes = actualSize,
                            pageCount = chunks.size,
                            chunks = chunks
                        )
                    }
                }
            } finally {
                // Keep only rendered JPEG images for scanned PDFs; remove the temp source copy
                runCatching { tempFile.delete() }
            }
        }
    }

    private fun extractPdfDocument(
        docsDir: File,
        docId: String,
        tempPdf: File,
        displayName: String,
        sizeBytes: Long
    ): AttachedDocument {
        val chunks = mutableListOf<DocumentChunk>()
        var totalPages = 0

        PDDocument.load(tempPdf).use { pdDoc ->
            totalPages = pdDoc.numberOfPages
            val pagesToRead = minOf(totalPages, MAX_PDF_PAGES)
            val stripper = PDFTextStripper()
            for (page in 1..pagesToRead) {
                stripper.startPage = page
                stripper.endPage = page
                val rawPageText = runCatching { stripper.getText(pdDoc) }.getOrDefault("")
                val cleaned = normalizeExtractedText(rawPageText)
                if (cleaned.isNotBlank()) {
                    if (cleaned.length <= CHUNK_TARGET_CHARS + 300) {
                        chunks += DocumentChunk(label = "Page $page", pageNumber = page, text = cleaned)
                    } else {
                        val subChunks = splitIntoChunks(cleaned, targetChars = CHUNK_TARGET_CHARS)
                        subChunks.forEachIndexed { idx, sub ->
                            val partSuffix = if (subChunks.size > 1) " (Part ${idx + 1})" else ""
                            chunks += DocumentChunk(
                                label = "Page $page$partSuffix",
                                pageNumber = page,
                                text = sub.text
                            )
                        }
                    }
                }
            }
        }

        val totalChars = chunks.sumOf { it.text.length }
        if (totalChars >= 40) {
            return AttachedDocument(
                id = docId,
                displayName = displayName,
                extension = "pdf",
                sizeBytes = sizeBytes,
                pageCount = totalPages.coerceAtLeast(1),
                chunks = chunks
            )
        }

        // Scanned / image-only PDF fallback: render first 1-2 pages as JPEGs for Gemma 4 Vision
        val renderedPaths = renderPdfPagesToImages(docsDir, docId, tempPdf, maxPages = MAX_SCANNED_RENDER_PAGES)
        if (renderedPaths.isEmpty()) {
            throw IllegalStateException("Could not extract text or render pages from $displayName.")
        }

        return AttachedDocument(
            id = docId,
            displayName = displayName,
            extension = "pdf",
            sizeBytes = sizeBytes,
            pageCount = totalPages.coerceAtLeast(renderedPaths.size),
            chunks = emptyList(),
            renderedPageImagePaths = renderedPaths,
            isScannedPdf = true
        )
    }

    private fun renderPdfPagesToImages(
        docsDir: File,
        docId: String,
        pdfFile: File,
        maxPages: Int
    ): List<String> {
        val outPaths = mutableListOf<String>()
        runCatching {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val count = minOf(renderer.pageCount, maxPages)
                    for (i in 0 until count) {
                        renderer.openPage(i).use { page ->
                            val maxDim = 1024
                            val scale = minOf(
                                maxDim.toFloat() / page.width.coerceAtLeast(1),
                                maxDim.toFloat() / page.height.coerceAtLeast(1),
                                2.0f
                            )
                            val w = (page.width * scale).toInt().coerceAtLeast(256)
                            val h = (page.height * scale).toInt().coerceAtLeast(256)
                            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                            Canvas(bitmap).drawColor(Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

                            val imgFile = File(docsDir, "pdf_${docId}_p${i + 1}.jpg")
                            FileOutputStream(imgFile).use { fos ->
                                bitmap.compress(Bitmap.CompressFormat.JPEG, 88, fos)
                            }
                            bitmap.recycle()
                            outPaths += imgFile.absolutePath
                        }
                    }
                }
            }
        }
        return outPaths
    }

    private fun extractDocxText(docxFile: File): String {
        ZipInputStream(docxFile.inputStream()).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entry.name.equals("word/document.xml", ignoreCase = true)) {
                    val xml = zis.bufferedReader(Charsets.UTF_8).readText()
                    return extractDocxXmlText(xml)
                }
            }
        }
        return ""
    }

    internal fun extractDocxXmlText(documentXml: String): String {
        val withBreaks = documentXml
            .replace(Regex("</w:p>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<w:br[^>]*/>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("<w:tab[^>]*/>", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("</w:tc>", RegexOption.IGNORE_CASE), " | ")
            .replace(Regex("<[^>]+>"), "")
        val decoded = withBreaks
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
        return normalizeExtractedText(decoded)
    }

    private fun readBoundedUtf8(file: File, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            var total = 0
            while (total < maxBytes) {
                val read = input.read(buf, 0, minOf(buf.size, maxBytes - total))
                if (read <= 0) break
                out.write(buf, 0, read)
                total += read
            }
        }
        return normalizeExtractedText(out.toString(Charsets.UTF_8.name()))
    }

    internal fun normalizeExtractedText(raw: String): String {
        return raw
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(Regex("[ \\t\\x0B\\f]+"), " ")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    internal fun splitIntoChunks(
        text: String,
        targetChars: Int = CHUNK_TARGET_CHARS
    ): List<DocumentChunk> {
        val cleaned = normalizeExtractedText(text)
        if (cleaned.isBlank()) return emptyList()
        if (cleaned.length <= targetChars + 200) {
            return listOf(DocumentChunk(label = "Section 1", pageNumber = 1, text = cleaned))
        }

        val paragraphs = cleaned.split(Regex("\n{2,}")).map { it.trim() }.filter { it.isNotEmpty() }
        val chunks = mutableListOf<DocumentChunk>()
        val current = StringBuilder()

        fun flush() {
            val content = current.toString().trim()
            if (content.isNotEmpty()) {
                val idx = chunks.size + 1
                chunks += DocumentChunk(label = "Section $idx", pageNumber = idx, text = content)
            }
            current.clear()
        }

        for (para in paragraphs) {
            if (para.length > targetChars + 250) {
                if (current.isNotEmpty()) flush()
                var start = 0
                while (start < para.length) {
                    val end = minOf(start + targetChars, para.length)
                    val piece = para.substring(start, end).trim()
                    if (piece.isNotEmpty()) {
                        val idx = chunks.size + 1
                        chunks += DocumentChunk(label = "Section $idx", pageNumber = idx, text = piece)
                    }
                    start = end
                }
            } else {
                if (current.isNotEmpty() && current.length + para.length + 2 > targetChars) {
                    flush()
                }
                if (current.isNotEmpty()) current.append("\n\n")
                current.append(para)
            }
        }
        if (current.isNotEmpty()) flush()
        return chunks
    }

    /**
     * Selects the most relevant chunks from [doc] for [userQuery] within [maxTotalChars],
     * using full content for short files, balanced sampling for overview/summary queries,
     * and offline BM25-style keyword/page-reference ranking for targeted questions.
     */
    fun buildDocumentGroundedPrompt(
        userQuery: String,
        doc: AttachedDocument,
        maxTotalChars: Int = 3400
    ): String {
        if (doc.isScannedPdf && doc.chunks.isEmpty()) {
            return buildString {
                appendLine("The user attached a scanned PDF (${doc.displayName}, ${doc.pageCount} pages; rendered page images are attached).")
                appendLine("Read the visible text/content from the attached PDF page image(s) carefully and answer the user's request.")
                appendLine()
                append("User request: ")
                append(userQuery)
            }
        }

        val selected = selectRelevantChunks(doc.chunks, userQuery, maxTotalChars)
        if (selected.isEmpty()) return userQuery

        return buildString {
            appendLine("Attached document: ${doc.displayName} (${doc.pageCount} ${if (doc.extension == "pdf") "pages" else "sections"})")
            if (selected.size < doc.chunks.size) {
                appendLine("Most relevant excerpts (${selected.size} of ${doc.chunks.size} sections):")
            } else {
                appendLine("Full extracted text:")
            }
            appendLine()
            var budgetLeft = maxTotalChars
            selected.forEach { chunk ->
                if (budgetLeft <= 80) return@forEach
                val body = chunk.text.take(budgetLeft)
                appendLine("[${chunk.label}]")
                appendLine(body)
                appendLine()
                budgetLeft -= body.length + chunk.label.length + 6
            }
            appendLine("Answer the user's request thoroughly and accurately using the attached document above. Mention page/section numbers when helpful.")
            appendLine()
            append("User request: ")
            append(userQuery)
        }
    }

    internal fun selectRelevantChunks(
        chunks: List<DocumentChunk>,
        query: String,
        maxTotalChars: Int = 3400
    ): List<DocumentChunk> {
        if (chunks.isEmpty()) return emptyList()
        if (chunks.sumOf { it.text.length } <= maxTotalChars) return chunks

        // Explicit page reference (e.g. "what does page 5 say?")
        val requestedPages = PAGE_REF_REGEX.findAll(query)
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .toSet()

        val isOverview = OVERVIEW_INTENT_REGEX.containsMatchIn(query)
        val queryTokens = tokenize(query)

        val maxChunks = (maxTotalChars / 900).coerceIn(2, 10)

        if ((isOverview || queryTokens.isEmpty()) && requestedPages.isEmpty()) {
            // Balanced coverage: first chunk, evenly spaced middle chunks, and final chunk
            val indices = linkedSetOf(0)
            if (chunks.size > 2 && maxChunks > 2) {
                val interiorSlots = (maxChunks - 2).coerceAtMost(chunks.size - 2)
                for (slot in 1..interiorSlots) {
                    indices += (chunks.size * slot) / (interiorSlots + 1)
                }
            }
            if (chunks.size >= 2) indices += chunks.lastIndex
            return indices.map { chunks[it] }.take(maxChunks)
        }

        // Compute inverse document frequency for query tokens
        val numDocs = chunks.size.toDouble()
        val idf = queryTokens.associateWith { token ->
            val df = chunks.count { it.text.lowercase(Locale.US).contains(token) }.coerceAtLeast(1)
            kotlin.math.ln(1.0 + (numDocs - df + 0.5) / (df + 0.5))
        }

        val scored = chunks.mapIndexed { idx, chunk ->
            val lower = chunk.text.lowercase(Locale.US)
            var score = 0.0
            if (chunk.pageNumber in requestedPages) {
                score += 25.0
            }
            for (token in queryTokens) {
                val matches = countOccurrences(lower, token)
                if (matches > 0) {
                    val tf = (matches * 2.2) / (matches + 1.2)
                    score += tf * (idf[token] ?: 1.0)
                }
            }
            // Small boost for Page 1 / intro when scores tie
            if (idx == 0) score += 0.15
            Triple(idx, chunk, score)
        }

        val top = scored
            .sortedByDescending { it.third }
            .take(maxChunks)
            .sortedBy { it.first } // preserve natural document order
            .map { it.second }

        return if (top.isEmpty()) chunks.take(maxChunks.coerceAtMost(3)) else top
    }

    private fun tokenize(text: String): List<String> {
        return text.lowercase(Locale.US)
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 2 && it !in STOP_WORDS }
            .distinct()
    }

    private fun countOccurrences(haystack: String, needle: String): Int {
        if (needle.isEmpty()) return 0
        var count = 0
        var idx = haystack.indexOf(needle)
        while (idx >= 0) {
            count++
            idx = haystack.indexOf(needle, idx + needle.length)
        }
        return count
    }
}
