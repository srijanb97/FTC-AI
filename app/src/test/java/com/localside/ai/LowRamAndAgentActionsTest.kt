package com.localside.ai

import com.localside.ai.data.ModelCatalog
import com.localside.ai.engine.ActiveBackend
import com.localside.ai.engine.AdaptiveContextPlanner
import com.localside.ai.engine.BackendPreference
import com.localside.ai.engine.BackendSelector
import com.localside.ai.engine.ContextDemand
import com.localside.ai.engine.DeviceHardwareProfile
import com.localside.ai.engine.MemorySnapshot
import com.localside.ai.engine.RamTier
import com.localside.ai.mcp.AndroidAgentActionTools
import com.localside.ai.scheduler.ScheduledTaskManager
import com.localside.ai.scheduler.ScheduledTaskSpec
import com.localside.ai.scheduler.TaskFrequency
import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LowRamAndAgentActionsTest {

    @Test
    fun lowRamDeviceRoutesCpuFirstAndPrioritizesCompactCatalogModels() {
        val budget4Gb = DeviceHardwareProfile.classify(
            manufacturer = "Redmi",
            model = "Redmi Note 12",
            device = "tapas",
            hardware = "qcom",
            socManufacturer = "Qualcomm",
            socModel = "SM6225",
            totalRamGb = 3.8
        )

        assertEquals(RamTier.COMPACT, budget4Gb.ramTier)
        assertTrue(budget4Gb.isCompactRamDevice)

        // Low-RAM AUTO routes straight to CPU to avoid OpenCL shader spikes & SurfaceFlinger lag
        assertEquals(
            listOf(ActiveBackend.CPU),
            BackendSelector.resolveBackendOrder(
                isTensorNpuModel = false,
                hardwareProfile = budget4Gb,
                preference = BackendPreference.AUTO,
                preferCpuForLowRam = true
            )
        )
        // Explicit user GPU override is still honored
        assertEquals(
            listOf(ActiveBackend.GPU, ActiveBackend.CPU),
            BackendSelector.resolveBackendOrder(
                isTensorNpuModel = false,
                hardwareProfile = budget4Gb,
                preference = BackendPreference.GPU,
                preferCpuForLowRam = true
            )
        )
        // CPU-preferred micro model runs CPU even on 12 GB phone when AUTO
        val flagship12Gb = DeviceHardwareProfile.classify(
            manufacturer = "Samsung",
            model = "Galaxy S26",
            device = "e3q",
            hardware = "qcom",
            socManufacturer = "Qualcomm",
            socModel = "SM8850",
            totalRamGb = 12.0
        )
        assertEquals(
            listOf(ActiveBackend.CPU),
            BackendSelector.resolveBackendOrder(
                isTensorNpuModel = false,
                hardwareProfile = flagship12Gb,
                preference = BackendPreference.AUTO,
                preferCpuForLowRam = false,
                modelPrefersCpu = true
            )
        )

        // Compact phone catalog puts <=4 GB models first with valid ungated URLs and tool-calling disabled
        val compactCatalog = ModelCatalog.defaultModelsFor(budget4Gb)
        assertTrue(compactCatalog.size >= 8)
        assertEquals("smollm2-360m-instruct", compactCatalog[0].id)
        assertEquals("lfm2.5-vl-450m-int4", compactCatalog[1].id)
        assertEquals("qwen3-0.6b-int4", compactCatalog[2].id)
        assertEquals("klm-1.6-chat-99m", compactCatalog[3].id)

        val compactModels = compactCatalog.take(4)
        compactModels.forEach { spec ->
            assertTrue("${spec.id} URL must be HF litertlm", spec.downloadUrl.startsWith("https://huggingface.co/") && spec.downloadUrl.endsWith(".litertlm"))
            assertTrue("${spec.id} size must be > 0", spec.expectedSizeBytes > 0L)
            assertFalse("${spec.id} should skip MCP tool bloat", spec.supportsToolCalling)
            assertTrue("${spec.id} minRecommendedRamGb should be <= 4", spec.minRecommendedRamGb <= 4)
        }
        assertTrue(compactCatalog[1].supportsVision)
    }

    @Test
    fun adaptiveContextPlannerSupports1KTierAndLowRamCeilings() {
        val tight4Gb = MemorySnapshot(totalRamGb = 3.8, availableRamGb = 1.15, isLowMemory = false)
        val plan = AdaptiveContextPlanner.planInitialWindow(
            userMaxContextTokens = 0,
            isTensorNpuModel = false,
            modelCapTokens = 4096,
            isDynamicContextModel = true,
            modelSizeBytes = 373_719_040L,
            memory = tight4Gb,
            demand = ContextDemand(promptChars = 40),
            multimodalActive = false,
            lowRamMode = true
        )
        assertEquals(1024, plan.targetTokens)
        assertEquals(1024, plan.maxSafeTokens)
        assertTrue(plan.reason.contains("1K"))

        val healthy6GbLowRam = MemorySnapshot(totalRamGb = 5.6, availableRamGb = 2.0, isLowMemory = false)
        val shortTurn = AdaptiveContextPlanner.planInitialWindow(
            userMaxContextTokens = 0,
            isTensorNpuModel = false,
            modelCapTokens = 4096,
            isDynamicContextModel = true,
            modelSizeBytes = 373_719_040L,
            memory = healthy6GbLowRam,
            demand = ContextDemand(promptChars = 60),
            multimodalActive = false,
            lowRamMode = true
        )
        assertEquals(1024, shortTurn.targetTokens)
        assertEquals(2048, shortTurn.maxSafeTokens)
        assertTrue(shortTurn.canExpandAtRuntime)

        val ladder = AdaptiveContextPlanner.buildFallbackTokenLadder(4096)
        assertEquals(listOf(4096, 2048, 1024, null), ladder)

        val budgets1K = AdaptiveContextPlanner.groundingBudgetsFor(1024)
        assertEquals(1100, budgets1K.maxWebGroundingChars)
        assertEquals(950, budgets1K.maxDocumentChars)
        assertEquals(3, budgets1K.compactMaxTurns)
    }

    @Test
    fun androidAgentActionToolsParseAlarmsMapsAndCalendarCleanly() {
        assertEquals(8, AndroidAgentActionTools.definitions.size)
        assertTrue(AndroidAgentActionTools.definitions.any { it.name == "get_current_location" })
        assertTrue(AndroidAgentActionTools.definitions.any { it.name == "set_alarm" })
        assertTrue(AndroidAgentActionTools.definitions.any { it.name == "set_timer" })
        assertTrue(AndroidAgentActionTools.definitions.any { it.name == "open_maps" })
        assertTrue(AndroidAgentActionTools.definitions.any { it.name == "create_calendar_event" })
        assertTrue(AndroidAgentActionTools.definitions.any { it.name == "schedule_task" })

        val weekdays = AndroidAgentActionTools.parseAlarmDays(listOf("MON", "wednesday", "Fri"))
        assertEquals(listOf(Calendar.MONDAY, Calendar.WEDNESDAY, Calendar.FRIDAY), weekdays)

        val allWeekdays = AndroidAgentActionTools.parseAlarmDays(listOf("weekdays"))
        assertEquals(5, allWeekdays.size)

        assertEquals(
            "geo:0,0?q=Taj%20Mahal",
            AndroidAgentActionTools.buildMapsUri("Taj Mahal", "search")
        )
        assertEquals(
            "google.navigation:q=Bangalore%20Airport&mode=d",
            AndroidAgentActionTools.buildMapsUri("Bangalore Airport", "driving")
        )
        assertEquals(
            "google.navigation:q=Cubbon%20Park&mode=w",
            AndroidAgentActionTools.buildMapsUri("Cubbon Park", "walking")
        )

        val utc = TimeZone.getTimeZone("UTC")
        val millis = AndroidAgentActionTools.parseIsoDateTimeMillis("2026-12-31T15:30", utc)
        assertNotNull(millis)
        val cal = Calendar.getInstance(utc).apply { timeInMillis = millis!! }
        assertEquals(2026, cal.get(Calendar.YEAR))
        assertEquals(Calendar.DECEMBER, cal.get(Calendar.MONTH))
        assertEquals(31, cal.get(Calendar.DAY_OF_MONTH))
        assertEquals(15, cal.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, cal.get(Calendar.MINUTE))

        assertEquals("5m", AndroidAgentActionTools.formatDurationSeconds(300))
        assertEquals("1h 2m 3s", AndroidAgentActionTools.formatDurationSeconds(3723))
    }

    @Test
    fun scheduledTaskManagerComputesAccurateDelaysIncludingWeekdaySkip() {
        assertEquals("8:00 AM", ScheduledTaskSpec.formatHourMinute(8, 0))
        assertEquals("12:05 AM", ScheduledTaskSpec.formatHourMinute(0, 5))
        assertEquals("12:30 PM", ScheduledTaskSpec.formatHourMinute(12, 30))
        assertEquals("9:45 PM", ScheduledTaskSpec.formatHourMinute(21, 45))

        val utc = TimeZone.getTimeZone("UTC")
        // Friday 2026-12-25 at 10:00 UTC -> target 08:00 WEEKDAYS should skip Sat & Sun and fire Monday 08:00 UTC (70 hours later)
        val friday10am = Calendar.getInstance(utc).apply {
            set(2026, Calendar.DECEMBER, 25, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val delayMs = ScheduledTaskManager.computeInitialDelayMs(
            nowMillis = friday10am,
            hour = 8,
            minute = 0,
            frequency = TaskFrequency.WEEKDAYS,
            timeZone = utc
        )
        assertEquals(70L * 3_600_000L, delayMs)

        // Same day 2 hours ahead -> exact 2 hour delay
        val delaySameDay = ScheduledTaskManager.computeInitialDelayMs(
            nowMillis = friday10am,
            hour = 12,
            minute = 0,
            frequency = TaskFrequency.DAILY,
            timeZone = utc
        )
        assertEquals(2L * 3_600_000L, delaySameDay)
    }

    @Test
    fun buildsClickableGoogleMapsWebUrlsAndHighlightsInlineMapsLinks() {
        val searchUrl = AndroidAgentActionTools.buildGoogleMapsWebUrl("Howrah Metro Station", "search")
        assertEquals("https://www.google.com/maps/search/?api=1&query=Howrah%20Metro%20Station", searchUrl)

        val walkUrl = AndroidAgentActionTools.buildGoogleMapsWebUrl("Howrah Maidan Metro Station", "walking")
        assertEquals(
            "https://www.google.com/maps/dir/?api=1&destination=Howrah%20Maidan%20Metro%20Station&travelmode=walking",
            walkUrl
        )

        val md = """
            Here are the Google Maps links for the two closest stations in Howrah:
            - **Howrah Metro Station** (beneath Howrah Railway Station): [Open in Google Maps]($searchUrl) *(or see the [Howrah Station listing](https://maps.google.com/?q=Howrah+Station) for rail complex entrances)*
            - **Howrah Maidan Metro Station**: $walkUrl
        """.trimIndent()

        val styled = com.localside.ai.ui.components.MarkdownSegmentParser.formatCleanProse(md)
        val links = styled.getLinkAnnotations(0, styled.length)
            .mapNotNull { (it.item as? androidx.compose.ui.text.LinkAnnotation.Url)?.url }

        assertEquals(
            listOf(
                searchUrl,
                "https://maps.google.com/?q=Howrah+Station",
                walkUrl
            ),
            links
        )
        assertTrue(styled.text.contains("Howrah Metro Station"))
        assertTrue(styled.text.contains("Open in Google Maps"))
        assertTrue(styled.text.contains("Howrah Station listing"))
        // Bare Google Maps URL should be beautified rather than printing raw https://...
        assertFalse(styled.text.contains("https://www.google.com/maps/dir"))
    }

    @Test
    fun detectsNearbyQueriesEnrichesSearchAndBuildsGpsPromptPrefix() {
        val helper = com.localside.ai.util.DeviceLocationHelper
        assertTrue(helper.isNearbyOrLocationQuery("What is the nearest metro station?"))
        assertTrue(helper.isNearbyOrLocationQuery("Best coffee shops near me"))
        assertTrue(helper.isNearbyOrLocationQuery("Closest hospital around here"))
        assertTrue(helper.isNearbyOrLocationQuery("Where am I right now?"))
        assertFalse(helper.isNearbyOrLocationQuery("Explain Kotlin coroutines"))

        val howrah = com.localside.ai.util.DeviceLocationSnapshot(
            latitude = 22.5839,
            longitude = 88.3426,
            accuracyMeters = 18f,
            areaLabel = "Shibpur, Howrah, West Bengal, India",
            fullAddress = "GT Road, Shibpur, Howrah, West Bengal 711102, India"
        )

        assertEquals(
            "Best coffee shops near Shibpur, Howrah, West Bengal, India",
            helper.enrichSearchQueryWithLocation("Best coffee shops near me", howrah)
        )
        assertEquals(
            "nearest metro station near Shibpur, Howrah, West Bengal, India",
            helper.enrichSearchQueryWithLocation("nearest metro station", howrah)
        )
        // Don't duplicate locality if already present
        assertEquals(
            "nearest pharmacy in Shibpur",
            helper.enrichSearchQueryWithLocation("nearest pharmacy in Shibpur", howrah)
        )

        val prefix = helper.buildLocationContextPrefix(howrah)
        assertTrue(prefix.contains("Shibpur, Howrah, West Bengal, India"))
        assertTrue(prefix.contains("22.58390, 88.34260"))
        assertTrue(prefix.contains("Open in Google Maps"))

        assertEquals("hospital", helper.extractNearbyPlaceTerm("Nearest hospital"))
        assertEquals("metro station", helper.extractNearbyPlaceTerm("What is the closest metro station near me?"))

        val nominatimJson = """
            [
              {
                "name": "Farther Medical Centre",
                "lat": "22.6100",
                "lon": "88.3600",
                "display_name": "Farther Medical Centre, Liluah, Howrah, West Bengal",
                "address": {"suburb": "Liluah", "city": "Howrah"}
              },
              {
                "name": "Howrah District Hospital",
                "lat": "22.5865",
                "lon": "88.3440",
                "display_name": "Howrah District Hospital, Biplabi Haren Ghosh Sarani, Howrah",
                "address": {"road": "Biplabi Haren Ghosh Sarani", "city": "Howrah"}
              }
            ]
        """.trimIndent()

        val places = helper.parseNominatimNearbyJson(nominatimJson, howrah.latitude, howrah.longitude, limit = 4)
        assertEquals(2, places.size)
        assertEquals("Howrah District Hospital", places[0].name)
        assertTrue(places[0].distanceKm < places[1].distanceKm)
        assertTrue(places[0].mapsUrl.startsWith("https://www.google.com/maps/search/?api=1&query="))

        val richPrefix = helper.buildLocationContextPrefix(howrah, places)
        assertTrue(richPrefix.contains("Howrah District Hospital"))
        assertTrue(richPrefix.contains("Verified closest places"))
        assertTrue(richPrefix.contains("[Open in Google Maps]("))
    }

    @Test
    fun extractsLeadImagesAndWikimediaPlaceThumbnailsCleanly() {
        val htmlWithOg = """
            <html><head>
              <meta property="og:image" content="https://upload.wikimedia.org/wikipedia/commons/thumb/1/12/Victoria_Memorial.jpg/480px-Victoria_Memorial.jpg" />
              <meta name="twitter:image" content="https://example.com/fallback.jpg" />
            </head><body></body></html>
        """.trimIndent()
        assertEquals(
            "https://upload.wikimedia.org/wikipedia/commons/thumb/1/12/Victoria_Memorial.jpg/480px-Victoria_Memorial.jpg",
            com.localside.ai.search.HtmlBlockExtractor.extractLeadImageUrl(htmlWithOg)
        )

        val htmlWithSvgOnly = """
            <html><head><meta property="og:image" content="https://example.com/logo.svg" /></head></html>
        """.trimIndent()
        assertEquals("", com.localside.ai.search.HtmlBlockExtractor.extractLeadImageUrl(htmlWithSvgOnly))

        val wikiJson = """
            {
              "query": {
                "pages": {
                  "101": {
                    "title": "Howrah Bridge",
                    "thumbnail": {"source": "https://upload.wikimedia.org/wikipedia/commons/thumb/a/a1/Howrah_Bridge.jpg/480px-Howrah_Bridge.jpg"}
                  },
                  "202": {
                    "title": "Unrelated Topic",
                    "thumbnail": {"source": "https://upload.wikimedia.org/wikipedia/commons/thumb/b/b2/Other.jpg/480px-Other.jpg"}
                  }
                }
              }
            }
        """.trimIndent()
        val thumb = com.localside.ai.util.DeviceLocationHelper.parseWikipediaThumbnailJson(wikiJson, "Howrah Bridge")
        assertEquals(
            "https://upload.wikimedia.org/wikipedia/commons/thumb/a/a1/Howrah_Bridge.jpg/480px-Howrah_Bridge.jpg",
            thumb
        )

        val card = com.localside.ai.util.NearbyPlaceResult(
            name = "Howrah Bridge",
            addressHint = "Howrah, West Bengal",
            latitude = 22.5851,
            longitude = 88.3468,
            distanceKm = 0.72,
            imageUrl = thumb
        ).toPlaceCardSource()
        assertTrue(card.isPlaceCard)
        assertEquals("720 m", card.distanceLabel)
        assertEquals(thumb, card.imageUrl)
        assertTrue(card.url.startsWith("https://www.google.com/maps/search/?api=1&query="))
    }
}
