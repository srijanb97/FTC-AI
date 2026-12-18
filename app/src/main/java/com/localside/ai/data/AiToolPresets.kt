package com.localside.ai.data

import com.localside.ai.engine.SamplingParameters

enum class ToolGroup(val label: String) {
    EVERYDAY("Everyday Free Tools"),
    CODING("Coding Studio")
}

data class AiToolPreset(
    val id: String,
    val title: String,
    val subtitle: String,
    val group: ToolGroup,
    val inputHint: String,
    val systemPrompt: String,
    val sampling: SamplingParameters,
    val secondaryLabel: String? = null,
    val secondaryOptions: List<String> = emptyList(),
    val buildUserPrompt: (input: String, option: String) -> String
)

object AiToolPresets {
    val all: List<AiToolPreset> = listOf(
        // Everyday Free Tools
        AiToolPreset(
            id = "summarize",
            title = "Summarize",
            subtitle = "Condense articles, notes, or transcripts",
            group = ToolGroup.EVERYDAY,
            inputHint = "Paste text, notes, or an article to summarize...",
            systemPrompt = "You summarize text accurately and concisely with clear bullet points and zero fluff.",
            sampling = SamplingParameters.PRECISE,
            secondaryLabel = "Format",
            secondaryOptions = listOf("3–5 Bullet Points", "One-Paragraph TL;DR", "Action Items & Decisions"),
            buildUserPrompt = { input, option ->
                "Summarize the following content as '$option'. Preserve key numbers and facts.\n\nContent:\n$input"
            }
        ),
        AiToolPreset(
            id = "rewrite",
            title = "Rewrite & Polish",
            subtitle = "Improve clarity, grammar, and tone",
            group = ToolGroup.EVERYDAY,
            inputHint = "Paste your draft message, email, or paragraph...",
            systemPrompt = "You are a skilled editor. Return the improved text cleanly without extra preamble.",
            sampling = SamplingParameters.BALANCED,
            secondaryLabel = "Tone",
            secondaryOptions = listOf("Clear & Concise", "Professional", "Friendly & Casual", "Shorter"),
            buildUserPrompt = { input, option ->
                "Rewrite the following text with a '$option' tone. Fix grammar and clarity while keeping the meaning.\n\nDraft:\n$input"
            }
        ),
        AiToolPreset(
            id = "translate",
            title = "Translate Offline",
            subtitle = "Private offline translation in any language",
            group = ToolGroup.EVERYDAY,
            inputHint = "Enter text to translate...",
            systemPrompt = "You are a precise translator. Output a natural, accurate translation.",
            sampling = SamplingParameters.PRECISE,
            secondaryLabel = "Target Language",
            secondaryOptions = listOf("English", "Hindi", "Spanish", "French", "German", "Japanese", "Chinese"),
            buildUserPrompt = { input, option ->
                "Translate the following text naturally into $option:\n\n$input"
            }
        ),
        AiToolPreset(
            id = "explain",
            title = "Explain Simply",
            subtitle = "Break down complex concepts cleanly",
            group = ToolGroup.EVERYDAY,
            inputHint = "Paste a concept, technical paragraph, or question...",
            systemPrompt = "You explain complex topics clearly using plain language and concrete examples.",
            sampling = SamplingParameters.BALANCED,
            secondaryLabel = "Depth",
            secondaryOptions = listOf("Simple (ELI5)", "Practical Overview", "Deep Technical"),
            buildUserPrompt = { input, option ->
                "Explain the following at a '$option' level:\n\n$input"
            }
        ),
        AiToolPreset(
            id = "reply",
            title = "Quick Reply Draft",
            subtitle = "Draft replies to emails or chat messages",
            group = ToolGroup.EVERYDAY,
            inputHint = "Paste the message you received + any quick intent...",
            systemPrompt = "You draft helpful, natural replies ready to send immediately.",
            sampling = SamplingParameters.BALANCED,
            secondaryLabel = "Intent",
            secondaryOptions = listOf("Polite Accept", "Polite Decline", "Ask Follow-Up", "Short Acknowledgement"),
            buildUserPrompt = { input, option ->
                "Draft a reply with intent '$option' to the following message:\n\n$input"
            }
        ),

        // Coding Studio Tools
        AiToolPreset(
            id = "code_generate",
            title = "Generate Code",
            subtitle = "Write clean functions, classes, or scripts",
            group = ToolGroup.CODING,
            inputHint = "Describe what you want to build (inputs, outputs, constraints)...",
            systemPrompt = "You are an expert software engineer. Write clean, idiomatic, production-ready code inside fenced markdown blocks with brief usage notes.",
            sampling = SamplingParameters.CODING,
            secondaryLabel = "Language",
            secondaryOptions = listOf("Kotlin", "Python", "TypeScript", "Java", "C++", "Rust", "SQL"),
            buildUserPrompt = { input, option ->
                "Write clean, idiomatic $option code for the following requirement. Include edge-case handling.\n\nRequirement:\n$input"
            }
        ),
        AiToolPreset(
            id = "code_debug",
            title = "Debug & Fix",
            subtitle = "Find root cause and patch bugs or stacktraces",
            group = ToolGroup.CODING,
            inputHint = "Paste buggy code and/or the error message / stacktrace...",
            systemPrompt = "You are a senior debugging engineer. Identify the exact root cause first, then provide the corrected code in a fenced code block.",
            sampling = SamplingParameters.CODING,
            secondaryLabel = "Focus",
            secondaryOptions = listOf("Find & Fix Bug", "Null/Crash Safety", "Concurrency / Async", "Performance Leak"),
            buildUserPrompt = { input, option ->
                "Debug the following with focus on '$option'. Explain the root cause briefly and provide the fixed code:\n\n$input"
            }
        ),
        AiToolPreset(
            id = "code_explain",
            title = "Explain Code",
            subtitle = "Walk through logic, complexity, and edge cases",
            group = ToolGroup.CODING,
            inputHint = "Paste any code snippet to understand...",
            systemPrompt = "You explain code clearly line-by-line or block-by-block, highlighting time/space complexity and gotchas.",
            sampling = SamplingParameters.PRECISE,
            secondaryLabel = "Style",
            secondaryOptions = listOf("Step-by-Step Walkthrough", "Architecture & Complexity", "Security & Edge Cases"),
            buildUserPrompt = { input, option ->
                "Explain this code ($option):\n\n$input"
            }
        ),
        AiToolPreset(
            id = "code_refactor",
            title = "Refactor & Optimize",
            subtitle = "Improve readability, idioms, and performance",
            group = ToolGroup.CODING,
            inputHint = "Paste code to refactor or optimize...",
            systemPrompt = "You refactor code to be cleaner, safer, and faster while preserving exact behavior. Output the refactored code in a fenced block and list key improvements.",
            sampling = SamplingParameters.CODING,
            secondaryLabel = "Goal",
            secondaryOptions = listOf("Clean & Idiomatic", "Faster / Lower Memory", "Add Types & Error Handling"),
            buildUserPrompt = { input, option ->
                "Refactor the following code with goal '$option':\n\n$input"
            }
        ),
        AiToolPreset(
            id = "code_tests",
            title = "Write Unit Tests",
            subtitle = "Generate unit tests covering edge cases",
            group = ToolGroup.CODING,
            inputHint = "Paste the function or class to test...",
            systemPrompt = "You write thorough, deterministic unit tests covering normal cases, boundaries, and failure paths.",
            sampling = SamplingParameters.CODING,
            secondaryLabel = "Framework",
            secondaryOptions = listOf("JUnit / Kotlin", "pytest", "Jest / Vitest", "Auto-detect"),
            buildUserPrompt = { input, option ->
                "Write unit tests using '$option' covering happy paths and edge cases for:\n\n$input"
            }
        )
    )

    fun byId(id: String): AiToolPreset? = all.firstOrNull { it.id == id }
}
