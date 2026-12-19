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
        """\b(translate|transcribe|read|ocr|extract|zoom|again|this|that|it|above|image|photo|picture|pic|screenshot|script|text|poem|sign|menu|page|document|written|say|says|mean|means|meaning|explain|describe)\b""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Extracts a clean factual memory if the user explicitly asked FTC-AI to remember something.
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
     * image in the same conversation (e.g., "translate it again", "read the text", "what does it say").
     */
    fun isLikelyImageFollowUp(prompt: String): Boolean {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) return false
        return IMAGE_FOLLOWUP_REGEX.containsMatchIn(trimmed)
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
