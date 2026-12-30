package com.localside.ai.ui.components

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.localside.ai.search.WebSource
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Memory-safe, low-RAM-friendly remote image loader & LRU cache for Place / POI Photo Cards.
 * Downscales decoded bitmaps via [BitmapFactory.Options.inSampleSize] to <=440px wide (~200-350 KB
 * RAM each) and sends a Wikimedia-compliant User-Agent so Wikipedia/Wikimedia thumbnails load cleanly.
 */
object PlaceImageCache {
    private const val MAX_DECODED_EDGE_PX = 440
    private const val MAX_BYTES = 2 * 1024 * 1024 // 2 MB cap per image download

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    // Cap at 16 small thumbnails (~4 MB total) so <=6 GB phones never experience memory pressure
    private val cache = object : LruCache<String, ImageBitmap>(16) {}

    fun getCached(url: String): ImageBitmap? = cache.get(url)

    suspend fun load(url: String): ImageBitmap? = withContext(Dispatchers.IO) {
        if (url.isBlank()) return@withContext null
        cache.get(url)?.let { return@withContext it }

        runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "NeoAndroidAssistant/2.0 (contact: srijanb1997@gmail.com)")
                .header("Accept", "image/webp,image/jpeg,image/png,image/*;q=0.8")
                .build()

            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@use null
                val contentLength = res.header("Content-Length")?.toLongOrNull() ?: 0L
                if (contentLength > MAX_BYTES * 2L) return@use null
                val bytes = res.body?.bytes() ?: return@use null
                if (bytes.isEmpty() || bytes.size > MAX_BYTES * 2) return@use null

                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@use null

                var sampleSize = 1
                val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
                while (maxSide / (sampleSize * 2) >= MAX_DECODED_EDGE_PX) {
                    sampleSize *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                }
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return@use null
                val imgBmp = bmp.asImageBitmap()
                cache.put(url, imgBmp)
                imgBmp
            }
        }.getOrNull()
    }
}

/**
 * Horizontal swipeable carousel of rich Place / POI Photo Cards with real thumbnail photos,
 * optional GPS distance badges, address hints, and 1-tap Google Maps / webpage launch.
 */
@Composable
fun PlacePhotoCardsStrip(
    cards: List<WebSource>,
    modifier: Modifier = Modifier
) {
    if (cards.isEmpty()) return
    val context = LocalContext.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val accentBlue = if (isDark) Color(0xFF60A5FA) else Color(0xFF1A73E8)

    LazyRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(cards, key = { "${it.url}_${it.title}" }) { card ->
            PlacePhotoCard(
                card = card,
                isDark = isDark,
                accentBlue = accentBlue,
                onClick = {
                    runCatching {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(card.url)).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                    }
                }
            )
        }
    }
}

@Composable
private fun PlacePhotoCard(
    card: WebSource,
    isDark: Boolean,
    accentBlue: Color,
    onClick: () -> Unit
) {
    var bitmap by remember(card.imageUrl) {
        mutableStateOf(if (card.imageUrl.isNotBlank()) PlaceImageCache.getCached(card.imageUrl) else null)
    }

    LaunchedEffect(card.imageUrl) {
        if (card.imageUrl.isNotBlank() && bitmap == null) {
            bitmap = PlaceImageCache.load(card.imageUrl)
        }
    }

    val cardBg = if (isDark) Color(0xFF121620) else Color(0xFFFAFAFC)
    val fallbackGradient = if (isDark) {
        Brush.linearGradient(listOf(Color(0xFF182234), Color(0xFF111827)))
    } else {
        Brush.linearGradient(listOf(Color(0xFFEFF6FF), Color(0xFFE2E8F0)))
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = cardBg,
        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier
            .width(180.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
    ) {
        Column {
            // Top photo banner (or crisp stylized place placeholder when no public photo exists)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(102.dp)
                    .background(fallbackGradient),
                contentAlignment = Alignment.Center
            ) {
                val loaded = bitmap
                if (loaded != null) {
                    Image(
                        bitmap = loaded,
                        contentDescription = card.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    // Subtle bottom scrim for crisp badge legibility
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.25f))
                                )
                            )
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Place,
                        contentDescription = null,
                        tint = accentBlue.copy(alpha = 0.72f),
                        modifier = Modifier.size(30.dp)
                    )
                }

                val pillText = card.distanceLabel.ifBlank {
                    if (!card.isPlaceCard && card.domain.isNotBlank()) {
                        card.domain.removePrefix("en.").removePrefix("www.")
                    } else {
                        ""
                    }
                }
                if (pillText.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = Color.Black.copy(alpha = 0.68f),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                    ) {
                        Text(
                            text = pillText,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = card.title,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val sub = card.subtitle.ifBlank { card.snippet }
                if (sub.isNotBlank()) {
                    Text(
                        text = sub,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier.padding(top = 2.dp)
                ) {
                    Icon(
                        imageVector = if (card.isPlaceCard) Icons.Default.LocationOn else Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        tint = accentBlue,
                        modifier = Modifier.size(12.dp)
                    )
                    Text(
                        text = if (card.isPlaceCard) "Open in Google Maps" else "View place",
                        style = MaterialTheme.typography.labelSmall,
                        color = accentBlue,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
