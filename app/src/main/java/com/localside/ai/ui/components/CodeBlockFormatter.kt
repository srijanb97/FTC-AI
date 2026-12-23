package com.localside.ai.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

/**
 * Universal, model-agnostic code block normalizer & lightweight syntax highlighter for Neo.
 *
 * Small / quantized on-device models (e.g., Qwen 3 0.6B INT4) frequently emit malformed or unfenced
 * code such as:
 * - `python printf("xyz")` (naked language prefix + code, no backticks)
 * - `` `python print("xyz")` `` (single backticks around language + code)
 * - ``Here is the code: ```python print("xyz")``` `` (inline/single-line fences)
 * - `` ```python print("xyz")\n... `` (missing newline after language tag)
 * - `print("xyz")``` ` (trailing closing fence on the code line)
 * - `~~~python\nprint("xyz")\n~~~` (tilde fences)
 * - `python\nprint("xyz")` (standalone language label line followed by code)
 *
 * [normalizeCodeFences] cleanly converts all of these into canonical fenced markdown blocks
 * (` ```lang\ncode\n``` `) while strictly guarding against false positives on normal English prose
 * like "Python is a popular programming language" or "Go to the store".
 */
object CodeBlockNormalizer {

    private val LANGUAGE_ALIASES: Map<String, String> = mapOf(
        "python" to "python", "py" to "python", "python3" to "python",
        "kotlin" to "kotlin", "kt" to "kotlin", "kts" to "kotlin",
        "java" to "java",
        "javascript" to "javascript", "js" to "javascript", "jsx" to "javascript", "mjs" to "javascript",
        "typescript" to "typescript", "ts" to "typescript", "tsx" to "typescript",
        "c" to "c", "h" to "c",
        "cpp" to "cpp", "c++" to "cpp", "cxx" to "cpp", "cc" to "cpp", "hpp" to "cpp",
        "csharp" to "csharp", "c#" to "csharp", "cs" to "csharp",
        "go" to "go", "golang" to "go",
        "rust" to "rust", "rs" to "rust",
        "swift" to "swift",
        "dart" to "dart",
        "ruby" to "ruby", "rb" to "ruby",
        "php" to "php",
        "perl" to "perl",
        "scala" to "scala",
        "lua" to "lua",
        "r" to "r",
        "matlab" to "matlab",
        "bash" to "bash", "sh" to "bash", "shell" to "bash", "zsh" to "bash",
        "powershell" to "powershell", "ps1" to "powershell", "cmd" to "cmd", "bat" to "bat",
        "sql" to "sql", "mysql" to "sql", "postgresql" to "sql", "postgres" to "sql", "sqlite" to "sql",
        "html" to "html", "xml" to "xml", "svg" to "xml",
        "css" to "css", "scss" to "scss", "sass" to "sass",
        "json" to "json", "yaml" to "yaml", "yml" to "yaml", "toml" to "toml", "ini" to "ini",
        "dockerfile" to "dockerfile", "makefile" to "makefile", "gradle" to "gradle",
        "graphql" to "graphql", "regex" to "regex", "latex" to "latex", "tex" to "tex",
        "markdown" to "markdown", "md" to "markdown", "diff" to "diff", "csv" to "csv"
    )

    // Languages that are also very common single English words ("go", "r", "c") need extra care
    // on standalone language lines unless followed by unmistakable code.
    private val AMBIGUOUS_ENGLISH_WORDS = setOf("go", "r", "c", "h", "cs", "rs", "md", "sh")

    private val FUNC_CALL_REGEX = Regex("""[A-Za-z_][A-Za-z0-9_.]*\([^)\n]*\)""")
    private val ASSIGNMENT_REGEX = Regex("""[A-Za-z_][A-Za-z0-9_]*\s*=\s*[^=\s]""")
    private val STRONG_CODE_PREFIXES = listOf(
        "def ", "class ", "import ", "from ", "return ", "yield ", "raise ", "with ", "lambda ",
        "fun ", "val ", "var ", "const ", "let ", "function ", "async ", "await ", "export ",
        "public ", "private ", "protected ", "static ", "void ", "int ", "float ", "double ",
        "char ", "bool ", "boolean ", "string ", "struct ", "enum ", "impl ", "fn ", "pub ",
        "package ", "using ", "namespace ", "#include", "#define", "#!/",
        "for ", "for(", "while ", "while(", "if(", "elif ", "switch ", "switch(", "try:",
        "except ", "catch(", "catch ", "finally:", "print(", "printf(", "println(", "console.",
        "System.", "std::", "SELECT ", "INSERT ", "UPDATE ", "DELETE ", "CREATE ", "ALTER ", "DROP ",
        "git ", "npm ", "npx ", "yarn ", "pnpm ", "pip ", "pip3 ", "python ", "python3 ",
        "node ", "cargo ", "gradle ", "./gradlew", "docker ", "kubectl ", "curl ", "wget ",
        "sudo ", "chmod ", "chown ", "mkdir ", "rm ", "cp ", "mv ", "ls ", "cd ", "echo ", "cat "
    )

    fun canonicalLanguage(rawToken: String): String? {
        val cleaned = rawToken.trim().trimEnd(':').lowercase()
        return LANGUAGE_ALIASES[cleaned]
    }

    /**
     * Strict heuristic to decide whether a line is genuinely code rather than natural English prose.
     * Prevents false positives like "Python is a great language" or "Go to the store".
     */
    fun looksLikeCode(line: String, languageHint: String? = null): Boolean {
        val t = line.trim()
        if (t.isEmpty()) return false

        // Format-specific structural lines (JSON, HTML/XML, CSS, YAML)
        if (languageHint == "json" && (t.startsWith("{") || t.startsWith("["))) return true
        if ((languageHint == "html" || languageHint == "xml") && t.startsWith("<") && t.contains(">")) return true
        if (languageHint == "css" && t.contains("{") && (t.contains(":") || t.endsWith("{"))) return true
        if (languageHint == "yaml" && Regex("""^[A-Za-z0-9_-]+:\s*\S+""").matches(t)) return true

        // Strong code prefixes (keywords, CLI commands, SQL verbs, preprocessor directives)
        if (STRONG_CODE_PREFIXES.any { prefix ->
                if (prefix.first().isUpperCase() && prefix.trim().all { it.isUpperCase() }) {
                    t.startsWith(prefix, ignoreCase = true)
                } else {
                    t.startsWith(prefix)
                }
            }
        ) {
            return true
        }

        // Function/method invocation like print("xyz"), printf("xyz"), foo.bar(1, 2)
        if (FUNC_CALL_REGEX.containsMatchIn(t)) {
            return true
        }

        // Assignments like x = 42, name = "Neo"
        if (ASSIGNMENT_REGEX.containsMatchIn(t)) {
            return true
        }

        // Unmistakable programming syntax tokens
        val hasStrongSyntax = t.endsWith(";") ||
            t.endsWith("{") ||
            t == "}" ||
            t.startsWith("}") ||
            t.contains("=>") ||
            t.contains("->") ||
            t.contains("::") ||
            t.contains("==") ||
            t.contains("!=") ||
            t.contains("<=") ||
            t.contains(">=") ||
            t.contains("//") ||
            t.contains("/*") ||
            t.contains("</") ||
            t.contains("/>") ||
            (t.startsWith("@") && t.length > 2 && t[1].isLetter())

        if (hasStrongSyntax) return true

        // Python-style control headers ending with ':' (e.g., "for x in range(5):", "if x > 0:")
        if (t.endsWith(":") && (t.startsWith("if ") || t.startsWith("elif ") || t.startsWith("else:") ||
                t.startsWith("for ") || t.startsWith("while ") || t.startsWith("def ") ||
                t.startsWith("class ") || t.startsWith("try:") || t.startsWith("except"))
        ) {
            return true
        }

        return false
    }

    /**
     * Normalizes malformed/inline/tilde/naked code blocks into canonical fenced markdown blocks
     * (` ```lang\n...\n``` `) while preserving existing clean code blocks, display math (`$$...$$`),
     * and regular prose untouched.
     */
    fun normalizeCodeFences(raw: String): String {
        if (raw.isEmpty()) return raw

        val sourceLines = raw.lines()
        val out = mutableListOf<String>()
        var inFence = false
        var fenceChar = '`'
        var inMath = false
        var mathClose = "$$"
        var idx = 0

        while (idx < sourceLines.size) {
            val line = sourceLines[idx]
            val trimmed = line.trim()
            val trimmedStart = line.trimStart()

            // 1. Inside an already-open fenced code block
            if (inFence) {
                val closeMarker = if (fenceChar == '`') "```" else "~~~"
                if (trimmedStart.startsWith(closeMarker)) {
                    out += "```"
                    inFence = false
                    val trailing = trimmedStart.dropWhile { it == fenceChar }.trim()
                    if (trailing.isNotEmpty()) {
                        out += trailing
                    }
                } else {
                    val trailingIdx = line.lastIndexOf(closeMarker)
                    if (trailingIdx > 0 && line.substring(trailingIdx + 3).isBlank()) {
                        // Model put closing ``` at the end of the last code line (e.g. `print("xyz")``` `)
                        val codePart = line.substring(0, trailingIdx).trimEnd()
                        if (codePart.isNotEmpty()) out += codePart
                        out += "```"
                        inFence = false
                    } else {
                        out += line
                    }
                }
                idx++
                continue
            }

            // 2. Preserve display math blocks verbatim
            if (inMath) {
                out += line
                if (line.contains(mathClose)) inMath = false
                idx++
                continue
            }
            if ((trimmed.startsWith("$$") && !(trimmed.endsWith("$$") && trimmed.length > 4)) ||
                (trimmed.startsWith("\\[") && !(trimmed.endsWith("\\]") && trimmed.length > 4))
            ) {
                inMath = true
                mathClose = if (trimmed.startsWith("$$")) "$$" else "\\]"
                out += line
                idx++
                continue
            }
            if ((trimmed.startsWith("$$") && trimmed.endsWith("$$") && trimmed.length > 4) ||
                (trimmed.startsWith("\\[") && trimmed.endsWith("\\]") && trimmed.length > 4)
            ) {
                out += line
                idx++
                continue
            }

            // 3. Opening fence at start of line (``` or ~~~) — handle single-line & missing-newline code!
            if (trimmedStart.startsWith("```") || trimmedStart.startsWith("~~~")) {
                val ch = trimmedStart[0]
                val marker = if (ch == '`') "```" else "~~~"
                val afterOpen = trimmedStart.dropWhile { it == ch }
                val closeIdx = afterOpen.indexOf(marker)
                if (closeIdx >= 0) {
                    // Single-line fenced block: ```python print("xyz")```
                    val inside = afterOpen.substring(0, closeIdx).trim()
                    val trailing = afterOpen.substring(closeIdx + 3).trim()
                    val (lang, code) = splitLangAndInlineCode(inside)
                    if (code.isNotEmpty()) {
                        out += "```$lang"
                        out += code
                        out += "```"
                    }
                    if (trailing.isNotEmpty()) out += trailing
                } else {
                    val (lang, firstLineCode) = splitLangAndInlineCode(afterOpen.trim())
                    out += "```$lang"
                    if (firstLineCode.isNotEmpty()) {
                        out += firstLineCode
                    }
                    inFence = true
                    fenceChar = ch
                }
                idx++
                continue
            }

            // 4. Mid-line fenced code block (e.g. `Here is the code: ```python print("xyz")``` `)
            val midTick = line.indexOf("```")
            if (midTick > 0) {
                val before = line.substring(0, midTick).trimEnd()
                val afterOpen = line.substring(midTick + 3)
                val closeIdx = afterOpen.indexOf("```")
                if (before.isNotEmpty()) out += before
                if (closeIdx >= 0) {
                    val inside = afterOpen.substring(0, closeIdx).trim()
                    val trailing = afterOpen.substring(closeIdx + 3).trim()
                    val (lang, code) = splitLangAndInlineCode(inside)
                    if (code.isNotEmpty()) {
                        out += "```$lang"
                        out += code
                        out += "```"
                    }
                    if (trailing.isNotEmpty()) out += trailing
                } else {
                    val (lang, firstLineCode) = splitLangAndInlineCode(afterOpen.trim())
                    out += "```$lang"
                    if (firstLineCode.isNotEmpty()) out += firstLineCode
                    inFence = true
                    fenceChar = '`'
                }
                idx++
                continue
            }

            // 5. Single-backtick language-prefixed line: `python print("xyz")`
            if (trimmed.length > 4 && trimmed.startsWith("`") && trimmed.endsWith("`") &&
                !trimmed.startsWith("``") && trimmed.count { it == '`' } == 2
            ) {
                val inner = trimmed.substring(1, trimmed.length - 1).trim()
                val naked = parseNakedLangAndCode(inner)
                if (naked != null) {
                    out += "```${naked.first}"
                    out += naked.second
                    out += "```"
                    idx++
                    continue
                }
            }

            // 6. Naked inline `<lang> <code>` (e.g., `python printf("xyz")`, `js console.log("hi")`)
            val nakedInline = parseNakedLangAndCode(trimmed)
            if (nakedInline != null) {
                val (lang, firstCodeLine) = nakedInline
                out += "```$lang"
                out += firstCodeLine
                idx++
                // Consume any immediate continuation lines that are indented or look like code
                while (idx < sourceLines.size) {
                    val nextLine = sourceLines[idx]
                    val nextTrimmed = nextLine.trim()
                    if (nextTrimmed.isEmpty()) break
                    if (nextTrimmed.startsWith("```") || nextTrimmed.startsWith("~~~")) break
                    val isIndented = nextLine.startsWith("  ") || nextLine.startsWith("\t")
                    if (isIndented || looksLikeCode(nextLine, lang)) {
                        out += nextLine
                        idx++
                    } else {
                        break
                    }
                }
                out += "```"
                continue
            }

            // 7. Standalone `<lang>` line followed immediately by code lines:
            //    python
            //    def hello():
            //        print("xyz")
            val standaloneLang = canonicalLanguage(trimmed)
            if (standaloneLang != null &&
                !trimmed.contains(' ') &&
                idx + 1 < sourceLines.size
            ) {
                val nextLine = sourceLines[idx + 1]
                val nextTrimmed = nextLine.trim()
                val isAmbiguous = trimmed.lowercase().trimEnd(':') in AMBIGUOUS_ENGLISH_WORDS
                if (nextTrimmed.isNotEmpty() &&
                    !nextTrimmed.startsWith("```") &&
                    looksLikeCode(nextLine, standaloneLang) &&
                    (!isAmbiguous || trimmed.endsWith(":") || nextLine.startsWith("  ") || FUNC_CALL_REGEX.containsMatchIn(nextTrimmed))
                ) {
                    out += "```$standaloneLang"
                    idx++
                    while (idx < sourceLines.size) {
                        val codeLine = sourceLines[idx]
                        val codeTrimmed = codeLine.trim()
                        if (codeTrimmed.isEmpty()) {
                            // Keep a single blank line inside the block ONLY if followed by indented/code line
                            val afterBlank = sourceLines.getOrNull(idx + 1)
                            if (afterBlank != null &&
                                (afterBlank.startsWith("  ") || afterBlank.startsWith("\t") || looksLikeCode(afterBlank, standaloneLang))
                            ) {
                                out += ""
                                idx++
                                continue
                            }
                            break
                        }
                        if (codeTrimmed.startsWith("```") || codeTrimmed.startsWith("~~~")) break
                        val isIndented = codeLine.startsWith("  ") || codeLine.startsWith("\t")
                        if (isIndented || looksLikeCode(codeLine, standaloneLang)) {
                            out += codeLine
                            idx++
                        } else {
                            break
                        }
                    }
                    out += "```"
                    continue
                }
            }

            out += line
            idx++
        }

        return out.joinToString("\n")
    }

    /**
     * Splits text right after opening ``` into (language, optionalFirstCodeLine).
     * e.g. `"python"` -> `("python", "")`
     * e.g. `"python print(\"xyz\")"` -> `("python", "print(\"xyz\")")`
     * e.g. `"print(\"xyz\")"` -> `("", "print(\"xyz\")")`
     */
    private fun splitLangAndInlineCode(afterOpen: String): Pair<String, String> {
        val trimmed = afterOpen.trim()
        if (trimmed.isEmpty()) return "" to ""
        val spaceIdx = trimmed.indexOfFirst { it.isWhitespace() }
        if (spaceIdx < 0) {
            val lang = canonicalLanguage(trimmed)
            return if (lang != null) {
                lang to ""
            } else if (looksLikeCode(trimmed)) {
                "" to trimmed
            } else {
                trimmed to ""
            }
        }
        val firstToken = trimmed.substring(0, spaceIdx)
        val rest = trimmed.substring(spaceIdx + 1).trim()
        val lang = canonicalLanguage(firstToken)
        return if (lang != null) {
            lang to rest
        } else {
            "" to trimmed
        }
    }

    /**
     * Parses a naked line like `python printf("xyz")` or `python: print("xyz")` into
     * `("python", "printf(\"xyz\")")`, returning null if it looks like normal English prose.
     */
    private fun parseNakedLangAndCode(trimmedLine: String): Pair<String, String>? {
        val spaceIdx = trimmedLine.indexOfFirst { it.isWhitespace() }
        if (spaceIdx <= 0) return null
        val firstToken = trimmedLine.substring(0, spaceIdx)
        val lang = canonicalLanguage(firstToken) ?: return null
        val rest = trimmedLine.substring(spaceIdx + 1).trim()
        if (rest.isEmpty()) return null

        // Extra guard for single-letter/common-word language names ("Go", "C", "R"):
        // require strong code syntax so "Go home" or "R is great" never falsely triggers.
        val rawLower = firstToken.trimEnd(':').lowercase()
        if (rawLower in AMBIGUOUS_ENGLISH_WORDS) {
            val strongSignal = FUNC_CALL_REGEX.containsMatchIn(rest) ||
                rest.endsWith(";") ||
                rest.startsWith("#include") ||
                rest.startsWith("func ") ||
                rest.startsWith("package ") ||
                rest.contains("<-") ||
                rest.contains(":=")
            if (!strongSignal) return null
        }

        return if (looksLikeCode(rest, lang)) lang to rest else null
    }
}

/**
 * Fast, zero-dependency, single-pass syntax highlighter for [CodeBlockCard].
 * Runs in O(N) time with zero regex backtracking, safe at 60fps during live streaming.
 */
object CodeSyntaxHighlighter {

    private val COMMON_KEYWORDS = setOf(
        // Python
        "def", "class", "return", "import", "from", "as", "if", "elif", "else", "for", "while",
        "in", "not", "and", "or", "is", "try", "except", "finally", "with", "yield", "lambda",
        "pass", "break", "continue", "raise", "assert", "del", "global", "nonlocal", "async", "await",
        "True", "False", "None",
        // Kotlin / Java / C / C++ / C# / Swift / Go / Rust / JS / TS
        "fun", "val", "var", "const", "let", "function", "object", "interface", "sealed", "data",
        "override", "open", "abstract", "private", "public", "protected", "internal", "static",
        "final", "void", "int", "long", "float", "double", "char", "bool", "boolean", "string",
        "String", "struct", "enum", "union", "typedef", "namespace", "using", "package", "new",
        "this", "super", "null", "nil", "true", "false", "switch", "case", "default", "do",
        "throw", "throws", "catch", "when", "typeof", "instanceof", "export", "extends", "implements",
        "fn", "pub", "mut", "impl", "trait", "match", "mod", "use", "crate", "self", "Self",
        "func", "defer", "go", "chan", "select", "range", "type", "map",
        // SQL
        "SELECT", "FROM", "WHERE", "INSERT", "INTO", "VALUES", "UPDATE", "SET", "DELETE",
        "CREATE", "TABLE", "ALTER", "DROP", "JOIN", "LEFT", "RIGHT", "INNER", "OUTER", "ON",
        "GROUP", "BY", "ORDER", "ASC", "DESC", "LIMIT", "AS", "AND", "OR", "NOT", "NULL", "DISTINCT"
    )

    private val HASH_COMMENT_LANGS = setOf("python", "bash", "ruby", "perl", "yaml", "toml", "ini", "r", "dockerfile", "makefile")
    private val DASH_COMMENT_LANGS = setOf("sql", "lua")

    fun highlight(
        code: String,
        language: String,
        isDark: Boolean
    ): AnnotatedString {
        val lang = language.lowercase()
        val keywordColor = if (isDark) Color(0xFFC084FC) else Color(0xFF7C3AED)
        val stringColor = if (isDark) Color(0xFF86EFAC) else Color(0xFF15803D)
        val numberColor = if (isDark) Color(0xFFFBBF24) else Color(0xFFC2410C)
        val commentColor = if (isDark) Color(0xFF6B7280) else Color(0xFF64748B)
        val funcColor = if (isDark) Color(0xFF60A5FA) else Color(0xFF2563EB)
        val typeOrDirectiveColor = if (isDark) Color(0xFF38BDF8) else Color(0xFF0369A1)

        val supportsHashComments = lang in HASH_COMMENT_LANGS || lang == "code"
        val supportsDashComments = lang in DASH_COMMENT_LANGS

        return buildAnnotatedString {
            var i = 0
            val len = code.length

            while (i < len) {
                val ch = code[i]

                // Line comment: // ...
                if (ch == '/' && i + 1 < len && code[i + 1] == '/') {
                    val end = code.indexOf('\n', i).let { if (it < 0) len else it }
                    withStyle(SpanStyle(color = commentColor, fontStyle = FontStyle.Italic)) {
                        append(code.substring(i, end))
                    }
                    i = end
                    continue
                }

                // Block comment: /* ... */
                if (ch == '/' && i + 1 < len && code[i + 1] == '*') {
                    val end = code.indexOf("*/", i + 2).let { if (it < 0) len else it + 2 }
                    withStyle(SpanStyle(color = commentColor, fontStyle = FontStyle.Italic)) {
                        append(code.substring(i, end))
                    }
                    i = end
                    continue
                }

                // SQL/Lua line comment: -- ...
                if (supportsDashComments && ch == '-' && i + 1 < len && code[i + 1] == '-') {
                    val end = code.indexOf('\n', i).let { if (it < 0) len else it }
                    withStyle(SpanStyle(color = commentColor, fontStyle = FontStyle.Italic)) {
                        append(code.substring(i, end))
                    }
                    i = end
                    continue
                }

                // Preprocessor directive (#include / #define) vs hash comment (# ...)
                if (ch == '#') {
                    if (code.startsWith("#include", i) || code.startsWith("#define", i) || code.startsWith("#pragma", i)) {
                        val end = code.indexOfFirstAfter(i) { it.isWhitespace() }
                        withStyle(SpanStyle(color = typeOrDirectiveColor, fontWeight = FontWeight.Medium)) {
                            append(code.substring(i, end))
                        }
                        i = end
                        continue
                    } else if (supportsHashComments) {
                        val end = code.indexOf('\n', i).let { if (it < 0) len else it }
                        withStyle(SpanStyle(color = commentColor, fontStyle = FontStyle.Italic)) {
                            append(code.substring(i, end))
                        }
                        i = end
                        continue
                    }
                }

                // String literal: "...", '...', `...`
                if (ch == '"' || ch == '\'' || ch == '`') {
                    val start = i
                    i++
                    while (i < len) {
                        if (code[i] == '\\' && i + 1 < len) {
                            i += 2
                            continue
                        }
                        if (code[i] == ch) {
                            i++
                            break
                        }
                        if (code[i] == '\n' && ch != '`') break
                        i++
                    }
                    withStyle(SpanStyle(color = stringColor)) {
                        append(code.substring(start, i))
                    }
                    continue
                }

                // Numbers
                if (ch.isDigit() && (i == 0 || !code[i - 1].isLetterOrDigit() && code[i - 1] != '_')) {
                    val start = i
                    while (i < len && (code[i].isLetterOrDigit() || code[i] == '.' || code[i] == '_')) {
                        i++
                    }
                    withStyle(SpanStyle(color = numberColor)) {
                        append(code.substring(start, i))
                    }
                    continue
                }

                // Identifiers, keywords, and function calls
                if (ch.isLetter() || ch == '_') {
                    val start = i
                    while (i < len && (code[i].isLetterOrDigit() || code[i] == '_')) {
                        i++
                    }
                    val word = code.substring(start, i)
                    val isSqlKeyword = lang == "sql" && word.uppercase() in COMMON_KEYWORDS
                    val isKeyword = word in COMMON_KEYWORDS || isSqlKeyword
                    val isFuncCall = i < len && code[i] == '('
                    when {
                        isKeyword -> withStyle(SpanStyle(color = keywordColor, fontWeight = FontWeight.Medium)) {
                            append(word)
                        }
                        isFuncCall -> withStyle(SpanStyle(color = funcColor)) {
                            append(word)
                        }
                        else -> append(word)
                    }
                    continue
                }

                append(ch)
                i++
            }
        }
    }

    private inline fun String.indexOfFirstAfter(start: Int, predicate: (Char) -> Boolean): Int {
        var idx = start
        while (idx < length) {
            if (predicate(this[idx])) return idx
            idx++
        }
        return length
    }
}
