package com.localside.ai.util

import com.localside.ai.data.MemoryHelper
import com.localside.ai.data.UserMemoryEntity
import com.localside.ai.search.WebSearchClient
import com.localside.ai.search.WebSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryDocumentAndDeepSearchTest {

    @Test
    fun memoryHelper_extractsExplicitRememberFactsAndDetectsImageFollowUp() {
        assertEquals(
            "I am vegetarian and love French food",
            MemoryHelper.extractExplicitMemory("Remember that I am vegetarian and love French food.")
        )
        assertEquals(
            "my native language is Bengali",
            MemoryHelper.extractExplicitMemory("Please don't forget that my native language is Bengali!")
        )
        assertTrue(MemoryHelper.isLikelyImageFollowUp("translate it again"))
        assertTrue(MemoryHelper.isLikelyImageFollowUp("what does the script say?"))

        val prompt = MemoryHelper.appendMemoriesToSystemPrompt(
            "Base prompt",
            listOf(UserMemoryEntity(1L, "Prefers concise replies", 0L))
        )
        assertTrue(prompt.contains("Saved user memory"))
        assertTrue(prompt.contains("Prefers concise replies"))
    }

    @Test
    fun documentHelper_retrievesMatchingPageAndHandlesDocxXml() {
        val chunks = (1..10).map { page ->
            DocumentChunk(
                label = "Page $page",
                pageNumber = page,
                text = if (page == 7) {
                    "Revenue rose 42% in Q4 driven by mobile AI licensing and Tensor NPU adoption. ".repeat(14)
                } else {
                    "General boilerplate overview paragraph for page $page covering routine operations. ".repeat(14)
                }
            )
        }
        val selected = DocumentAttachmentHelper.selectRelevantChunks(
            chunks = chunks,
            query = "What drove Q4 revenue?",
            maxTotalChars = 3000
        )
        assertTrue(selected.any { it.pageNumber == 7 })

        val explicitPage = DocumentAttachmentHelper.selectRelevantChunks(
            chunks = chunks,
            query = "Explain page 7",
            maxTotalChars = 3000
        )
        assertTrue(explicitPage.any { it.pageNumber == 7 })

        val xml = "<w:document><w:body><w:p><w:r><w:t>Hello &amp; welcome</w:t></w:r></w:p><w:p><w:r><w:t>Second line</w:t></w:r></w:p></w:body></w:document>"
        val parsed = DocumentAttachmentHelper.extractDocxXmlText(xml)
        assertTrue(parsed.contains("Hello & welcome"))
        assertTrue(parsed.contains("Second line"))
    }

    @Test
    fun deepWebSearch_rewritesFollowUpQueryAndFiltersAggregatorsAndReadsJsonLd() {
        // 1. Follow-up query carries Paris into restaurant search!
        val rewritten = WebSearchClient.rewriteQueryWithHistory(
            rawQuery = "give me some recommendations for food and restaurants",
            recentUserTurns = listOf("Plan a 7 day trip to Paris")
        )
        assertTrue(rewritten.contains("Paris", ignoreCase = true))
        assertTrue(rewritten.contains("food and restaurants", ignoreCase = true))

        // 2. Aggregators like Zomato/TripAdvisor are deprioritized behind real guides
        val ordered = WebSearchClient.prioritizeReadableSources(
            listOf(
                WebSource("Zomato Paris", "https://www.zomato.com/paris", "", "zomato.com"),
                WebSource("Paris Dining Guide", "https://www.eater.com/paris", "", "eater.com"),
                WebSource("TripAdvisor", "https://www.tripadvisor.com/paris", "", "tripadvisor.com")
            )
        )
        assertEquals("eater.com", ordered.first().domain)
        assertTrue(WebSearchClient.isLowValueAggregatorDomain("zomato.com"))
        assertFalse(WebSearchClient.isLowValueAggregatorDomain("en.wikivoyage.org"))

        // 3. JSON-LD ItemList + <li> extraction pulls actual restaurant names
        val html = """
            <html><head>
            <script type="application/ld+json">
            {"@type":"ItemList","itemListElement":[
              {"item":{"name":"Septime","description":"Modern French tasting menu in the 11th arrondissement"}},
              {"item":{"name":"Bouillon Chartier","description":"Historic 1896 Parisian brasserie with classic dishes"}}
            ]}
            </script>
            </head><body>
            <article>
              <h2>Best Bistros in Le Marais</h2>
              <ul><li>L'As du Fallafel serves iconic street food on Rue des Rosiers in Le Marais.</li></ul>
            </article></body></html>
        """.trimIndent()
        val extracted = WebSearchClient.extractReadableText(html)
        assertNotNull(extracted)
        assertTrue(extracted.contains("Septime"))
        assertTrue(extracted.contains("Bouillon Chartier"))
        assertTrue(extracted.contains("L'As du Fallafel"))

        // 4. Wikivoyage section selector picks Eat/Drink for food queries and See/Understand for museum queries
        val wikivoyage = """
            == Understand ==
            Paris has over two thousand years of history from Roman Lutetia to the French Revolution.
            == See ==
            The Louvre Museum houses the Mona Lisa and Musée d'Orsay showcases Impressionist masterpieces.
            == Eat ==
            Le Comptoir du Relais and Bouillon Pigalle offer authentic French cuisine across Saint-Germain and Pigalle.
        """.trimIndent()
        val foodSection = WebSearchClient.selectRelevantWikivoyageSections(wikivoyage, "Paris food and restaurants")
        assertTrue(foodSection.contains("Le Comptoir du Relais"))
        val museumSection = WebSearchClient.selectRelevantWikivoyageSections(wikivoyage, "Paris historical museums")
        assertTrue(museumSection.contains("Louvre Museum"))
    }
}
