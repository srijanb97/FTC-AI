package com.localside.ai

import com.localside.ai.data.ModelCatalog
import com.localside.ai.engine.ActiveBackend
import com.localside.ai.engine.BackendPreference
import com.localside.ai.engine.BackendSelector
import com.localside.ai.engine.DeviceHardwareProfile
import com.localside.ai.engine.TensorGeneration
import com.localside.ai.search.WebSearchClient
import com.localside.ai.search.WebSource
import com.localside.ai.ui.components.ContentSegment
import com.localside.ai.ui.components.MarkdownSegmentParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalSideCoreTests {

    @Test
    fun detectsPixel11TensorG6AndUsesNpuFirstForTensorModels() {
        val pixel11 = DeviceHardwareProfile.classify(
            manufacturer = "Google",
            model = "Pixel 11",
            device = "malibu",
            hardware = "malibu",
            socManufacturer = "Google",
            socModel = "Tensor G6",
            totalRamGb = 12.0
        )

        assertEquals(TensorGeneration.TENSOR_G6, pixel11.tensorGeneration)
        assertTrue(pixel11.supportsTensorNpu)

        val npuOrder = BackendSelector.resolveBackendOrder(
            isTensorNpuModel = true,
            hardwareProfile = pixel11,
            preference = BackendPreference.AUTO
        )
        assertEquals(listOf(ActiveBackend.TENSOR_NPU), npuOrder)

        val npuOrderEvenOnCpuPref = BackendSelector.resolveBackendOrder(
            isTensorNpuModel = true,
            hardwareProfile = pixel11,
            preference = BackendPreference.CPU
        )
        assertEquals(listOf(ActiveBackend.TENSOR_NPU), npuOrderEvenOnCpuPref)

        val universalOrderOnPixel = BackendSelector.resolveBackendOrder(
            isTensorNpuModel = false,
            hardwareProfile = pixel11,
            preference = BackendPreference.AUTO
        )
        assertEquals(listOf(ActiveBackend.GPU, ActiveBackend.CPU), universalOrderOnPixel)

        val catalog = ModelCatalog.defaultModelsFor(pixel11)
        assertTrue(catalog.any { it.id == "gemma-4-e2b-tensor-g6" && it.isTensorNpuVariant && it.supportsVision })
        assertTrue(catalog.any { it.id == "qwen2.5-coder-1.5b-int4" && !it.supportsVision })
    }

    @Test
    fun nonPixelPlayStoreDeviceUsesUniversalGpuCpuFallbackAndHidesTensorNpuBundles() {
        val samsung = DeviceHardwareProfile.classify(
            manufacturer = "Samsung",
            model = "SM-S948U",
            device = "e3q",
            hardware = "qcom",
            socManufacturer = "Qualcomm",
            socModel = "SM8850",
            totalRamGb = 12.0
        )

        assertEquals(TensorGeneration.NONE, samsung.tensorGeneration)
        assertFalse(samsung.supportsTensorNpu)

        val order = BackendSelector.resolveBackendOrder(
            isTensorNpuModel = false,
            hardwareProfile = samsung,
            preference = BackendPreference.AUTO
        )
        assertEquals(listOf(ActiveBackend.GPU, ActiveBackend.CPU), order)

        val npuOnNonPixel = BackendSelector.resolveBackendOrder(
            isTensorNpuModel = true,
            hardwareProfile = samsung,
            preference = BackendPreference.AUTO
        )
        assertTrue(npuOnNonPixel.isEmpty())

        val catalog = ModelCatalog.defaultModelsFor(samsung)
        assertTrue(catalog.none { it.isTensorNpuVariant })
        assertTrue(catalog.any { it.id == "gemma-4-e2b-universal" && it.supportsVision })
        assertTrue(catalog.any { it.id == "qwen3-0.6b-int4" })
    }

    @Test
    fun pixel10aTensorG4HidesNpuBundlesAndUsesUniversalGpuWhilePixel10KeepsTensorG5Npu() {
        val pixel10a = DeviceHardwareProfile.classify(
            manufacturer = "Google",
            model = "Pixel 10a",
            device = "stallion",
            hardware = "stallion",
            socManufacturer = "Google",
            socModel = "Tensor G4",
            totalRamGb = 8.0
        )
        assertEquals(TensorGeneration.TENSOR_LEGACY, pixel10a.tensorGeneration)
        assertFalse(pixel10a.supportsTensorNpu)
        assertEquals(
            listOf(ActiveBackend.GPU, ActiveBackend.CPU),
            BackendSelector.resolveBackendOrder(false, pixel10a, BackendPreference.AUTO)
        )
        val catalog10a = ModelCatalog.defaultModelsFor(pixel10a)
        assertTrue(catalog10a.none { it.isTensorNpuVariant })
        assertTrue(catalog10a.any { it.id == "gemma-4-e2b-universal" && it.badgeText?.contains("Recommended") == true })

        val pixel10 = DeviceHardwareProfile.classify(
            manufacturer = "Google",
            model = "Pixel 10",
            device = "frankel",
            hardware = "frankel",
            socManufacturer = "Google",
            socModel = "Tensor G5",
            totalRamGb = 12.0
        )
        assertEquals(TensorGeneration.TENSOR_G5, pixel10.tensorGeneration)
        assertTrue(pixel10.supportsTensorNpu)
        assertTrue(ModelCatalog.defaultModelsFor(pixel10).any { it.id == "gemma-4-e2b-tensor-g5" })
    }

    @Test
    fun parsesMarkdownFencedCodeBlocksCleanly() {
        val raw = """
            Here is your Kotlin debounce helper:
            ```kotlin
            fun greet(name: String) = "Hi ${'$'}name"
            ```
            Call it from your ViewModel.
        """.trimIndent()

        val segments = MarkdownSegmentParser.parse(raw)
        assertEquals(3, segments.size)
        assertTrue(segments[0] is ContentSegment.Prose)
        val code = segments[1] as ContentSegment.CodeBlock
        assertEquals("kotlin", code.language)
        assertTrue(code.code.contains("fun greet"))
        assertTrue(segments[2] is ContentSegment.Prose)
    }

    @Test
    fun parsesDuckDuckGoHtmlAndBuildsGroundedPrompt() {
        val html = """
            <div class="result">
              <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Fdevelopers.google.com%2Fedge%2Flitert-lm&amp;rut=1">LiteRT-LM Docs</a>
              <a class="result__snippet">Run Gemma 4 &amp; Qwen on Android devices.</a>
            </div>
        """.trimIndent()

        val parsed = WebSearchClient.parseDuckDuckGoHtml(html, limit = 5)
        assertEquals(1, parsed.size)
        assertEquals("https://developers.google.com/edge/litert-lm", parsed[0].url)
        assertEquals("developers.google.com", parsed[0].domain)
        assertEquals("LiteRT-LM Docs", parsed[0].title)
        assertTrue(parsed[0].snippet.contains("Gemma 4 & Qwen"))

        val grounded = WebSearchClient.buildGroundedPrompt("What is LiteRT-LM?", parsed)
        assertTrue(grounded.contains("[1] LiteRT-LM Docs (developers.google.com)"))
        assertTrue(grounded.contains("User question: What is LiteRT-LM?"))
    }

    @Test
    fun infersVisionCapabilityFromModelFileName() {
        assertTrue(ModelCatalog.inferVisionSupport("gemma-4-E2B-it.litertlm"))
        assertTrue(ModelCatalog.inferVisionSupport("Qwen3-VL-2B.litertlm"))
        assertFalse(ModelCatalog.inferVisionSupport("Qwen2.5-Coder-1.5B-Instruct_int4.litertlm"))
    }

    @Test
    fun parsesThinkingBlockSeparatelyFromAnswer() {
        val raw = "<think>\nCheck edge cases first.\n</think>\n\nThe answer is 42."
        val segments = MarkdownSegmentParser.parse(raw)
        assertEquals(2, segments.size)
        val thought = segments[0] as ContentSegment.Thought
        assertEquals("Check edge cases first.", thought.text)
        val prose = segments[1] as ContentSegment.Prose
        assertEquals("The answer is 42.", prose.text)
    }

    @Test
    fun normalizesHuggingFaceRepoIdsAndParsesCompatibleFiles() {
        assertEquals(
            "litert-community/Qwen3-0.6B",
            com.localside.ai.data.HuggingFaceRepoInspector.normalizeRepoId("litert-community/Qwen3-0.6B")
        )
        assertEquals(
            "litert-community/gemma-4-E2B-it-litert-lm",
            com.localside.ai.data.HuggingFaceRepoInspector.normalizeRepoId(
                "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/tree/main"
            )
        )

        val treeJson = """
            [
              {"type":"file","path":"README.md","size":1200},
              {"type":"file","path":"gemma-4-E2B-it.litertlm","size":2481831936},
              {"type":"file","path":"gemma-4-E2B-it_Google_Tensor_G6.litertlm","lfs":{"size":3453960202}}
            ]
        """.trimIndent()

        val files = com.localside.ai.data.HuggingFaceRepoInspector.parseTreeJson(
            "litert-community/gemma-4-E2B-it-litert-lm",
            treeJson
        )
        assertEquals(2, files.size)
        assertEquals("gemma-4-E2B-it.litertlm", files[0].fileName)
        assertTrue(files[0].supportsVision)
        assertFalse(files[0].isTensorNpu)
        assertEquals(3453960202L, files[1].sizeBytes)
        assertTrue(files[1].isTensorNpu)
    }

    @Test
    fun computesImageScaledDimensionsPreservingAspectRatio() {
        val landscape = com.localside.ai.util.ImageAttachmentHelper.computeScaledDimensions(4000, 3000, 1024)
        assertEquals(1024 to 768, landscape)

        val portrait = com.localside.ai.util.ImageAttachmentHelper.computeScaledDimensions(2000, 4000, 1024)
        assertEquals(512 to 1024, portrait)

        val small = com.localside.ai.util.ImageAttachmentHelper.computeScaledDimensions(640, 480, 1024)
        assertEquals(640 to 480, small)
    }

    @Test
    fun detectsBreakingNewsIntentAndExtractsTopicCleanly() {
        assertTrue(WebSearchClient.isNewsQuery("provide me breaking news from around the world"))
        assertEquals("", WebSearchClient.extractNewsTopic("provide me breaking news from around the world"))

        assertTrue(WebSearchClient.isNewsQuery("latest news in India today"))
        assertEquals("India", WebSearchClient.extractNewsTopic("latest news in India today"))

        assertFalse(WebSearchClient.isNewsQuery("Write a Kotlin coroutine debounce helper"))
        assertEquals("Pixel 11 Tensor G6 specs", WebSearchClient.cleanSearchQuery("Please tell me about Pixel 11 Tensor G6 specs"))
    }

    @Test
    fun parsesRssFeedAndExtractsReadableArticleParagraphs() {
        val rss = """
            <rss version="2.0"><channel>
              <item>
                <title><![CDATA[Global Climate Accord Reaches New Milestone]]></title>
                <link>https://www.bbc.com/news/articles/c12345678</link>
                <description><![CDATA[World leaders agreed on accelerated clean-energy targets in Geneva today.]]></description>
                <pubDate>Fri, 18 Dec 2026 08:30:00 GMT</pubDate>
              </item>
              <item>
                <title>Tech Stocks Rally After Semiconductor Earnings - Reuters</title>
                <link>https://news.google.com/rss/articles/CBMiTest</link>
                <source url="https://www.reuters.com">Reuters</source>
                <pubDate>Fri, 18 Dec 2026 07:15:00 GMT</pubDate>
              </item>
            </channel></rss>
        """.trimIndent()

        val items = WebSearchClient.parseRssXml(rss, fallbackPublisher = "BBC World", limit = 5)
        assertEquals(2, items.size)
        assertEquals("Global Climate Accord Reaches New Milestone", items[0].title)
        assertEquals("bbc.com", items[0].domain)
        assertEquals("18 Dec 2026 08:30 GMT", items[0].publishedAt)
        assertEquals("Reuters", items[1].domain)
        assertTrue(WebSearchClient.isReadableArticleUrl(items[0].url))
        assertFalse(WebSearchClient.isReadableArticleUrl(items[1].url))

        val html = """
            <html><body>
              <nav><p>Sign in to subscribe and manage cookies</p></nav>
              <script>console.log("ignore me");</script>
              <article>
                <h1>Global Climate Accord Reaches New Milestone</h1>
                <p>Delegations from 140 nations finalized binding grid-storage commitments on Friday morning in Geneva.</p>
                <p>Accept all cookies to continue reading.</p>
                <p>Energy ministers stated that utility-scale battery deployments doubled over the past twelve months.</p>
              </article>
              <footer><p>Copyright 2026 Example News</p></footer>
            </body></html>
        """.trimIndent()

        val excerpt = WebSearchClient.extractReadableText(html, maxChars = 600)
        assertTrue(excerpt.contains("140 nations finalized binding grid-storage"))
        assertTrue(excerpt.contains("utility-scale battery deployments doubled"))
        assertFalse(excerpt.contains("ignore me"))
        assertFalse(excerpt.contains("Accept all cookies"))

        val enriched = items[0].copy(pageExcerpt = excerpt)
        val prompt = WebSearchClient.buildGroundedPrompt(
            userPrompt = "provide me breaking news from around the world",
            sources = listOf(enriched),
            currentDateText = "Friday, December 18, 2026"
        )
        assertTrue(prompt.contains("Current date: Friday, December 18, 2026."))
        assertTrue(prompt.contains("Do NOT just list website names"))
        assertTrue(prompt.contains("Article text:"))
        assertTrue(prompt.contains("140 nations"))
    }

    @Test
    fun separatesGemma4ChannelThinkingAndForcedCloseLeaksCleanly() {
        // Native Gemma 4 <|channel>thought ... <channel|> format
        val gemmaNative = "<|channel>thought\nStep 1: check facts.\n<channel|>Here is the final answer."
        val segments1 = MarkdownSegmentParser.parse(gemmaNative)
        assertEquals(2, segments1.size)
        assertEquals("Step 1: check facts.", (segments1[0] as ContentSegment.Thought).text)
        assertEquals("Here is the final answer.", (segments1[1] as ContentSegment.Prose).text)
        assertEquals("Here is the final answer.", MarkdownSegmentParser.stripThinking(gemmaNative))

        // LiteRT-LM forced thinking-budget close leak (stray <channel|> in text channel)
        val (thought2, answer2) = com.localside.ai.engine.LocalInferenceEngine.splitThoughtAndAnswer(
            channelThought = "Initial reasoning.",
            rawAnswer = "More leaked reasoning.<channel|>Clean final output."
        )
        assertTrue(thought2.contains("Initial reasoning."))
        assertTrue(thought2.contains("More leaked reasoning."))
        assertEquals("Clean final output.", answer2)

        // Streaming unclosed Gemma 4 thought tag
        val (thought3, answer3) = com.localside.ai.engine.LocalInferenceEngine.splitThoughtAndAnswer(
            channelThought = "",
            rawAnswer = "<|channel>thought\nStill reasoning about this..."
        )
        assertEquals("Still reasoning about this...", thought3)
        assertEquals("", answer3)
    }

    @Test
    fun detectsContextFullErrorsAndCompactsHistoryWithoutThoughts() {
        assertTrue(com.localside.ai.engine.LocalInferenceEngine.isContextFullError("RESOURCE_EXHAUSTED: max_num_tokens exceeded"))
        assertTrue(com.localside.ai.engine.LocalInferenceEngine.isContextFullError("KV cache is full"))
        assertFalse(com.localside.ai.engine.LocalInferenceEngine.isContextFullError("Network timeout"))

        val compacted = com.localside.ai.engine.LocalInferenceEngine.buildCompactedSystemPrompt(
            baseSystemPrompt = "You are LocalSide AI.",
            recentTurns = listOf(
                true to "What is the capital of France?",
                false to "<think>Paris is the capital.</think>\n\nThe capital of France is Paris."
            )
        )
        assertTrue(compacted.contains("The capital of France is Paris."))
        assertFalse(compacted.contains("Paris is the capital."))
    }

    @Test
    fun adaptsMcpToolSchemasAndParsesSseResponsesAndLocalMath() {
        val tool = com.localside.ai.mcp.McpToolDefinition(
            name = "ask_question",
            description = "Ask a question about a GitHub repository",
            inputSchemaJson = """{"type":"object","properties":{"repoName":{"type":"string","description":"owner/repo"},"question":{"type":"string"}},"required":["repoName","question"]}"""
        )
        val openApi = com.localside.ai.mcp.McpSchemaAdapter.toLiteRtOpenApiDescription(tool)
        assertTrue(openApi.contains("\"name\":\"ask_question\""))
        assertTrue(openApi.contains("\"parameters\":"))
        assertTrue(openApi.contains("\"repoName\""))

        val sseBody = """
            event: message
            data: {"jsonrpc":"2.0","id":2,"result":{"content":[{"type":"text","text":"LiteRT-LM supports OpenApiTool."}]}}
        """.trimIndent()
        val parsed = com.localside.ai.mcp.McpSchemaAdapter.parseSseOrJsonRpcPayload("text/event-stream", sseBody)
        assertTrue(parsed != null)
        val text = com.localside.ai.mcp.McpSchemaAdapter.extractToolCallResultText(parsed!!.getAsJsonObject("result"))
        assertEquals("LiteRT-LM supports OpenApiTool.", text)

        assertEquals(
            421.35833333,
            com.localside.ai.mcp.BuiltInDeviceMcpTools.evaluateMathExpression("(4285 * 1.18) / 12"),
            0.0001
        )
        assertEquals(
            9.0,
            com.localside.ai.mcp.BuiltInDeviceMcpTools.evaluateMathExpression("sqrt(81) + 2^0 - 1"),
            0.0001
        )
    }

    @Test
    fun stripsUnwantedMarkdownSymbolsWhileStreamingAndPreservesNormalPunctuation() {
        val raw = """
            ### Breaking News Today
            **Global Markets:** Stocks rose *sharply* across Asia.
            * Item #1: C# and Kotlin updates are out.
            ---
            **Streaming bold without closing yet
            ##
        """.trimIndent()

        val cleaned = MarkdownSegmentParser.cleanProsePlain(raw)
        assertFalse("Should not contain raw **", cleaned.contains("**"))
        assertFalse("Should not contain raw ###", cleaned.contains("###"))
        assertFalse("Should not contain raw ##", cleaned.contains("##"))
        assertFalse("Should not contain horizontal rule ---", cleaned.contains("---"))
        assertTrue(cleaned.contains("Breaking News Today"))
        assertTrue(cleaned.contains("Global Markets: Stocks rose sharply across Asia."))
        assertTrue(cleaned.contains("• Item #1: C# and Kotlin updates are out."))
        assertTrue(cleaned.contains("Streaming bold without closing yet"))
    }

    @Test
    fun stripsAccidentalLeadingAssistantNamePrefixWithoutTouchingNormalSentences() {
        val e = com.localside.ai.engine.LocalInferenceEngine
        assertEquals("Here is your itinerary.", e.stripLeadingAssistantPrefix("Neo: Here is your itinerary."))
        assertEquals("Here is your itinerary.", e.stripLeadingAssistantPrefix("Neo\nHere is your itinerary."))
        assertEquals("Here are 5 bistros in Paris.", e.stripLeadingAssistantPrefix("Neo Here are 5 bistros in Paris."))
        assertEquals("Hello there!", e.stripLeadingAssistantPrefix("**Neo:** Hello there!"))
        assertEquals("Sure, let's dive in.", e.stripLeadingAssistantPrefix("Assistant: Sure, let's dive in."))
        // Legitimate sentence where "Neo" is the subject must stay intact
        assertEquals(
            "Neo is the main protagonist of The Matrix.",
            e.stripLeadingAssistantPrefix("Neo is the main protagonist of The Matrix.")
        )
    }

    @Test
    fun formatsClickableWebCitationsMarkdownLinksAndBareUrls() {
        val sources = listOf(
            com.localside.ai.search.WebSource("Paris Guide", "https://en.wikivoyage.org/wiki/Paris", "Eat in Le Marais", "en.wikivoyage.org"),
            com.localside.ai.search.WebSource("Eater Paris", "https://www.eater.com/paris", "Best bistros", "eater.com")
        )
        val styledWithSources = MarkdownSegmentParser.formatCleanProse(
            input = "Try Septime [1, 2] or visit [Louvre](https://www.louvre.fr) and https://example.org/info.",
            sources = sources
        )
        val links = styledWithSources.getLinkAnnotations(0, styledWithSources.length)
            .mapNotNull { (it.item as? androidx.compose.ui.text.LinkAnnotation.Url)?.url }

        assertEquals(
            listOf(
                "https://en.wikivoyage.org/wiki/Paris",
                "https://www.eater.com/paris",
                "https://www.louvre.fr",
                "https://example.org/info"
            ),
            links
        )
        assertTrue(styledWithSources.text.contains("Louvre"))
        assertFalse(styledWithSources.text.contains("[Louvre]("))

        // When offline (no web sources), [1] must NOT become a web link
        val styledOffline = MarkdownSegmentParser.formatCleanProse(
            input = "Array index arr[1] and https://example.org/docs.",
            sources = emptyList()
        )
        val offlineLinks = styledOffline.getLinkAnnotations(0, styledOffline.length)
            .mapNotNull { (it.item as? androidx.compose.ui.text.LinkAnnotation.Url)?.url }
        assertEquals(listOf("https://example.org/docs"), offlineLinks)
    }
}
