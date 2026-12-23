package com.localside.ai.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Lightweight, 100% offline LaTeX AST and native Jetpack Compose renderer for Neo.
 *
 * Designed for smooth 60fps rendering during live 45 tok/s streaming with zero WebView overhead:
 * - Parses `\frac`, `\sqrt`, nested `^{...}` / `_{...}`, Greek letters, calculus/algebra operators,
 *   `\text{...}`, `\mathbb{...}`, accents (`\hat`, `\bar`, `\vec`), `\\` aligned lines, and matrices.
 * - Renders display equations (`$$...$$`, `\[...\]`) in clean cards with real stacked fractions,
 *   crisp fraction bars, and horizontal scrolling for wide equations.
 * - Renders inline math (`$...$`, `\(...\)`) using native Compose superscripts/subscripts while
 *   preserving literal prices like `$100` or `$5 to $10`.
 */
sealed interface MathNode {
    data class Row(val children: List<MathNode>) : MathNode
    data class Text(
        val value: String,
        val italic: Boolean = false,
        val bold: Boolean = false
    ) : MathNode
    data class Operator(val symbol: String) : MathNode
    data class Fraction(val numerator: MathNode, val denominator: MathNode) : MathNode
    data class Radical(val radicand: MathNode, val index: MathNode? = null) : MathNode
    data class Script(
        val base: MathNode,
        val superscript: MathNode? = null,
        val subscript: MathNode? = null
    ) : MathNode
    data class Accent(val base: MathNode, val mark: String) : MathNode
    data class Matrix(
        val rows: List<List<MathNode>>,
        val leftDelim: String,
        val rightDelim: String
    ) : MathNode
}

object LatexMathParser {

    private val SYMBOL_MAP = mapOf(
        // Arithmetic & binary operators
        "cdot" to "·",
        "times" to "×",
        "div" to "÷",
        "pm" to "±",
        "mp" to "∓",
        "ast" to "∗",
        "star" to "⋆",
        "circ" to "∘",
        "bullet" to "•",
        "oplus" to "⊕",
        "otimes" to "⊗",
        // Relations
        "neq" to "≠",
        "ne" to "≠",
        "leq" to "≤",
        "le" to "≤",
        "geq" to "≥",
        "ge" to "≥",
        "approx" to "≈",
        "equiv" to "≡",
        "cong" to "≅",
        "sim" to "∼",
        "simeq" to "≃",
        "propto" to "∝",
        "ll" to "≪",
        "gg" to "≫",
        "perp" to "⊥",
        "parallel" to "∥",
        "mid" to "∣",
        // Calculus & big operators
        "int" to "∫",
        "iint" to "∬",
        "iiint" to "∭",
        "oint" to "∮",
        "sum" to "∑",
        "prod" to "∏",
        "partial" to "∂",
        "nabla" to "∇",
        "infty" to "∞",
        // Arrows
        "to" to "→",
        "rightarrow" to "→",
        "longrightarrow" to "⟶",
        "leftarrow" to "←",
        "longleftarrow" to "⟵",
        "leftrightarrow" to "↔",
        "Rightarrow" to "⇒",
        "implies" to "⇒",
        "Leftarrow" to "⇐",
        "Leftrightarrow" to "⇔",
        "iff" to "⇔",
        "mapsto" to "↦",
        "uparrow" to "↑",
        "downarrow" to "↓",
        // Sets & logic
        "in" to "∈",
        "notin" to "∉",
        "ni" to "∋",
        "subset" to "⊂",
        "subseteq" to "⊆",
        "supset" to "⊃",
        "supseteq" to "⊇",
        "cup" to "∪",
        "cap" to "∩",
        "setminus" to "∖",
        "emptyset" to "∅",
        "varnothing" to "∅",
        "forall" to "∀",
        "exists" to "∃",
        "nexists" to "∄",
        "neg" to "¬",
        "lnot" to "¬",
        "land" to "∧",
        "wedge" to "∧",
        "lor" to "∨",
        "vee" to "∨",
        "therefore" to "∴",
        "because" to "∵",
        // Geometry & misc
        "angle" to "∠",
        "triangle" to "△",
        "degree" to "°",
        "prime" to "′",
        "dots" to "…",
        "ldots" to "…",
        "cdots" to "⋯",
        "vdots" to "⋮",
        "ddots" to "⋱",
        "hbar" to "ℏ",
        "ell" to "ℓ",
        "Re" to "ℜ",
        "Im" to "ℑ",
        "aleph" to "ℵ",
        "langle" to "⟨",
        "rangle" to "⟩",
        "lfloor" to "⌊",
        "rfloor" to "⌋",
        "lceil" to "⌈",
        "rceil" to "⌉",
        // Greek lowercase
        "alpha" to "α",
        "beta" to "β",
        "gamma" to "γ",
        "delta" to "δ",
        "epsilon" to "ε",
        "varepsilon" to "ε",
        "zeta" to "ζ",
        "eta" to "η",
        "theta" to "θ",
        "vartheta" to "ϑ",
        "iota" to "ι",
        "kappa" to "κ",
        "lambda" to "λ",
        "mu" to "μ",
        "nu" to "ν",
        "xi" to "ξ",
        "pi" to "π",
        "varpi" to "ϖ",
        "rho" to "ρ",
        "varrho" to "ϱ",
        "sigma" to "σ",
        "varsigma" to "ς",
        "tau" to "τ",
        "upsilon" to "υ",
        "phi" to "φ",
        "varphi" to "φ",
        "chi" to "χ",
        "psi" to "ψ",
        "omega" to "ω",
        // Greek uppercase
        "Gamma" to "Γ",
        "Delta" to "Δ",
        "Theta" to "Θ",
        "Lambda" to "Λ",
        "Xi" to "Ξ",
        "Pi" to "Π",
        "Sigma" to "Σ",
        "Upsilon" to "Υ",
        "Phi" to "Φ",
        "Psi" to "Ψ",
        "Omega" to "Ω"
    )

    private val NAMED_FUNCTIONS = setOf(
        "sin", "cos", "tan", "cot", "sec", "csc",
        "arcsin", "arccos", "arctan", "sinh", "cosh", "tanh",
        "log", "ln", "lg", "exp", "lim", "limsup", "liminf",
        "max", "min", "sup", "inf", "arg", "deg", "det", "dim",
        "gcd", "hom", "ker", "Pr", "mod", "bmod", "pmod"
    )

    private val SPACED_BINARY_OPERATORS = setOf(
        "=", "+", "−", "·", "×", "÷", "±", "∓",
        "≠", "≤", "≥", "≈", "≡", "≅", "∼", "≃", "∝", "≪", "≫",
        "→", "⟶", "←", "⟵", "↔", "⇒", "⇐", "⇔", "↦",
        "∈", "∉", "⊂", "⊆", "⊃", "⊇", "∪", "∩", "∧", "∨", "<", ">"
    )

    private val BLACKBOARD_MAP = mapOf(
        'R' to "ℝ",
        'N' to "ℕ",
        'Z' to "ℤ",
        'Q' to "ℚ",
        'C' to "ℂ",
        'P' to "ℙ",
        'E' to "𝔼",
        'F' to "𝔽"
    )

    private val SUPERSCRIPT_UNICODE = mapOf(
        '0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴',
        '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹',
        '+' to '⁺', '-' to '⁻', '−' to '⁻', '=' to '⁼', '(' to '⁽', ')' to '⁾',
        'n' to 'ⁿ', 'i' to 'ⁱ', 'x' to 'ˣ', 'y' to 'ʸ', 'a' to 'ᵃ', 'b' to 'ᵇ',
        'c' to 'ᶜ', 'd' to 'ᵈ', 'e' to 'ᵉ', 'k' to 'ᵏ', 'm' to 'ᵐ', 't' to 'ᵗ',
        ' ' to ' '
    )

    private val SUBSCRIPT_UNICODE = mapOf(
        '0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄',
        '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉',
        '+' to '₊', '-' to '₋', '−' to '₋', '=' to '₌', '(' to '₍', ')' to '₎',
        'a' to 'ₐ', 'e' to 'ₑ', 'h' to 'ₕ', 'i' to 'ᵢ', 'j' to 'ⱼ', 'k' to 'ₖ',
        'l' to 'ₗ', 'm' to 'ₘ', 'n' to 'ₙ', 'o' to 'ₒ', 'p' to 'ₚ', 'r' to 'ᵣ',
        's' to 'ₛ', 't' to 'ₜ', 'u' to 'ᵤ', 'v' to 'ᵥ', 'x' to 'ₓ',
        ' ' to ' '
    )

    private val MATH_SIGNAL_REGEX = Regex("""[=+\-*/^_\\<>()\[\]\{\}α-ωΑ-Ω∫∑∏√±≤≥≠≈∞∂∇]|[a-zA-Z]""")
    private val PLAIN_PRICE_REGEX = Regex("""^\d[\d,.]*(\s+[a-zA-Z]{2,}.*)?$""")
    private val ALIGN_ENV_NAMES = setOf(
        "aligned", "align", "align*", "gather", "gather*",
        "equation", "equation*", "eqnarray", "eqnarray*", "split"
    )

    /**
     * Heuristic guard so currency expressions like `$100` or `$5 and $10` are NEVER mistaken for
     * inline LaTeX math, while `$x$`, `$C_1$`, `$y'(0) = 3$`, and `$2x + 1$` always parse as math.
     */
    fun isLikelyInlineMath(candidate: String): Boolean {
        if (candidate.isEmpty()) return false
        if (candidate.first().isWhitespace() || candidate.last().isWhitespace()) return false
        if (candidate.contains('\n')) return false

        // Reject plain prose or currency fragments like "5 and 10" or "20.50 per month"
        if (candidate.first().isDigit()) {
            val looksLikePlainPrice = PLAIN_PRICE_REGEX.matches(candidate)
            if (looksLikePlainPrice && !candidate.contains('\\') && !candidate.any { it in "=+-*/^_<>" }) {
                return false
            }
        }
        return MATH_SIGNAL_REGEX.containsMatchIn(candidate)
    }

    /**
     * Splits a display math block on top-level LaTeX line breaks (`\\`) outside matrix/cases
     * environments so multi-step aligned equations render cleanly line-by-line.
     */
    fun splitDisplayLines(rawLatex: String): List<String> {
        val cleaned = unwrapAlignEnvironment(rawLatex.trim())
        if (cleaned.isEmpty()) return emptyList()

        val lines = mutableListOf<String>()
        val current = StringBuilder()
        var envDepth = 0
        var i = 0
        while (i < cleaned.length) {
            if (cleaned.startsWith("\\begin{", i)) {
                envDepth++
                current.append("\\begin{")
                i += 7
            } else if (cleaned.startsWith("\\end{", i)) {
                envDepth = (envDepth - 1).coerceAtLeast(0)
                current.append("\\end{")
                i += 5
            } else if (envDepth == 0 && cleaned.startsWith("\\\\", i)) {
                val piece = current.toString().trim()
                if (piece.isNotEmpty()) lines += piece
                current.clear()
                i += 2
                // Skip optional spacing argument like \\[6pt]
                if (i < cleaned.length && cleaned[i] == '[') {
                    val close = cleaned.indexOf(']', i + 1)
                    if (close > i) i = close + 1
                }
            } else {
                current.append(cleaned[i])
                i++
            }
        }
        val tail = current.toString().trim()
        if (tail.isNotEmpty()) lines += tail
        return lines
    }

    private fun unwrapAlignEnvironment(raw: String): String {
        if (!raw.startsWith("\\begin{")) return raw
        val closeBrace = raw.indexOf('}', startIndex = 7)
        if (closeBrace <= 7) return raw
        val envName = raw.substring(7, closeBrace)
        if (envName !in ALIGN_ENV_NAMES) return raw
        val endTag = "\\end{$envName}"
        if (!raw.endsWith(endTag)) return raw
        val body = raw.substring(closeBrace + 1, raw.length - endTag.length).trim()
        // Alignment tab '&' outside matrix environments simply separates terms visually
        return body.replace("&", " ")
    }

    /**
     * Parses a LaTeX expression into a structured [MathNode] AST.
     */
    fun parse(latex: String): MathNode {
        val parser = RecursiveParser(latex.trim())
        return parser.parseSequence(stopAt = null)
    }

    /**
     * Converts LaTeX directly into a styled Compose [AnnotatedString] with real superscripts and
     * subscripts (ideal for inline math inside prose paragraphs).
     */
    fun toInlineAnnotatedString(
        latex: String,
        baseFontSize: TextUnit = 14.sp,
        baseBold: Boolean = false
    ): AnnotatedString {
        val ast = parse(latex)
        return buildAnnotatedString {
            appendNodeInline(ast, baseFontSize = baseFontSize, baseBold = baseBold)
        }
    }

    /**
     * Converts LaTeX into clean, readable Unicode plain text (used when copying replies or
     * rendering compact summaries).
     */
    fun toPlainUnicode(latex: String): String {
        val lines = splitDisplayLines(latex)
        if (lines.isEmpty()) return ""
        return lines.joinToString("\n") { line ->
            renderPlain(parse(line)).replace(Regex(" {2,}"), " ").trim()
        }
    }

    private fun AnnotatedString.Builder.appendNodeInline(
        node: MathNode,
        baseFontSize: TextUnit,
        baseBold: Boolean
    ) {
        when (node) {
            is MathNode.Row -> {
                node.children.forEachIndexed { idx, child ->
                    val prev = node.children.getOrNull(idx - 1)
                    if (child is MathNode.Operator && child.symbol in SPACED_BINARY_OPERATORS) {
                        val isUnaryMinus = child.symbol == "−" && (
                            prev == null ||
                                (prev is MathNode.Operator && prev.symbol in SPACED_BINARY_OPERATORS) ||
                                (prev is MathNode.Text && prev.value.endsWith("(")) ||
                                (prev is MathNode.Text && prev.value.endsWith("[")) ||
                                (prev is MathNode.Text && prev.value.endsWith(","))
                            )
                        if (isUnaryMinus) {
                            append("−")
                        } else {
                            append(" ${child.symbol} ")
                        }
                    } else {
                        appendNodeInline(child, baseFontSize, baseBold)
                    }
                }
            }
            is MathNode.Text -> {
                val weight = if (node.bold || baseBold) FontWeight.SemiBold else null
                val style = if (node.italic) FontStyle.Italic else null
                if (weight != null || style != null) {
                    withStyle(SpanStyle(fontWeight = weight, fontStyle = style)) {
                        append(node.value)
                    }
                } else {
                    append(node.value)
                }
            }
            is MathNode.Operator -> {
                if (node.symbol in setOf("∫", "∬", "∭", "∮", "∑", "∏")) {
                    append("${node.symbol} ")
                } else {
                    append(node.symbol)
                }
            }
            is MathNode.Fraction -> {
                val numSimple = isAtomic(node.numerator)
                val denSimple = isAtomic(node.denominator)
                if (!numSimple) append("(")
                appendNodeInline(node.numerator, baseFontSize, baseBold)
                if (!numSimple) append(")")
                append("/")
                if (!denSimple) append("(")
                appendNodeInline(node.denominator, baseFontSize, baseBold)
                if (!denSimple) append(")")
            }
            is MathNode.Radical -> {
                if (node.index != null) {
                    withStyle(
                        SpanStyle(
                            fontSize = baseFontSize * 0.72f,
                            baselineShift = BaselineShift.Superscript
                        )
                    ) {
                        appendNodeInline(node.index, baseFontSize * 0.72f, baseBold)
                    }
                }
                append("√")
                val simple = isAtomic(node.radicand)
                if (!simple) append("(")
                appendNodeInline(node.radicand, baseFontSize, baseBold)
                if (!simple) append(")")
            }
            is MathNode.Script -> {
                appendNodeInline(node.base, baseFontSize, baseBold)
                val scriptSize = baseFontSize * 0.74f
                node.subscript?.let { sub ->
                    withStyle(
                        SpanStyle(
                            fontSize = scriptSize,
                            baselineShift = BaselineShift.Subscript
                        )
                    ) {
                        appendNodeInline(sub, scriptSize, baseBold)
                    }
                }
                node.superscript?.let { sup ->
                    val supPlain = renderPlain(sup).trim()
                    if (supPlain == "°") {
                        append("°")
                    } else {
                        withStyle(
                            SpanStyle(
                                fontSize = scriptSize,
                                baselineShift = BaselineShift.Superscript
                            )
                        ) {
                            appendNodeInline(sup, scriptSize, baseBold)
                        }
                    }
                }
            }
            is MathNode.Accent -> {
                appendNodeInline(node.base, baseFontSize, baseBold)
                append(node.mark)
            }
            is MathNode.Matrix -> {
                append(node.leftDelim)
                node.rows.forEachIndexed { rIdx, cols ->
                    if (rIdx > 0) append("; ")
                    cols.forEachIndexed { cIdx, cell ->
                        if (cIdx > 0) append(", ")
                        appendNodeInline(cell, baseFontSize, baseBold)
                    }
                }
                append(node.rightDelim)
            }
        }
    }

    private fun renderPlain(node: MathNode): String = when (node) {
        is MathNode.Row -> buildString {
            node.children.forEachIndexed { idx, child ->
                val prev = node.children.getOrNull(idx - 1)
                if (child is MathNode.Operator && child.symbol in SPACED_BINARY_OPERATORS) {
                    val isUnaryMinus = child.symbol == "−" && (
                        prev == null ||
                            (prev is MathNode.Operator && prev.symbol in SPACED_BINARY_OPERATORS) ||
                            (prev is MathNode.Text && prev.value.endsWith("(")) ||
                            (prev is MathNode.Text && prev.value.endsWith("[")) ||
                            (prev is MathNode.Text && prev.value.endsWith(","))
                        )
                    if (isUnaryMinus) append("−") else append(" ${child.symbol} ")
                } else {
                    append(renderPlain(child))
                }
            }
        }
        is MathNode.Text -> node.value
        is MathNode.Operator -> {
            if (node.symbol in setOf("∫", "∬", "∭", "∮", "∑", "∏")) "${node.symbol} " else node.symbol
        }
        is MathNode.Fraction -> {
            val num = renderPlain(node.numerator).trim()
            val den = renderPlain(node.denominator).trim()
            val numFmt = if (isAtomic(node.numerator)) num else "($num)"
            val denFmt = if (isAtomic(node.denominator)) den else "($den)"
            "$numFmt/$denFmt"
        }
        is MathNode.Radical -> {
            val body = renderPlain(node.radicand).trim()
            val prefix = node.index?.let { toSuperscriptUnicode(renderPlain(it).trim()) }.orEmpty()
            if (isAtomic(node.radicand)) "${prefix}√$body" else "${prefix}√($body)"
        }
        is MathNode.Script -> {
            val base = renderPlain(node.base)
            val sub = node.subscript?.let { toSubscriptUnicode(renderPlain(it).trim()) }.orEmpty()
            val sup = node.superscript?.let {
                val rawSup = renderPlain(it).trim()
                if (rawSup == "°") "°" else toSuperscriptUnicode(rawSup)
            }.orEmpty()
            "$base$sub$sup"
        }
        is MathNode.Accent -> "${renderPlain(node.base)}${node.mark}"
        is MathNode.Matrix -> {
            val inner = node.rows.joinToString("; ") { row ->
                row.joinToString(", ") { renderPlain(it).trim() }
            }
            "${node.leftDelim}$inner${node.rightDelim}"
        }
    }

    private fun toSuperscriptUnicode(raw: String): String {
        if (raw.isEmpty()) return ""
        val mapped = StringBuilder()
        for (ch in raw) {
            val sup = SUPERSCRIPT_UNICODE[ch] ?: return if (raw.length == 1) "^$raw" else "^($raw)"
            mapped.append(sup)
        }
        return mapped.toString()
    }

    private fun toSubscriptUnicode(raw: String): String {
        if (raw.isEmpty()) return ""
        val mapped = StringBuilder()
        for (ch in raw) {
            val sub = SUBSCRIPT_UNICODE[ch] ?: return if (raw.length == 1) "_$raw" else "_($raw)"
            mapped.append(sub)
        }
        return mapped.toString()
    }

    private fun isAtomic(node: MathNode): Boolean = when (node) {
        is MathNode.Text -> node.value.trim().length <= 3 && !node.value.any { it in "+−·×/=" }
        is MathNode.Operator -> true
        is MathNode.Script -> isAtomic(node.base)
        is MathNode.Row -> node.children.size == 1 && isAtomic(node.children.first())
        else -> false
    }

    private class RecursiveParser(private val src: String) {
        private var pos = 0

        fun parseSequence(stopAt: Char?): MathNode {
            val items = mutableListOf<MathNode>()
            while (pos < src.length) {
                val ch = src[pos]
                if (stopAt != null && ch == stopAt) {
                    pos++
                    break
                }
                if (ch.isWhitespace()) {
                    pos++
                    // Preserve a single space between adjacent alphanumeric tokens (e.g. "dx" after ")")
                    if (items.isNotEmpty() && pos < src.length) {
                        val next = src[pos]
                        val prev = items.last()
                        val prevNeedsSpace = when (prev) {
                            is MathNode.Text -> prev.value.isNotEmpty() &&
                                (prev.value.last().isLetterOrDigit() || prev.value.last() in "),")
                            is MathNode.Fraction, is MathNode.Script, is MathNode.Radical -> true
                            else -> false
                        }
                        val nextNeedsSpace = next.isLetterOrDigit() || next == '\\'
                        if (prevNeedsSpace && nextNeedsSpace && next != '^' && next != '_') {
                            items += MathNode.Text(" ")
                        }
                    }
                    continue
                }

                // Standalone ^ or _ with no preceding base (or attaching to last item)
                if ((ch == '^' || ch == '_') && items.isNotEmpty()) {
                    val base = items.removeAt(items.lastIndex)
                    items += attachScripts(base)
                    continue
                }

                val atom = parseAtom() ?: continue
                if (pos < src.length && (src[pos] == '^' || src[pos] == '_')) {
                    items += attachScripts(atom)
                } else {
                    items += atom
                }
            }
            return when (items.size) {
                0 -> MathNode.Text("")
                1 -> items.first()
                else -> MathNode.Row(items)
            }
        }

        private fun attachScripts(base: MathNode): MathNode {
            var sup: MathNode? = null
            var sub: MathNode? = null
            while (pos < src.length) {
                skipSpaces()
                if (pos >= src.length) break
                when (src[pos]) {
                    '^' -> {
                        pos++
                        sup = parseGroupOrAtom()
                    }
                    '_' -> {
                        pos++
                        sub = parseGroupOrAtom()
                    }
                    '\'' -> {
                        pos++
                        // Keep prime notation cleanly on the base
                        val primeNode = MathNode.Text("′")
                        sup = if (sup == null) primeNode else MathNode.Row(listOf(sup, primeNode))
                    }
                    else -> break
                }
            }
            return MathNode.Script(base = base, superscript = sup, subscript = sub)
        }

        private fun parseGroupOrAtom(): MathNode {
            skipSpaces()
            if (pos >= src.length) return MathNode.Text("")
            return if (src[pos] == '{') {
                pos++
                parseSequence(stopAt = '}')
            } else {
                parseAtom() ?: MathNode.Text("")
            }
        }

        private fun parseAtom(): MathNode? {
            if (pos >= src.length) return null
            val ch = src[pos]
            return when {
                ch == '{' -> {
                    pos++
                    parseSequence(stopAt = '}')
                }
                ch == '}' -> {
                    // Stray closing brace (e.g. during streaming): skip safely
                    pos++
                    null
                }
                ch == '\\' -> parseCommand()
                ch == '-' -> {
                    pos++
                    MathNode.Operator("−")
                }
                ch in setOf('=', '+', '<', '>') -> {
                    pos++
                    MathNode.Operator(ch.toString())
                }
                ch == '\'' -> {
                    pos++
                    MathNode.Text("′")
                }
                ch == '~' -> {
                    pos++
                    MathNode.Text(" ")
                }
                ch == '&' -> {
                    pos++
                    MathNode.Text(" ")
                }
                ch.isDigit() -> {
                    val start = pos
                    while (pos < src.length && (src[pos].isDigit() || (src[pos] == '.' && pos + 1 < src.length && src[pos + 1].isDigit()))) {
                        pos++
                    }
                    MathNode.Text(src.substring(start, pos))
                }
                ch.isLetter() -> {
                    pos++
                    MathNode.Text(ch.toString(), italic = true)
                }
                else -> {
                    pos++
                    MathNode.Text(ch.toString())
                }
            }
        }

        private fun parseCommand(): MathNode? {
            pos++ // consume '\'
            if (pos >= src.length) return null

            // Single non-letter escaped symbols: \{, \}, \%, \$, \,, \;, \:, \!, \|, \\
            val first = src[pos]
            if (!first.isLetter()) {
                pos++
                return when (first) {
                    '{', '}', '%', '$', '&', '#', '_' -> MathNode.Text(first.toString())
                    '|' -> MathNode.Text("‖")
                    ',', ';', ':', ' ' -> MathNode.Text(" ")
                    '!' -> null
                    '\\' -> MathNode.Text(" ")
                    else -> MathNode.Text(first.toString())
                }
            }

            val start = pos
            while (pos < src.length && src[pos].isLetter()) {
                pos++
            }
            val cmd = src.substring(start, pos)

            return when (cmd) {
                "frac", "dfrac", "tfrac", "cfrac" -> {
                    val num = parseGroupOrAtom()
                    val den = parseGroupOrAtom()
                    MathNode.Fraction(num, den)
                }
                "binom", "dbinom", "tbinom" -> {
                    val top = parseGroupOrAtom()
                    val bot = parseGroupOrAtom()
                    MathNode.Matrix(
                        rows = listOf(listOf(top), listOf(bot)),
                        leftDelim = "(",
                        rightDelim = ")"
                    )
                }
                "sqrt" -> {
                    skipSpaces()
                    val index = if (pos < src.length && src[pos] == '[') {
                        pos++
                        parseSequence(stopAt = ']')
                    } else {
                        null
                    }
                    val radicand = parseGroupOrAtom()
                    MathNode.Radical(radicand = radicand, index = index)
                }
                "text", "textrm", "mathrm", "operatorname", "mbox" -> {
                    val raw = parseRawBracedText()
                    MathNode.Text(raw, italic = false, bold = false)
                }
                "textbf", "mathbf", "boldsymbol", "bm" -> {
                    val raw = parseRawBracedText()
                    MathNode.Text(raw, italic = false, bold = true)
                }
                "textit", "mathit" -> {
                    val raw = parseRawBracedText()
                    MathNode.Text(raw, italic = true, bold = false)
                }
                "mathbb" -> {
                    val raw = parseRawBracedText().trim()
                    val mapped = raw.map { BLACKBOARD_MAP[it] ?: it.toString() }.joinToString("")
                    MathNode.Text(mapped, italic = false)
                }
                "mathcal", "mathscr", "mathfrak" -> {
                    val raw = parseRawBracedText()
                    MathNode.Text(raw, italic = true)
                }
                "hat", "widehat" -> MathNode.Accent(parseGroupOrAtom(), "\u0302")
                "bar", "overline" -> MathNode.Accent(parseGroupOrAtom(), "\u0304")
                "vec" -> MathNode.Accent(parseGroupOrAtom(), "\u20D7")
                "tilde", "widetilde" -> MathNode.Accent(parseGroupOrAtom(), "\u0303")
                "dot" -> MathNode.Accent(parseGroupOrAtom(), "\u0307")
                "ddot" -> MathNode.Accent(parseGroupOrAtom(), "\u0308")
                "left", "right" -> {
                    skipSpaces()
                    if (pos >= src.length) return null
                    when (val d = src[pos]) {
                        '.' -> {
                            pos++
                            null
                        }
                        '\\' -> parseCommand()
                        else -> {
                            pos++
                            MathNode.Text(d.toString())
                        }
                    }
                }
                "big", "Big", "bigg", "Bigg", "bigl", "bigr", "Bigl", "Bigr",
                "displaystyle", "textstyle", "scriptstyle", "limits", "nolimits" -> null
                "quad" -> MathNode.Text("  ")
                "qquad" -> MathNode.Text("    ")
                "begin" -> parseEnvironment()
                "end" -> {
                    parseRawBracedText()
                    null
                }
                in NAMED_FUNCTIONS -> {
                    MathNode.Text(cmd, italic = false)
                }
                else -> {
                    val sym = SYMBOL_MAP[cmd]
                    if (sym != null) {
                        MathNode.Operator(sym)
                    } else {
                        // Graceful fallback for unknown commands: keep clean readable text
                        MathNode.Text(cmd)
                    }
                }
            }
        }

        private fun parseEnvironment(): MathNode? {
            val envName = parseRawBracedText().trim()
            val endTag = "\\end{$envName}"
            val endIdx = src.indexOf(endTag, pos)
            val body = if (endIdx >= pos) {
                val slice = src.substring(pos, endIdx)
                pos = endIdx + endTag.length
                slice
            } else {
                val slice = src.substring(pos)
                pos = src.length
                slice
            }

            val (leftDelim, rightDelim) = when (envName) {
                "pmatrix" -> "(" to ")"
                "bmatrix" -> "[" to "]"
                "Bmatrix" -> "{" to "}"
                "vmatrix" -> "|" to "|"
                "Vmatrix" -> "‖" to "‖"
                "cases" -> "{" to ""
                "matrix" -> "" to ""
                else -> return RecursiveParser(body.replace("&", " ")).parseSequence(stopAt = null)
            }

            val parsedRows = body.split("\\\\")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { rowStr ->
                    rowStr.split("&").map { cell ->
                        RecursiveParser(cell.trim()).parseSequence(stopAt = null)
                    }
                }
            return MathNode.Matrix(parsedRows, leftDelim, rightDelim)
        }

        private fun parseRawBracedText(): String {
            skipSpaces()
            if (pos >= src.length) return ""
            if (src[pos] != '{') {
                val ch = src[pos]
                pos++
                return ch.toString()
            }
            pos++ // consume '{'
            var depth = 1
            val sb = StringBuilder()
            while (pos < src.length && depth > 0) {
                val c = src[pos]
                pos++
                when (c) {
                    '{' -> {
                        depth++
                        sb.append(c)
                    }
                    '}' -> {
                        depth--
                        if (depth > 0) sb.append(c)
                    }
                    else -> sb.append(c)
                }
            }
            return sb.toString()
        }

        private fun skipSpaces() {
            while (pos < src.length && src[pos].isWhitespace()) {
                pos++
            }
        }
    }
}

/**
 * Renders a display equation (`$$...$$` / `\[...\]`) inside a clean, horizontally scrollable card
 * with real stacked fractions, crisp fraction bars, and proper superscript/subscript positioning.
 */
@Composable
fun MathBlockCard(
    latex: String,
    textColor: Color = MaterialTheme.colorScheme.onSurface,
    modifier: Modifier = Modifier
) {
    val parsedLines = remember(latex) {
        runCatching {
            LatexMathParser.splitDisplayLines(latex).map { LatexMathParser.parse(it) }
        }.getOrElse {
            listOf(MathNode.Text(latex.trim()))
        }
    }
    if (parsedLines.isEmpty()) return

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            parsedLines.forEach { lineNode ->
                MathNodeView(
                    node = lineNode,
                    textColor = textColor,
                    fontSize = 15.sp
                )
            }
        }
    }
}

@Composable
private fun MathNodeView(
    node: MathNode,
    textColor: Color,
    fontSize: TextUnit
) {
    when (node) {
        is MathNode.Row -> {
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                node.children.forEachIndexed { idx, child ->
                    val prev = node.children.getOrNull(idx - 1)
                    if (child is MathNode.Operator && child.symbol in setOf(
                            "=", "+", "−", "·", "×", "÷", "±", "∓",
                            "≠", "≤", "≥", "≈", "≡", "≅", "∼", "≃", "∝", "≪", "≫",
                            "→", "⟶", "←", "⟵", "↔", "⇒", "⇐", "⇔", "↦",
                            "∈", "∉", "⊂", "⊆", "⊃", "⊇", "∪", "∩", "∧", "∨", "<", ">"
                        )
                    ) {
                        val isUnaryMinus = child.symbol == "−" && (
                            prev == null ||
                                prev is MathNode.Operator ||
                                (prev is MathNode.Text && prev.value.trimEnd().let { it.endsWith("(") || it.endsWith("[") || it.endsWith(",") })
                            )
                        Text(
                            text = if (isUnaryMinus) "−" else " ${child.symbol} ",
                            color = textColor,
                            fontSize = fontSize,
                            lineHeight = fontSize * 1.3f
                        )
                    } else {
                        MathNodeView(node = child, textColor = textColor, fontSize = fontSize)
                    }
                }
            }
        }

        is MathNode.Text -> {
            if (node.value.isNotEmpty()) {
                Text(
                    text = node.value,
                    color = textColor,
                    fontSize = fontSize,
                    lineHeight = fontSize * 1.3f,
                    fontStyle = if (node.italic) FontStyle.Italic else FontStyle.Normal,
                    fontWeight = if (node.bold) FontWeight.SemiBold else FontWeight.Normal
                )
            }
        }

        is MathNode.Operator -> {
            val isBigOp = node.symbol in setOf("∫", "∬", "∭", "∮", "∑", "∏")
            Text(
                text = if (isBigOp) "${node.symbol} " else node.symbol,
                color = textColor,
                fontSize = if (isBigOp) fontSize * 1.28f else fontSize,
                lineHeight = (if (isBigOp) fontSize * 1.35f else fontSize * 1.3f)
            )
        }

        is MathNode.Fraction -> {
            val subSize = (fontSize.value * 0.86f).coerceAtLeast(11f).sp
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .padding(horizontal = 3.dp)
                    .width(IntrinsicSize.Max)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    MathNodeView(node = node.numerator, textColor = textColor, fontSize = subSize)
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(textColor.copy(alpha = 0.72f))
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    MathNodeView(node = node.denominator, textColor = textColor, fontSize = subSize)
                }
            }
        }

        is MathNode.Radical -> {
            val idxSize = (fontSize.value * 0.68f).coerceAtLeast(10f).sp
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (node.index != null) {
                    Box(modifier = Modifier.padding(bottom = 8.dp)) {
                        MathNodeView(node = node.index, textColor = textColor, fontSize = idxSize)
                    }
                }
                Text(
                    text = "√",
                    color = textColor,
                    fontSize = fontSize * 1.12f
                )
                Column(modifier = Modifier.width(IntrinsicSize.Max)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(textColor.copy(alpha = 0.72f))
                    )
                    Box(modifier = Modifier.padding(horizontal = 3.dp, vertical = 1.dp)) {
                        MathNodeView(node = node.radicand, textColor = textColor, fontSize = fontSize)
                    }
                }
            }
        }

        is MathNode.Script -> {
            val scriptSize = (fontSize.value * 0.72f).coerceAtLeast(10f).sp
            // Render inline scripts cleanly via AnnotatedString when base/scripts have no fractions
            val isComplex = containsComplexLayout(node.base) ||
                (node.superscript != null && containsComplexLayout(node.superscript)) ||
                (node.subscript != null && containsComplexLayout(node.subscript))
            if (!isComplex) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MathNodeView(node = node.base, textColor = textColor, fontSize = fontSize)
                    Column(
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.padding(start = 0.5.dp)
                    ) {
                        if (node.superscript != null) {
                            Box(modifier = Modifier.padding(bottom = if (node.subscript != null) 0.dp else 5.dp)) {
                                MathNodeView(node = node.superscript, textColor = textColor, fontSize = scriptSize)
                            }
                        }
                        if (node.subscript != null) {
                            Box(modifier = Modifier.padding(top = if (node.superscript != null) 0.dp else 5.dp)) {
                                MathNodeView(node = node.subscript, textColor = textColor, fontSize = scriptSize)
                            }
                        }
                    }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MathNodeView(node = node.base, textColor = textColor, fontSize = fontSize)
                    Column(modifier = Modifier.padding(start = 1.dp)) {
                        node.superscript?.let {
                            MathNodeView(node = it, textColor = textColor, fontSize = scriptSize)
                        }
                        node.subscript?.let {
                            MathNodeView(node = it, textColor = textColor, fontSize = scriptSize)
                        }
                    }
                }
            }
        }

        is MathNode.Accent -> {
            val base = node.base
            if (node.mark == "\u0304" && base !is MathNode.Text) {
                Column(modifier = Modifier.width(IntrinsicSize.Max)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(textColor.copy(alpha = 0.78f))
                    )
                    MathNodeView(node = base, textColor = textColor, fontSize = fontSize)
                }
            } else if (base is MathNode.Text) {
                Text(
                    text = "${base.value}${node.mark}",
                    color = textColor,
                    fontSize = fontSize,
                    lineHeight = fontSize * 1.3f,
                    fontStyle = if (base.italic) FontStyle.Italic else FontStyle.Normal,
                    fontWeight = if (base.bold) FontWeight.SemiBold else FontWeight.Normal
                )
            } else {
                MathNodeView(node = base, textColor = textColor, fontSize = fontSize)
            }
        }

        is MathNode.Matrix -> {
            val cellSize = (fontSize.value * 0.9f).coerceAtLeast(11f).sp
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (node.leftDelim.isNotEmpty()) {
                    Text(
                        text = node.leftDelim,
                        color = textColor,
                        fontSize = fontSize * 1.45f,
                        modifier = Modifier.padding(end = 3.dp)
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    node.rows.forEach { cols ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            cols.forEach { cell ->
                                MathNodeView(node = cell, textColor = textColor, fontSize = cellSize)
                            }
                        }
                    }
                }
                if (node.rightDelim.isNotEmpty()) {
                    Spacer(Modifier.width(3.dp))
                    Text(
                        text = node.rightDelim,
                        color = textColor,
                        fontSize = fontSize * 1.45f
                    )
                }
            }
        }
    }
}

private fun containsComplexLayout(node: MathNode): Boolean = when (node) {
    is MathNode.Fraction, is MathNode.Radical, is MathNode.Matrix -> true
    is MathNode.Row -> node.children.any { containsComplexLayout(it) }
    is MathNode.Script -> containsComplexLayout(node.base) ||
        (node.superscript != null && containsComplexLayout(node.superscript)) ||
        (node.subscript != null && containsComplexLayout(node.subscript))
    is MathNode.Accent -> containsComplexLayout(node.base)
    else -> false
}
