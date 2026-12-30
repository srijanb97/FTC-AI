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
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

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

/**
 * Privacy-first, foreground-only Android GPS/Network location helper.
 * Uses Android's built-in [LocationManager] + [Geocoder] (zero Google Play Services location SDK
 * dependency) so Neo can answer "nearest / near me / closest" queries automatically on-device
 * without asking the user to type their location.
 */
object DeviceLocationHelper {
    private const val TAG = "DeviceLocationHelper"
    private const val FRESH_FIX_MAX_AGE_MS = 3 * 60 * 1000L
    private const val FRESH_FIX_MAX_ACCURACY_M = 150f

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
     * Pure helper building a concise GPS grounding preface so the model uses the user's real
     * location directly and includes clickable Google Maps links without asking where they are.
     */
    fun buildLocationContextPrefix(location: DeviceLocationSnapshot): String {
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
            appendLine("[Live Device GPS Location]")
            appendLine("Current place: $placePart")
            appendLine("Coordinates: ${location.coordsLabel}")
            appendLine(
                "Instruction: Use this live GPS location automatically to answer the user's request — do NOT ask the user for their location. For every recommended place or station, format as a bullet with **bold place name** + brief distance/direction context and include a clickable link like [Open in Google Maps](https://www.google.com/maps/search/?api=1&query=PLACE_NAME)."
            )
            appendLine()
        }
    }

    fun getCurrentLocationBlocking(context: Context, timeoutMs: Long = 6_000L): Result<DeviceLocationSnapshot> {
        return runBlocking(Dispatchers.IO) {
            getCurrentLocation(context, timeoutMs)
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun getCurrentLocation(
        context: Context,
        timeoutMs: Long = 6_000L
    ): Result<DeviceLocationSnapshot> = withContext(Dispatchers.IO) {
        if (!hasLocationPermission(context)) {
            return@withContext Result.failure(
                SecurityException("Location permission is not granted yet. Allow Location access for Neo to auto-detect nearby places.")
            )
        }

        val lm = context.applicationContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return@withContext Result.failure(IllegalStateException("Location service unavailable on this device."))

        val now = System.currentTimeMillis()
        val bestLast = findBestLastKnownLocation(lm)
        val location: Location? = if (
            bestLast != null &&
            (now - bestLast.time) in 0..FRESH_FIX_MAX_AGE_MS &&
            bestLast.accuracy > 0f &&
            bestLast.accuracy <= FRESH_FIX_MAX_ACCURACY_M
        ) {
            bestLast
        } else {
            val fresh = requestFreshLocation(context.applicationContext, lm, timeoutMs)
            fresh ?: bestLast
        }

        if (location == null) {
            return@withContext Result.failure(
                IllegalStateException("Could not acquire a GPS fix right now. Make sure Location/GPS is turned on.")
            )
        }

        val (areaLabel, fullAddress) = reverseGeocodeSafe(context.applicationContext, location.latitude, location.longitude)
        Result.success(
            DeviceLocationSnapshot(
                latitude = location.latitude,
                longitude = location.longitude,
                accuracyMeters = location.accuracy,
                areaLabel = areaLabel,
                fullAddress = fullAddress,
                provider = location.provider.orEmpty(),
                capturedAtMs = location.time.takeIf { it > 0L } ?: now
            )
        )
    }

    @SuppressLint("MissingPermission")
    private fun findBestLastKnownLocation(lm: LocationManager): Location? {
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }.distinct()

        var best: Location? = null
        for (provider in providers) {
            val loc = runCatching {
                if (lm.isProviderEnabled(provider) || provider == LocationManager.PASSIVE_PROVIDER) {
                    lm.getLastKnownLocation(provider)
                } else {
                    null
                }
            }.getOrNull() ?: continue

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
    private suspend fun requestFreshLocation(
        appContext: Context,
        lm: LocationManager,
        timeoutMs: Long
    ): Location? {
        val provider = pickActiveProvider(lm) ?: return null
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

    private fun pickActiveProvider(lm: LocationManager): String? {
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.GPS_PROVIDER)
        }
        return candidates.firstOrNull { provider ->
            runCatching { lm.isProviderEnabled(provider) }.getOrDefault(false)
        }
    }

    private suspend fun reverseGeocodeSafe(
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
}
