package com.localside.ai.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object ImageAttachmentHelper {
    private const val TARGET_MAX_EDGE = 1280

    fun createCameraCaptureFileAndUri(context: Context): Pair<File, Uri> {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        val photoFile = File(dir, "capture_${System.currentTimeMillis()}.jpg")
        val contentUri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            photoFile
        )
        return photoFile to contentUri
    }

    internal fun computeScaledDimensions(
        width: Int,
        height: Int,
        maxEdge: Int = TARGET_MAX_EDGE
    ): Pair<Int, Int> {
        val safeW = width.coerceAtLeast(1)
        val safeH = height.coerceAtLeast(1)
        val currentMax = maxOf(safeW, safeH)
        if (currentMax <= maxEdge) return safeW to safeH
        val scale = maxEdge.toFloat() / currentMax.toFloat()
        return (safeW * scale).toInt().coerceAtLeast(1) to (safeH * scale).toInt().coerceAtLeast(1)
    }

    suspend fun saveResizedAttachment(context: Context, sourceUri: Uri): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val outputBitmap = decodeAndScaleBitmap(context, sourceUri)
                try {
                    val outDir = File(context.filesDir, "attachments").apply { mkdirs() }
                    val destFile = File(outDir, "attach_${UUID.randomUUID().toString().take(8)}.jpg")
                    FileOutputStream(destFile).use { out ->
                        outputBitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
                        out.flush()
                    }
                    destFile.absolutePath
                } finally {
                    if (!outputBitmap.isRecycled) {
                        outputBitmap.recycle()
                    }
                }
            }
        }

    private fun decodeAndScaleBitmap(context: Context, sourceUri: Uri): Bitmap {
        // API 28+ ImageDecoder handles EXIF rotation, HEIC/WEBP/PNG/JPEG, and single-pass downscaling cleanly.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val decoded = runCatching {
                val source = ImageDecoder.createSource(context.contentResolver, sourceUri)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val (targetW, targetH) = computeScaledDimensions(info.size.width, info.size.height)
                    if (targetW != info.size.width || targetH != info.size.height) {
                        decoder.setTargetSize(targetW, targetH)
                    }
                }
            }.getOrNull()
            if (decoded != null) {
                return decoded
            }
        }

        val resolver = context.contentResolver
        val probe = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val probeStream = resolver.openInputStream(sourceUri)
            ?: throw IllegalStateException("Unable to open image stream.")
        probeStream.use { input ->
            // Note: decodeStream intentionally returns null when inJustDecodeBounds == true.
            BitmapFactory.decodeStream(input, null, probe)
        }

        val maxSide = maxOf(probe.outWidth, probe.outHeight).coerceAtLeast(1)
        var downsample = 1
        while (maxSide / (downsample * 2) >= TARGET_MAX_EDGE) {
            downsample *= 2
        }

        val opts = BitmapFactory.Options().apply { inSampleSize = downsample }
        val decodeStream = resolver.openInputStream(sourceUri)
            ?: throw IllegalStateException("Unable to read image stream.")
        val rawBitmap = decodeStream.use { input ->
            BitmapFactory.decodeStream(input, null, opts)
        } ?: throw IllegalStateException("Unable to decode image.")

        val (targetW, targetH) = computeScaledDimensions(rawBitmap.width, rawBitmap.height)
        return if (targetW != rawBitmap.width || targetH != rawBitmap.height) {
            Bitmap.createScaledBitmap(rawBitmap, targetW, targetH, true).also {
                if (it !== rawBitmap) rawBitmap.recycle()
            }
        } else {
            rawBitmap
        }
    }
}
