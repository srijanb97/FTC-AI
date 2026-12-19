package com.localside.ai.data

/**
 * Lightweight, privacy-first local memory helper:
 * 1. Detects explicit user memory requests ("remember that...", "keep in mind that...").
 * 2. Detects follow-up references to a previously shared photo/image so multimodal follow-ups
 *    like "translate it again" automatically re-attach the session's recent image if needed.
 * 3. Formats saved user memories concisely into the system prompt without bloating KV cache.
 */
object MemoryHelper {
    private val REMEMBER_PATTERNS = listOf(
        Regex("""^(?:please\s+)?remember\s+(?:that\s+)?(.+)$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:please\s+)?save\s+to\s+memory[:\s]+(.+)$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:please\s+)?keep\s+in\s+mind\s+(?:that\s+)?(.+)$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:please\s+)?don'?t\s+forget\s+(?:that\s+)?(.+)$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:please\s+)?note\s+that\s+(.+)$""", RegexOption.IGNORE_CASE)
    )

    private val IMAGE_FOLLOWUP_REGEX = Regex(
        """\b(translate|translation|transcribe|transcription|read|reread|re-read|recheck|ocr|extract|zoom|again|retry|redo|this|that|it|above|image|photo|picture|pic|screenshot|script|text|poem|sign|menu|page|document|written|say|says|mean|means|meaning|explain|describe|wrong|incorrect|proper|properly|improper|accurate|accurately|better|fix|correct|full|complete|entire|whole|line|word|language|english|hindi|bengali|spanish|french|german|japanese|korean|chinese|vietnamese|arabic|tamil|telugu|marathi|gujarati|punjabi|urdu|convert|summarize|summary|detail|details|more|still|missed|missing|part|bottom|top|left|right|corner|number|price|date|name|code|solve|answer|else|instead)\b""",
        RegexOption.IGNORE_CASE
    )

    private val RETRY_OR_CORRECTION_REGEX = Regex(
        """\b(again|retry|redo|recheck|re-read|reread|wrong|incorrect|not\s+proper|improper|proper|properly|accurate|accurately|better|missed|still|didn'?t|did\s+not|once\s+more|try\s+again|full\s+translation|actually\s+translate|fix\s+it|do\s+it\s+properly)\b""",
        RegexOption.IGNORE_CASE
    )

    private val UNRELATED_NEW_TOPIC_REGEX = Regex(
        """\b(new\s+topic|different\s+question|unrelated|forget\s+(?:the\s+)?(?:image|photo|picture|that)|ignore\s+(?:the\s+)?(?:image|photo|picture|that)|never\s*mind|nevermind|something\s+else|switching\s+gears)\b""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Extracts a clean factual memory if the user explicitly asked Neo to remember something.
     */
    fun extractExplicitMemory(prompt: String): String? {
        val trimmed = prompt.trim()
        if (trimmed.length < 12 || trimmed.length > 260) return null
        for (pattern in REMEMBER_PATTERNS) {
            val match = pattern.find(trimmed) ?: continue
            val fact = match.groupValues[1]
                .trim()
                .trimEnd('.', '!')
                .replace(Regex("\\s+"), " ")
            if (fact.length in 5..180) {
                return fact
            }
        }
        return null
    }

    /**
     * Returns true when a text-only follow-up prompt likely refers back to a recently attached
     * image in the same conversation (e.g., "translate it again", "in English", "what does it say").
     */
    fun isLikelyImageFollowUp(prompt: String): Boolean {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) return false
        return IMAGE_FOLLOWUP_REGEX.containsMatchIn(trimmed)
    }

    /**
     * Returns true when the user is asking the model to retry, correct, or redo a poor response.
     */
    fun isRetryOrCorrectionPrompt(prompt: String): Boolean {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) return false
        return RETRY_OR_CORRECTION_REGEX.containsMatchIn(trimmed)
    }

    /**
     * Returns true when the user explicitly pivots away from a prior image.
     */
    fun isClearlyUnrelatedNewTopic(prompt: String): Boolean {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) return false
        return UNRELATED_NEW_TOPIC_REGEX.containsMatchIn(trimmed)
    }

    /**
     * Decides whether a recent image from [turnsSinceImage] user turns ago should be re-attached
     * to the current turn so small on-device VLMs (with short sliding-window visual attention)
     * never forget the image or ask the user to re-upload it.
     */
    fun shouldRecallRecentImage(
        prompt: String,
        turnsSinceImage: Int,
        webSearchEnabled: Boolean = false
    ): Boolean {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty() || turnsSinceImage !in 1..4) return false
        if (isClearlyUnrelatedNewTopic(trimmed)) return false
        if (turnsSinceImage == 1) {
            // Immediately after sharing a photo, almost every follow-up refers to that photo
            // unless the user explicitly enabled Web Search for an unrelated web query.
            return !webSearchEnabled || isLikelyImageFollowUp(trimmed)
        }
        return isLikelyImageFollowUp(trimmed)
    }

    /**
     * Searches prior chat messages (pairs of isUser -> imagePath) for the most recent valid image
     * within the last 4 user turns when the current prompt is a follow-up to that image.
     */
    fun findRecentImageForRecall(
        priorMessages: List<Pair<Boolean, String?>>,
        prompt: String,
        webSearchEnabled: Boolean = false,
        fileExists: (String) -> Boolean = { path -> java.io.File(path).exists() }
    ): String? {
        var userTurnsBack = 0
        for (index in priorMessages.lastIndex downTo 0) {
            val (isUser, path) = priorMessages[index]
            if (!isUser) continue
            userTurnsBack++
            if (userTurnsBack > 4) break
            if (!path.isNullOrBlank() && fileExists(path)) {
                return if (shouldRecallRecentImage(prompt, userTurnsBack, webSearchEnabled)) {
                    path
                } else {
                    null
                }
            }
        }
        return null
    }

    /**
     * Adds a concise visual-grounding directive when re-attaching a recent image on a follow-up
     * turn so the model inspects the image pixels directly instead of asking for the source again.
     */
    fun buildImageFollowUpPrompt(userPrompt: String, isRetryOrCorrection: Boolean): String {
        val clean = userPrompt.trim()
        return if (isRetryOrCorrection) {
            "Re-examine the attached image carefully from scratch, read every visible word or character accurately, and answer this follow-up request directly:\n$clean"
        } else {
            "Examine the attached image directly to answer this follow-up request:\n$clean"
        }
    }

    fun appendMemoriesToSystemPrompt(
        baseSystemPrompt: String,
        memories: List<UserMemoryEntity>,
        maxMemories: Int = 8
    ): String {
        val clean = memories
            .take(maxMemories)
            .map { it.content.trim().take(160) }
            .filter { it.isNotBlank() }
        if (clean.isEmpty()) return baseSystemPrompt

        return buildString {
            appendLine(baseSystemPrompt.trim())
            appendLine()
            appendLine("Saved user memory (use naturally when relevant):")
            clean.forEach { fact -> appendLine("- $fact") }
        }.trim()
    }
}
