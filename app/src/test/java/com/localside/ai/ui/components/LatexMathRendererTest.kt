package com.localside.ai.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LatexMathRendererTest {

    @Test
    fun parsesDifferentialEquationResponseFromRealGemmaOutput() {
        val dd = "$$"
        val sample = """
            The problem presented is a third-order ordinary differential equation:
            ${dd}\frac{dy}{dx^3} = 24x + 12${dd}

            To find ${'$'}y(x)${'$'}, we need to integrate this equation three times with respect to ${'$'}x${'$'}.

            **Step 1: Integrate once to find ${'$'}y'(x)${'$'}**
            ${dd}\int \frac{dy}{dx^3} dx = \int (24x + 12) dx${dd}
            ${dd}y' = 24 \cdot \frac{x^{1+1}}{1+1} + 12x + C_1${dd}
            ${dd}y' = 12x^2 + 12x + C_1${dd}

            **Step 2: Use the initial condition ${'$'}y'(0) = 3${'$'} to find ${'$'}C_1${'$'}**
        """.trimIndent()

        val segments = MarkdownSegmentParser.parse(sample)
        val mathBlocks = segments.filterIsInstance<ContentSegment.MathBlock>()
        assertEquals(4, mathBlocks.size)
        assertEquals("""\frac{dy}{dx^3} = 24x + 12""", mathBlocks[0].latex)
        assertEquals("""\int \frac{dy}{dx^3} dx = \int (24x + 12) dx""", mathBlocks[1].latex)

        // Nested fraction AST check: \frac{x^{1+1}}{1+1}
        val nestedAst = LatexMathParser.parse("""y' = 24 \cdot \frac{x^{1+1}}{1+1} + 12x + C_1""")
        assertTrue(nestedAst is MathNode.Row)
        val row = nestedAst as MathNode.Row
        assertTrue(row.children.any { it is MathNode.Fraction })

        // Clean plain text / copy output must have zero raw LaTeX delimiters or backslash commands
        val clean = MarkdownSegmentParser.toCleanPlainText(sample)
        assertFalse("Should not contain raw $$: $clean", clean.contains("$$"))
        assertFalse("Should not contain raw \\frac: $clean", clean.contains("\\frac"))
        assertFalse("Should not contain raw \\int: $clean", clean.contains("\\int"))
        assertFalse("Should not contain raw \\cdot: $clean", clean.contains("\\cdot"))
        assertTrue("Should render integral symbol: $clean", clean.contains("∫"))
        assertTrue("Should render dot operator: $clean", clean.contains("·"))
        assertTrue("Should render superscript 2: $clean", clean.contains("12x²"))
        assertTrue("Should render subscript 1: $clean", clean.contains("C₁"))
        assertTrue("Should render inline condition cleanly: $clean", clean.contains("y′(0) = 3"))
    }

    @Test
    fun preservesLiteralCurrencyWhileRenderingInlineAndBracketMath() {
        val text = "This plan costs $100 upfront, or between $5 and $10 per month. Also \\(E = mc^2\\) and \\$50."
        val rendered = MarkdownSegmentParser.cleanProsePlain(text)

        assertTrue("Single price preserved: $rendered", rendered.contains("$100"))
        assertTrue("Price range preserved: $rendered", rendered.contains("$5 and $10"))
        assertTrue("Escaped dollar preserved: $rendered", rendered.contains("$50"))
        assertFalse("Inline \\(...\\) delimiters stripped: $rendered", rendered.contains("\\("))
        assertTrue("Inline math rendered: $rendered", rendered.contains("E = mc"))
    }

    @Test
    fun handlesMultilineDisplayMathStreamingRadicalsGreekAndMatrices() {
        val multi = """
            \[
            x = \frac{-b \pm \sqrt{b^2 - 4ac}}{2a}
            \]
        """.trimIndent()
        val segments = MarkdownSegmentParser.parse(multi)
        assertEquals(1, segments.size)
        assertTrue(segments[0] is ContentSegment.MathBlock)

        val plainQuad = MarkdownSegmentParser.toCleanPlainText(multi)
        assertTrue(plainQuad.contains("±"))
        assertTrue(plainQuad.contains("√("))
        assertTrue(plainQuad.contains("b²"))

        // Greek, limits, sets, and matrices
        val greek = LatexMathParser.toPlainUnicode("""\sum_{i=1}^{n} \alpha_i \leq \infty, \quad x \in \mathbb{R}""")
        assertTrue(greek.contains("∑"))
        assertTrue(greek.contains("α"))
        assertTrue(greek.contains("≤"))
        assertTrue(greek.contains("∞"))
        assertTrue(greek.contains("∈"))
        assertTrue(greek.contains("ℝ"))

        val matrix = LatexMathParser.toPlainUnicode("""\begin{pmatrix} 1 & 2 \\ 3 & 4 \end{pmatrix}""")
        assertEquals("(1, 2; 3, 4)", matrix)

        val aligned = LatexMathParser.splitDisplayLines(
            """\begin{aligned} y' &= 12x^2 + 12x + 3 \\ y &= 4x^3 + 6x^2 + 3x + 2 \end{aligned}"""
        )
        assertEquals(2, aligned.size)
        assertTrue(aligned[0].contains("12x^2"))
        assertTrue(aligned[1].contains("4x^3"))

        // Streaming unclosed display math block should not leak raw $$
        val streaming = "Solving:\n$$\n\\frac{a}{b"
        val streamSegs = MarkdownSegmentParser.parse(streaming)
        assertTrue(streamSegs.any { it is ContentSegment.MathBlock })

        // Fenced code blocks must keep LaTeX verbatim
        val codeSample = "```tex\n\$\$\\frac{1}{2}\$\$\n```"
        val codeSegs = MarkdownSegmentParser.parse(codeSample)
        assertEquals(1, codeSegs.size)
        assertTrue(codeSegs[0] is ContentSegment.CodeBlock)
        assertTrue((codeSegs[0] as ContentSegment.CodeBlock).code.contains("\\frac{1}{2}"))
    }
}
