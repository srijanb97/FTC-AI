package com.localside.ai.util

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.gson.JsonParser
import com.localside.ai.mcp.AndroidAgentActionTools
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class DeviceLocationSnapshot(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float = 0f,
    val areaLabel: String = "",
    val fullAddress: String = "",
    val provider: String = "",
    val capturedAtMs: Long = System.currentTimeMillis()
) {
    val coordsLabel: String
        get() = String.format(Locale.US, "%.5f, %.5f", latitude, longitude)

    val displayPlace: String
        get() = areaLabel.ifBlank { fullAddress.ifBlank { coordsLabel } }
}

data class NearbyPlaceResult(
    val name: String,
    val addressHint: String,
    val latitude: Double,
    val longitude: Double,
    val distanceKm: Double,
    val imageUrl: String = "",
    val wikipediaTag: String = ""
) {
    val distanceLabel: String
        get() = if (distanceKm < 1.0) {
            "${(distanceKm * 1000).toInt().coerceAtLeast(10)} m"
        } else {
            String.format(Locale.US, "%.1f km", distanceKm)
        }

    val mapsUrl: String
        get() {
            val query = if (addressHint.isNotBlank()) "$name, $addressHint" else name
            return AndroidAgentActionTools.buildGoogleMapsWebUrl(query, "search")
        }

    fun toPlaceCardSource(): com.localside.ai.search.WebSource = com.localside.ai.search.WebSource(
        title = name,
        url = mapsUrl,
        snippet = addressHint.ifBlank { "Nearby · $distanceLabel away" },
        domain = "maps.google.com",
        imageUrl = imageUrl,
        subtitle = addressHint,
        distanceLabel = distanceLabel,
        isPlaceCard = true
    )
}

/**
 * Privacy-first, foreground-only Android GPS/Network location helper.
 *
 * Resolution chain:
 * 1. Google Play Services [FusedLocationProviderClient] (warm Wi-Fi + Cell + GPS indoor/outdoor fix in <100ms).
 * 2. Platform [LocationManager] fallback trying ALL enabled providers (`NETWORK`, `GPS`, `FUSED`) + last known.
 * 3. Reverse-geocoding via Android [Geocoder] with automatic OpenStreetMap Nominatim fallback.
 * 4. Optional bounded OpenStreetMap Nominatim nearby-place lookup sorted by Haversine distance
 *    so queries like "Nearest hospital" return verified real places + Google Maps links even with Web Search OFF.
 */
object DeviceLocationHelper {
    private const val TAG = "DeviceLocationHelper"
    private const val FRESH_FIX_MAX_AGE_MS = 10 * 60 * 1000L
    private const val FRESH_FIX_MAX_ACCURACY_M = 500f

    private val NEARBY_PATTERNS = listOf(
        Regex("""\bnearest\b""", RegexOption.IGNORE_CASE),
        Regex("""\bclosest\b""", RegexOption.IGNORE_CASE),
        Regex("""\bnear\s+me\b""", RegexOption.IGNORE_CASE),
        Regex("""\bnearby\b""", RegexOption.IGNORE_CASE),
        Regex("""\baround\s+(me|here)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bclose\s+to\s+(me|here)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bwalking\s+distance\b""", RegexOption.IGNORE_CASE),
        Regex("""\b(my|current)\s+location\b""", RegexOption.IGNORE_CASE),
        Regex("""\bwhere\s+am\s+i\b""", RegexOption.IGNORE_CASE),
        Regex("""\bfrom\s+here\b""", RegexOption.IGNORE_CASE),
        Regex("""\bweather\s+(here|around\s+me|near\s+me|in\s+my\s+area)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bin\s+my\s+area\b""", RegexOption.IGNORE_CASE),
        Regex("""\bhow\s+far\s+(is|am\s+i)\b""", RegexOption.IGNORE_CASE)
    )

    private val REPLACE_NEAR_PHRASE = Regex(
        """\b(near\s+me|around\s+me|around\s+here|close\s+to\s+me|in\s+my\s+area|from\s+here)\b""",
        RegexOption.IGNORE_CASE
    )

    private val PLACE_TOPIC_STRIP_REGEX = Regex(
        """\b(what|which|where|is|are|the|find|show|give|tell|me|can|you|please|share|google|map|maps|link|links|nearest|closest|near|nearby|around|here|close|to|in|my|area|within|walking|distance|best|good|top|open|now|any)\b""",
        RegexOption.IGNORE_CASE
    )

    fun hasLocationPermission(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    /**
     * Pure helper deciding whether a user prompt is asking for nearby places or local context
     * that benefits from automatic live GPS grounding.
     */
    fun isNearbyOrLocationQuery(prompt: String): Boolean {
        val cleaned = prompt.trim()
        if (cleaned.isEmpty()) return false
        return NEARBY_PATTERNS.any { it.containsMatchIn(cleaned) }
    }

    /**
     * Pure helper extracting the core place/category phrase from a nearby question,
     * e.g. "What is the nearest hospital?" -> "hospital", "closest metro station near me" -> "metro station".
     */
    fun extractNearbyPlaceTerm(prompt: String): String {
        val stripped = PLACE_TOPIC_STRIP_REGEX.replace(prompt, " ")
            .replace(Regex("""[?!.,;:'"()\[\]]+"""), " ")
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
        return stripped
    }

    /**
     * Pure helper enriching a web search query with the resolved GPS locality so search engines
     * return real local places instead of generic global results.
     */
    fun enrichSearchQueryWithLocation(query: String, location: DeviceLocationSnapshot): String {
        val place = location.areaLabel.ifBlank { location.fullAddress }.trim()
        if (place.isEmpty()) return query
        val lowerQuery = query.lowercase(Locale.US)
        val firstToken = place.substringBefore(',').trim().lowercase(Locale.US)
        if (firstToken.length >= 3 && lowerQuery.contains(firstToken)) {
            return query
        }
        if (REPLACE_NEAR_PHRASE.containsMatchIn(query)) {
            return REPLACE_NEAR_PHRASE.replace(query, "near $place").replace(Regex("""\s{2,}"""), " ").trim()
        }
        return "$query near $place".trim()
    }

    /**
     * Pure helper building a crystal-clear GPS-grounded prompt (optionally with verified nearby
     * places & distances) so the model NEVER asks the user for their address.
     */
    fun buildLocationContextPrefix(
        location: DeviceLocationSnapshot,
        nearbyPlaces: List<NearbyPlaceResult> = emptyList()
    ): String {
        val placePart = buildString {
            if (location.areaLabel.isNotBlank()) {
                append(location.areaLabel)
            }
            if (location.fullAddress.isNotBlank() &&
                !location.fullAddress.equals(location.areaLabel, ignoreCase = true)
            ) {
                if (isNotEmpty()) append(" · ")
                append(location.fullAddress)
            }
            if (isEmpty()) {
                append(location.coordsLabel)
            }
        }
        return buildString {
            appendLine("[Live Device GPS Location — ALREADY DETECTED AUTOMATICALLY]")
            appendLine("User's current place: $placePart")
            appendLine("User's GPS coordinates: ${location.coordsLabel}")
            if (nearbyPlaces.isNotEmpty()) {
                appendLine("Verified closest places near the user (sorted by distance):")
                nearbyPlaces.forEachIndexed { idx, place ->
                    val hint = if (place.addressHint.isNotBlank()) " (${place.addressHint})" else ""
                    appendLine("${idx + 1}. **${place.name}**$hint — ~${place.distanceLabel} away: [Open in Google Maps](${place.mapsUrl})")
                }
                appendLine(
                    "Instruction: Present these verified nearby places directly in clean bullets with **bold names**, brief distance/area context, and include each clickable [Open in Google Maps](url) link verbatim. Do NOT ask the user for their address or location."
                )
            } else {
                appendLine(
                    "Instruction: Use this live GPS location automatically — do NOT ask the user for their address, city, or state. Name the closest matching places near $placePart in clean bullets with **bold names**, brief location context, and clickable [Open in Google Maps](https://www.google.com/maps/search/?api=1&query=PLACE_NAME) links."
                )
            }
            appendLine()
        }
    }

    fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * r * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    fun getCurrentLocationBlocking(context: Context, timeoutMs: Long = 7_000L): Result<DeviceLocationSnapshot> {
        return runBlocking(Dispatchers.IO) {
            getCurrentLocation(context, timeoutMs)
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun getCurrentLocation(
        context: Context,
        timeoutMs: Long = 7_000L
    ): Result<DeviceLocationSnapshot> = withContext(Dispatchers.IO) {
        if (!hasLocationPermission(context)) {
            return@withContext Result.failure(
                SecurityException("Location permission is not granted yet. Allow Location access for Neo.")
            )
        }

        val appCtx = context.applicationContext
        val now = System.currentTimeMillis()

        // Stage 1: Google Play Services FusedLocationProviderClient (fastest & most reliable indoors on Pixel/Android)
        var location: Location? = fetchFusedLocationGms(appCtx, now, timeoutMs = (timeoutMs * 0.65).toLong().coerceAtLeast(3_000L))

        // Stage 2: Platform LocationManager fallback across ALL enabled providers (NETWORK, GPS, FUSED)
        if (location == null) {
            val lm = appCtx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            if (lm != null) {
                val bestLast = findBestLastKnownLocation(lm)
                location = if (
                    bestLast != null &&
                    (now - bestLast.time) in 0..FRESH_FIX_MAX_AGE_MS &&
                    bestLast.accuracy > 0f &&
                    bestLast.accuracy <= FRESH_FIX_MAX_ACCURACY_M
                ) {
                    bestLast
                } else {
                    requestFreshPlatformLocation(appCtx, lm, timeoutMs = 3_500L) ?: bestLast
                }
            }
        }

        if (location == null) {
            return@withContext Result.failure(
                IllegalStateException("Could not get a GPS fix right now. Make sure phone Location/GPS is turned ON.")
            )
        }

        // Stage 3: Reverse-geocode via Android Geocoder, with online OpenStreetMap Nominatim fallback
        var (areaLabel, fullAddress) = reverseGeocodeAndroid(appCtx, location.latitude, location.longitude)
        if (areaLabel.isBlank() && fullAddress.isBlank()) {
            val osm = reverseGeocodeNominatim(location.latitude, location.longitude)
            areaLabel = osm.first
            fullAddress = osm.second
        }

        Result.success(
            DeviceLocationSnapshot(
                latitude = location.latitude,
                longitude = location.longitude,
                accuracyMeters = location.accuracy,
                areaLabel = areaLabel,
                fullAddress = fullAddress,
                provider = location.provider.orEmpty().ifBlank { "fused" },
                capturedAtMs = location.time.takeIf { it > 0L } ?: now
            )
        )
    }

    /**
     * Queries OpenStreetMap Nominatim bounded around the user's live GPS coordinates for real
     * nearby places (hospitals, metro stations, pharmacies, ATMs, cafes, etc.), sorted by
     * Haversine distance. Fails gracefully to emptyList() when offline.
     */
    suspend fun searchNearbyPlaces(
        prompt: String,
        location: DeviceLocationSnapshot,
        limit: Int = 4
    ): List<NearbyPlaceResult> = withContext(Dispatchers.IO) {
        val term = extractNearbyPlaceTerm(prompt)
        if (term.length < 2) return@withContext emptyList()
        // Skip pure "where am i / my location / weather" queries
        val lowerTerm = term.lowercase(Locale.US)
        if (lowerTerm in setOf("location", "current location", "weather", "address", "here")) {
            return@withContext emptyList()
        }

        // Try tight ~8 km radius first, then widen to ~25 km if sparse
        val radiiDeg = listOf(0.08, 0.25)
        for (delta in radiiDeg) {
            val results = queryNominatimBounded(
                term = term,
                lat = location.latitude,
                lon = location.longitude,
                deltaDeg = delta,
                limit = limit
            )
            if (results.isNotEmpty()) return@withContext results
        }
        emptyList()
    }

    private fun queryNominatimBounded(
        term: String,
        lat: Double,
        lon: Double,
        deltaDeg: Double,
        limit: Int
    ): List<NearbyPlaceResult> {
        return runCatching {
            val left = lon - deltaDeg
            val right = lon + deltaDeg
            val top = lat + deltaDeg
            val bottom = lat - deltaDeg
            val encoded = URLEncoder.encode(term, "UTF-8")
            val urlStr = String.format(
                Locale.US,
                "https://nominatim.openstreetmap.org/search?q=%s&format=jsonv2&addressdetails=1&extratags=1&bounded=1&viewbox=%.5f,%.5f,%.5f,%.5f&limit=%d",
                encoded,
                left,
                top,
                right,
                bottom,
                limit.coerceIn(3, 8)
            )
            val body = httpGetString(urlStr, timeoutMs = 4_500) ?: return emptyList()
            parseNominatimNearbyJson(body, lat, lon, limit)
        }.onFailure { err ->
            Log.d(TAG, "Nominatim nearby search skipped: ${err.message}")
        }.getOrDefault(emptyList())
    }

    /**
     * Fetches real thumbnail photos for nearby places in parallel (capped at 3.5s total so chat
     * stays snappy): checks OSM `extratags.image`, then exact `extratags.wikipedia` summary photo,
     * then Wikipedia PageImages search for `"<place name> <city>"`.
     */
    suspend fun enrichNearbyPlacePhotos(
        places: List<NearbyPlaceResult>,
        areaFallback: String = ""
    ): List<NearbyPlaceResult> = withContext(Dispatchers.IO) {
        if (places.isEmpty()) return@withContext places
        val cityHint = areaFallback.split(",").take(2).joinToString(" ") { it.trim() }.trim()
        val enriched = withTimeoutOrNull(3_500L) {
            coroutineScope {
                places.map { place ->
                    async(Dispatchers.IO) {
                        if (place.imageUrl.isNotBlank()) return@async place
                        val resolved = resolvePlacePhotoUrl(
                            placeName = place.name,
                            areaHint = place.addressHint.ifBlank { cityHint },
                            wikipediaTag = place.wikipediaTag
                        )
                        if (resolved.isNotBlank()) place.copy(imageUrl = resolved) else place
                    }
                }.awaitAll()
            }
        }
        enriched ?: places
    }

    private fun resolvePlacePhotoUrl(
        placeName: String,
        areaHint: String,
        wikipediaTag: String
    ): String {
        // 1. Exact Wikipedia tag from OpenStreetMap (e.g. "en:Howrah_Junction_railway_station")
        if (wikipediaTag.isNotBlank()) {
            val parts = wikipediaTag.split(":", limit = 2)
            val lang = if (parts.size == 2 && parts[0].length in 2..3) parts[0].lowercase(Locale.US) else "en"
            val title = if (parts.size == 2) parts[1] else parts[0]
            val encodedTitle = URLEncoder.encode(title.trim().replace(' ', '_'), "UTF-8")
            val summaryUrl = "https://$lang.wikipedia.org/api/rest_v1/page/summary/$encodedTitle"
            val body = httpGetString(summaryUrl, timeoutMs = 2_200)
            if (body != null) {
                val thumb = runCatching {
                    JsonParser.parseString(body).asJsonObject
                        .getAsJsonObject("thumbnail")
                        ?.get("source")?.asString.orEmpty()
                }.getOrDefault("")
                if (com.localside.ai.search.HtmlBlockExtractor.isUsableCardImageUrl(thumb)) {
                    return thumb
                }
            }
        }

        // 2. Wikipedia PageImages search for "<placeName> <city>"
        val cityWord = areaHint.substringAfterLast(",").trim().ifBlank { areaHint.substringBefore(",").trim() }
        val query = if (cityWord.isNotBlank() && !placeName.contains(cityWord, ignoreCase = true)) {
            "$placeName $cityWord"
        } else {
            placeName
        }
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val wikiSearchUrl =
            "https://en.wikipedia.org/w/api.php?action=query&generator=search&gsrsearch=$encoded&gsrlimit=2&prop=pageimages&piprop=thumbnail&pithumbsize=480&format=json"
        val body = httpGetString(wikiSearchUrl, timeoutMs = 2_400) ?: return ""
        return parseWikipediaThumbnailJson(body, placeName)
    }

    internal fun parseWikipediaThumbnailJson(jsonBody: String, placeName: String): String {
        return runCatching {
            val pages = JsonParser.parseString(jsonBody).asJsonObject
                .getAsJsonObject("query")
                ?.getAsJsonObject("pages") ?: return ""
            val nameTokens = placeName.lowercase(Locale.US)
                .split(Regex("""[^a-z0-9]+"""))
                .filter { it.length >= 3 }
                .toSet()

            var bestUrl = ""
            var bestScore = -1
            for ((_, el) in pages.entrySet()) {
                if (!el.isJsonObject) continue
                val pageObj = el.asJsonObject
                val thumb = pageObj.getAsJsonObject("thumbnail")?.get("source")?.asString.orEmpty()
                if (!com.localside.ai.search.HtmlBlockExtractor.isUsableCardImageUrl(thumb)) continue
                val title = pageObj.get("title")?.asString.orEmpty().lowercase(Locale.US)
                val overlap = nameTokens.count { title.contains(it) }
                // Require at least 1 meaningful token match so unrelated articles aren't used as place photos
                if (overlap > bestScore && (overlap >= 1 || nameTokens.isEmpty())) {
                    bestScore = overlap
                    bestUrl = thumb
                }
            }
            bestUrl
        }.getOrDefault("")
    }

    internal fun parseNominatimNearbyJson(
        jsonBody: String,
        originLat: Double,
        originLon: Double,
        limit: Int = 5
    ): List<NearbyPlaceResult> {
        val arr = runCatching { JsonParser.parseString(jsonBody).asJsonArray }.getOrNull()
            ?: return emptyList()
        val seen = mutableSetOf<String>()
        val results = mutableListOf<NearbyPlaceResult>()

        for (el in arr) {
            if (!el.isJsonObject) continue
            val obj = el.asJsonObject
            val pLat = obj.get("lat")?.asString?.toDoubleOrNull() ?: continue
            val pLon = obj.get("lon")?.asString?.toDoubleOrNull() ?: continue
            val displayName = obj.get("display_name")?.asString.orEmpty()
            val rawName = obj.get("name")?.asString?.trim().orEmpty()
                .ifBlank { displayName.substringBefore(',').trim() }
            if (rawName.isBlank()) continue
            if (!seen.add(rawName.lowercase(Locale.US))) continue

            val addrObj = obj.get("address")?.takeIf { it.isJsonObject }?.asJsonObject
            val extraObj = obj.get("extratags")?.takeIf { it.isJsonObject }?.asJsonObject
            val directImg = extraObj?.get("image")?.asString?.trim().orEmpty()
                .takeIf { com.localside.ai.search.HtmlBlockExtractor.isUsableCardImageUrl(it) }
                .orEmpty()
            val wikiTag = extraObj?.get("wikipedia")?.asString?.trim().orEmpty()

            val hintParts = listOfNotNull(
                addrObj?.get("road")?.asString?.trim()?.takeIf { it.isNotEmpty() },
                addrObj?.get("suburb")?.asString?.trim()?.takeIf { it.isNotEmpty() }
                    ?: addrObj?.get("neighbourhood")?.asString?.trim()?.takeIf { it.isNotEmpty() },
                addrObj?.get("city")?.asString?.trim()?.takeIf { it.isNotEmpty() }
                    ?: addrObj?.get("town")?.asString?.trim()?.takeIf { it.isNotEmpty() }
                    ?: addrObj?.get("state_district")?.asString?.trim()?.takeIf { it.isNotEmpty() }
            ).distinct().filterNot { it.equals(rawName, ignoreCase = true) }

            val addressHint = hintParts.joinToString(", ").ifBlank {
                displayName.split(",").drop(1).take(2).joinToString(", ") { it.trim() }
            }
            val distKm = haversineKm(originLat, originLon, pLat, pLon)
            results += NearbyPlaceResult(
                name = rawName,
                addressHint = addressHint,
                latitude = pLat,
                longitude = pLon,
                distanceKm = distKm,
                imageUrl = directImg,
                wikipediaTag = wikiTag
            )
        }
        return results.sortedBy { it.distanceKm }.take(limit)
    }

    @SuppressLint("MissingPermission")
    private suspend fun fetchFusedLocationGms(
        appContext: Context,
        nowMs: Long,
        timeoutMs: Long
    ): Location? {
        return runCatching {
            val client = LocationServices.getFusedLocationProviderClient(appContext)
            // 1. Check warm GMS lastLocation first (<50ms indoors!)
            val lastLoc: Location? = withTimeoutOrNull(1_500L) {
                suspendCancellableCoroutine { cont ->
                    client.lastLocation
                        .addOnSuccessListener { loc -> if (cont.isActive) cont.resume(loc) }
                        .addOnFailureListener { if (cont.isActive) cont.resume(null) }
                }
            }
            if (lastLoc != null &&
                (nowMs - lastLoc.time) in 0..FRESH_FIX_MAX_AGE_MS &&
                lastLoc.accuracy > 0f &&
                lastLoc.accuracy <= FRESH_FIX_MAX_ACCURACY_M
            ) {
                return@runCatching lastLoc
            }

            // 2. Request a live single fix using BALANCED_POWER_ACCURACY (Wi-Fi + Cell + GPS: locks indoors fast!)
            val freshBalanced: Location? = withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine { cont ->
                    val cts = CancellationTokenSource()
                    cont.invokeOnCancellation { cts.cancel() }
                    client.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, cts.token)
                        .addOnSuccessListener { loc -> if (cont.isActive) cont.resume(loc) }
                        .addOnFailureListener { if (cont.isActive) cont.resume(null) }
                }
            }
            if (freshBalanced != null) return@runCatching freshBalanced

            // 3. Fallback to any cached GMS lastLocation even if slightly older
            lastLoc
        }.onFailure { err ->
            Log.d(TAG, "GMS FusedLocation unavailable, falling back to LocationManager: ${err.message}")
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    private fun findBestLastKnownLocation(lm: LocationManager): Location? {
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }.distinct()

        var best: Location? = null
        for (provider in providers) {
            val loc = runCatching { lm.getLastKnownLocation(provider) }.getOrNull() ?: continue
            if (best == null) {
                best = loc
            } else {
                val timeDelta = loc.time - best.time
                val isSignificantlyNewer = timeDelta > 120_000L
                val isSignificantlyOlder = timeDelta < -120_000L
                val isMoreAccurate = loc.accuracy > 0f && (best.accuracy <= 0f || loc.accuracy < best.accuracy)
                if (isSignificantlyNewer || (!isSignificantlyOlder && isMoreAccurate)) {
                    best = loc
                }
            }
        }
        return best
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestFreshPlatformLocation(
        appContext: Context,
        lm: LocationManager,
        timeoutMs: Long
    ): Location? {
        // Try NETWORK_PROVIDER first (fast indoor lock), then GPS_PROVIDER, then FUSED_PROVIDER
        val providers = buildList {
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.GPS_PROVIDER)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
        }.filter { p -> runCatching { lm.isProviderEnabled(p) }.getOrDefault(false) }

        for (provider in providers) {
            val fix = requestSingleFromProvider(appContext, lm, provider, timeoutMs = (timeoutMs / providers.size.coerceAtLeast(1)).coerceAtLeast(1_500L))
            if (fix != null) return fix
        }
        return null
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestSingleFromProvider(
        appContext: Context,
        lm: LocationManager,
        provider: String,
        timeoutMs: Long
    ): Location? {
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val signal = CancellationSignal()
                    cont.invokeOnCancellation { signal.cancel() }
                    runCatching {
                        lm.getCurrentLocation(provider, signal, appContext.mainExecutor) { loc ->
                            if (cont.isActive) cont.resume(loc)
                        }
                    }.onFailure { err ->
                        Log.w(TAG, "getCurrentLocation($provider) failed: ${err.message}")
                        if (cont.isActive) cont.resume(null)
                    }
                } else {
                    val listener = object : LocationListener {
                        override fun onLocationChanged(loc: Location) {
                            runCatching { lm.removeUpdates(this) }
                            if (cont.isActive) cont.resume(loc)
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
                        override fun onProviderEnabled(provider: String) = Unit
                        override fun onProviderDisabled(provider: String) = Unit
                    }
                    cont.invokeOnCancellation { runCatching { lm.removeUpdates(listener) } }
                    runCatching {
                        @Suppress("DEPRECATION")
                        lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                    }.onFailure { err ->
                        Log.w(TAG, "requestSingleUpdate($provider) failed: ${err.message}")
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
        }
    }

    private suspend fun reverseGeocodeAndroid(
        appContext: Context,
        lat: Double,
        lon: Double
    ): Pair<String, String> {
        if (!Geocoder.isPresent()) return "" to ""
        val address: Address = withTimeoutOrNull(3_000L) {
            runCatching {
                val geocoder = Geocoder(appContext, Locale.getDefault())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    suspendCancellableCoroutine { cont ->
                        geocoder.getFromLocation(lat, lon, 1, object : Geocoder.GeocodeListener {
                            override fun onGeocode(addresses: MutableList<Address>) {
                                if (cont.isActive) cont.resume(addresses.firstOrNull())
                            }
                            override fun onError(errorMessage: String?) {
                                if (cont.isActive) cont.resume(null)
                            }
                        })
                    }
                } else {
                    @Suppress("DEPRECATION")
                    geocoder.getFromLocation(lat, lon, 1)?.firstOrNull()
                }
            }.getOrNull()
        } ?: return "" to ""

        val areaParts = listOfNotNull(
            address.subLocality?.trim()?.takeIf { it.isNotEmpty() },
            address.locality?.trim()?.takeIf { it.isNotEmpty() },
            address.adminArea?.trim()?.takeIf { it.isNotEmpty() },
            address.countryName?.trim()?.takeIf { it.isNotEmpty() }
        ).distinct()
        val areaLabel = areaParts.joinToString(", ")
        val fullLine = (0..address.maxAddressLineIndex)
            .mapNotNull { idx -> address.getAddressLine(idx)?.trim()?.takeIf { it.isNotEmpty() } }
            .joinToString(", ")
            .ifBlank { areaLabel }
        return areaLabel to fullLine
    }

    private fun reverseGeocodeNominatim(lat: Double, lon: Double): Pair<String, String> {
        return runCatching {
            val urlStr = String.format(
                Locale.US,
                "https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=%.6f&lon=%.6f&addressdetails=1",
                lat,
                lon
            )
            val body = httpGetString(urlStr, timeoutMs = 4_000) ?: return "" to ""
            val obj = JsonParser.parseString(body).asJsonObject
            val addr = obj.get("address")?.takeIf { it.isJsonObject }?.asJsonObject
            val areaParts = listOfNotNull(
                addr?.get("suburb")?.asString?.trim()?.takeIf { it.isNotEmpty() }
                    ?: addr?.get("neighbourhood")?.asString?.trim()?.takeIf { it.isNotEmpty() },
                addr?.get("city")?.asString?.trim()?.takeIf { it.isNotEmpty() }
                    ?: addr?.get("town")?.asString?.trim()?.takeIf { it.isNotEmpty() }
                    ?: addr?.get("state_district")?.asString?.trim()?.takeIf { it.isNotEmpty() },
                addr?.get("state")?.asString?.trim()?.takeIf { it.isNotEmpty() },
                addr?.get("country")?.asString?.trim()?.takeIf { it.isNotEmpty() }
            ).distinct()
            val area = areaParts.joinToString(", ")
            val display = obj.get("display_name")?.asString?.trim().orEmpty().ifBlank { area }
            area to display
        }.getOrDefault("" to "")
    }

    private fun httpGetString(urlStr: String, timeoutMs: Int): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", "NeoAndroidAssistant/2.0 (contact: srijanb1997@gmail.com)")
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else {
                null
            }
        } catch (e: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
