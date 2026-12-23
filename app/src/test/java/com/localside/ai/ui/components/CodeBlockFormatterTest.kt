package com.localside.ai.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeBlockFormatterTest {

    @Test
    fun promotesNakedLanguagePrefixedCodeFromSmallModels() {
        val raw = """
            Here is a quick example:
            python printf("xyz")
            Done!
        """.trimIndent()

        val segments = MarkdownSegmentParser.parse(raw)
        val codeBlocks = segments.filterIsInstance<ContentSegment.CodeBlock>()
        assertEquals(1, codeBlocks.size)
        assertEquals("python", codeBlocks[0].language)
        assertEquals("""printf("xyz")""", codeBlocks[0].code)

        // Multi-line naked block (standalone language label followed by code)
        val multiline = """
            python
            def greet(name):
                print("Hello", name)

            That prints a greeting.
        """.trimIndent()
        val multiSegs = MarkdownSegmentParser.parse(multiline)
        val multiCode = multiSegs.filterIsInstance<ContentSegment.CodeBlock>()
        assertEquals(1, multiCode.size)
        assertEquals("python", multiCode[0].language)
        assertTrue(multiCode[0].code.contains("def greet(name):"))
        assertTrue(multiCode[0].code.contains("""print("Hello", name)"""))
    }

    @Test
    fun repairsSingleLineMidLineMissingNewlineAndTildeFences() {
        // Single-line mid-sentence fence
        val midLine = """Sure: ```python print("xyz")``` Hope that helps!"""
        val midSegs = MarkdownSegmentParser.parse(midLine)
        val midCode = midSegs.filterIsInstance<ContentSegment.CodeBlock>()
        assertEquals(1, midCode.size)
        assertEquals("python", midCode[0].language)
        assertEquals("""print("xyz")""", midCode[0].code)

        // Missing newline after language tag + trailing ``` on last code line
        val missingNewline = "```kotlin fun main() {\n    println(\"Neo\")\n}```"
        val mnSegs = MarkdownSegmentParser.parse(missingNewline)
        val mnCode = mnSegs.filterIsInstance<ContentSegment.CodeBlock>()
        assertEquals(1, mnCode.size)
        assertEquals("kotlin", mnCode[0].language)
        assertTrue(mnCode[0].code.contains("fun main()"))
        assertTrue(mnCode[0].code.contains("""println("Neo")"""))
        assertFalse(mnCode[0].code.contains("```"))

        // Tilde fence + single-backtick language-prefixed snippet
        val tildeAndSingle = """
            ~~~sql
            SELECT * FROM users WHERE active = 1;
            ~~~
            `js console.log("hi")`
        """.trimIndent()
        val tsCode = MarkdownSegmentParser.parse(tildeAndSingle).filterIsInstance<ContentSegment.CodeBlock>()
        assertEquals(2, tsCode.size)
        assertEquals("sql", tsCode[0].language)
        assertEquals("javascript", tsCode[1].language)
        assertEquals("""console.log("hi")""", tsCode[1].code)
    }

    @Test
    fun avoidsFalsePositivesOnNormalEnglishProseAndHighlightsSyntax() {
        val prose = """
            Python is a popular programming language.
            Java is widely used on Android devices.
            Go to the store and pick up coffee.
            R is commonly used in statistics and research.
            C is fast and portable.
        """.trimIndent()

        val segments = MarkdownSegmentParser.parse(prose)
        val codeBlocks = segments.filterIsInstance<ContentSegment.CodeBlock>()
        assertEquals(0, codeBlocks.size)

        // Syntax highlighter preserves exact source text while applying color spans
        val snippet = """
            # Print greeting
            def greet(n):
                print("hello", 42)
        """.trimIndent()
        val lightHighlighted = CodeSyntaxHighlighter.highlight(snippet, "python", isDark = false)
        val darkHighlighted = CodeSyntaxHighlighter.highlight(snippet, "python", isDark = true)
        assertEquals(snippet, lightHighlighted.text)
        assertEquals(snippet, darkHighlighted.text)
        assertTrue(lightHighlighted.spanStyles.size >= 4)
        assertTrue(darkHighlighted.spanStyles.size >= 4)
    }
}
