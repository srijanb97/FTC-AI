package com.localside.ai.data

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.os.SystemClock
import android.provider.OpenableColumns
import com.localside.ai.engine.DeviceHardwareProfile
import com.localside.ai.service.ModelDownloadService
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

class ModelRepository(
    context: Context,
    private val hardwareProfile: DeviceHardwareProfile,
    private val database: LocalSideDatabase,
    private val settingsStore: SettingsStore
) {
    private val appContext = context.applicationContext
    private val modelsDir = File(appContext.filesDir, "models").apply { mkdirs() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activeCalls = ConcurrentHashMap<String, Call>()
    private val cancelledIds = ConcurrentHashMap.newKeySet<String>()
    private val progressMap = ConcurrentHashMap<String, ModelDownloadProgress>()

    private val _models = MutableStateFlow<List<ModelEntry>>(emptyList())
    val models: StateFlow<List<ModelEntry>> = _models.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        val defaultSpecs = ModelCatalog.defaultModelsFor(hardwareProfile)
        val customSpecs = database.listCustomModels()
        val allSpecs = defaultSpecs + customSpecs

        val entries = allSpecs.map { spec ->
            val targetFile = File(modelsDir, spec.fileName)
            val partFile = File(modelsDir, "${spec.fileName}.part")
            val activeProgress = progressMap[spec.id]

            val isValidDownloaded = targetFile.exists() && targetFile.length() > 1_000_000L
            val progress = when {
                activeProgress?.status == DownloadStatus.DOWNLOADING && !cancelledIds.contains(spec.id) -> activeProgress
                isValidDownloaded -> ModelDownloadProgress(
                    status = DownloadStatus.DOWNLOADED,
                    bytesDownloaded = targetFile.length(),
                    totalBytes = targetFile.length()
                )
                activeProgress?.status == DownloadStatus.ERROR -> activeProgress
                partFile.exists() && partFile.length() > 0L -> ModelDownloadProgress(
                    status = DownloadStatus.NOT_DOWNLOADED,
                    bytesDownloaded = partFile.length(),
                    totalBytes = spec.expectedSizeBytes
                )
                else -> ModelDownloadProgress(
                    status = DownloadStatus.NOT_DOWNLOADED,
                    totalBytes = spec.expectedSizeBytes
                )
            }

            ModelEntry(
                spec = spec,
                localPath = if (isValidDownloaded) targetFile.absolutePath else null,
                actualSizeBytes = if (isValidDownloaded) targetFile.length() else 0L,
                downloadProgress = progress
            )
        }
        _models.value = entries
    }

    fun getAvailableStorageBytes(): Long {
        val stat = StatFs(modelsDir.absolutePath)
        return stat.availableBytes
    }

    fun getUsedModelsStorageBytes(): Long {
        return modelsDir.listFiles()?.sumOf { it.length() } ?: 0L
    }

    fun startDownload(modelId: String) {
        val entry = _models.value.firstOrNull { it.spec.id == modelId } ?: return
        if (activeJobs[modelId]?.isActive == true && !cancelledIds.contains(modelId)) return
        val spec = entry.spec
        if (spec.downloadUrl.isBlank()) return

        cancelledIds.remove(modelId)

        val initialPart = File(modelsDir, "${spec.fileName}.part")
        updateProgress(
            modelId,
            ModelDownloadProgress(
                status = DownloadStatus.DOWNLOADING,
                bytesDownloaded = if (initialPart.exists()) initialPart.length() else 0L,
                totalBytes = spec.expectedSizeBytes
            )
        )
        // Promote process to Foreground Service (dataSync) so switching apps never kills the socket
        ModelDownloadService.start(appContext)

        val job = scope.launch {
            val targetFile = File(modelsDir, spec.fileName)
            val partFile = File(modelsDir, "${spec.fileName}.part")

            try {
                var attempt = 0
                val maxAutoRetries = 6

                while (true) {
                    ensureActive()
                    if (cancelledIds.contains(modelId)) {
                        throw CancellationException("Download paused")
                    }

                    val existingBytes = if (partFile.exists()) partFile.length() else 0L
                    updateProgress(
                        modelId,
                        ModelDownloadProgress(
                            status = DownloadStatus.DOWNLOADING,
                            bytesDownloaded = existingBytes,
                            totalBytes = spec.expectedSizeBytes
                        )
                    )

                    try {
                        val requestBuilder = Request.Builder()
                            .url(spec.downloadUrl)
                            .header("User-Agent", "FTC-AI-Android/1.1")

                        if (existingBytes > 0L) {
                            requestBuilder.header("Range", "bytes=$existingBytes-")
                        }

                        val hfToken = settingsStore.settings.value.huggingFaceToken.trim()
                        if (hfToken.isNotEmpty() && spec.downloadUrl.contains("huggingface.co")) {
                            requestBuilder.header("Authorization", "Bearer $hfToken")
                        }

                        val call = httpClient.newCall(requestBuilder.build())
                        activeCalls[modelId] = call
                        if (cancelledIds.contains(modelId)) {
                            call.cancel()
                            throw CancellationException("Download paused")
                        }

                        call.execute().use { response ->
                            if (cancelledIds.contains(modelId)) {
                                throw CancellationException("Download paused")
                            }

                            if (response.code == 416 && partFile.exists() && partFile.length() > 1_000_000L) {
                                if (targetFile.exists()) targetFile.delete()
                                partFile.renameTo(targetFile)
                                progressMap.remove(modelId)
                                refresh()
                                return@launch
                            }

                            if (!response.isSuccessful) {
                                val hint = when (response.code) {
                                    401, 403 -> "Authentication required (add your Hugging Face token in Settings for gated models)."
                                    404 -> "Model file not found at URL (HTTP 404)."
                                    else -> "Download failed with HTTP ${response.code}."
                                }
                                throw IOException(hint)
                            }

                            val isResumed = response.code == 206 && existingBytes > 0L
                            val body = response.body ?: throw IOException("Empty response body.")
                            val contentLength = body.contentLength()
                            val totalExpected = when {
                                contentLength > 0L && isResumed -> existingBytes + contentLength
                                contentLength > 0L -> contentLength
                                else -> spec.expectedSizeBytes
                            }

                            val remainingNeeded = (totalExpected - if (isResumed) existingBytes else 0L).coerceAtLeast(0L)
                            if (remainingNeeded > getAvailableStorageBytes()) {
                                throw IOException("Not enough free storage on device for ${spec.name}.")
                            }

                            var downloaded = if (isResumed) existingBytes else 0L
                            var lastEmitMs = SystemClock.elapsedRealtime()
                            var lastEmitBytes = downloaded

                            FileOutputStream(partFile, isResumed).use { fos ->
                                body.byteStream().use { input ->
                                    val buffer = ByteArray(64 * 1024)
                                    while (true) {
                                        ensureActive()
                                        if (cancelledIds.contains(modelId)) {
                                            throw CancellationException("Download paused by user")
                                        }
                                        val read = input.read(buffer)
                                        if (read == -1) break
                                        if (cancelledIds.contains(modelId)) {
                                            throw CancellationException("Download paused by user")
                                        }
                                        fos.write(buffer, 0, read)
                                        downloaded += read

                                        val now = SystemClock.elapsedRealtime()
                                        val deltaMs = now - lastEmitMs
                                        if (deltaMs >= 250L && !cancelledIds.contains(modelId)) {
                                            val speed = ((downloaded - lastEmitBytes) * 1000L) / deltaMs.coerceAtLeast(1L)
                                            lastEmitMs = now
                                            lastEmitBytes = downloaded
                                            updateProgress(
                                                modelId,
                                                ModelDownloadProgress(
                                                    status = DownloadStatus.DOWNLOADING,
                                                    bytesDownloaded = downloaded,
                                                    totalBytes = totalExpected,
                                                    speedBytesPerSec = speed
                                                )
                                            )
                                        }
                                    }
                                    fos.flush()
                                }
                            }

                            if (cancelledIds.contains(modelId)) {
                                throw CancellationException("Download paused by user")
                            }

                            if (totalExpected > 0L && partFile.length() < (totalExpected * 0.98).toLong()) {
                                throw EOFException(
                                    "Download stream interrupted early (${partFile.length()} of $totalExpected bytes)."
                                )
                            }

                            if (targetFile.exists()) targetFile.delete()
                            if (!partFile.renameTo(targetFile)) {
                                throw IOException("Could not finalize downloaded model file.")
                            }
                            progressMap.remove(modelId)
                            refresh()
                            return@launch
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Throwable) {
                        if (cancelledIds.contains(modelId)) {
                            throw CancellationException("Download paused by user")
                        }
                        if (attempt < maxAutoRetries && isTransientNetworkError(e)) {
                            attempt++
                            val backoffMs = (1_500L * attempt).coerceAtMost(6_000L)
                            updateProgress(
                                modelId,
                                ModelDownloadProgress(
                                    status = DownloadStatus.DOWNLOADING,
                                    bytesDownloaded = if (partFile.exists()) partFile.length() else 0L,
                                    totalBytes = spec.expectedSizeBytes,
                                    speedBytesPerSec = 0L
                                )
                            )
                            delay(backoffMs)
                            continue
                        }
                        throw e
                    }
                }
            } catch (ce: CancellationException) {
                progressMap.remove(modelId)
                refresh()
                throw ce
            } catch (e: Throwable) {
                // Closing the OkHttp socket via call.cancel() throws IOException/SocketException —
                // treat that cleanly as a user pause rather than a download error.
                if (cancelledIds.contains(modelId)) {
                    progressMap.remove(modelId)
                    refresh()
                } else {
                    updateProgress(
                        modelId,
                        ModelDownloadProgress(
                            status = DownloadStatus.ERROR,
                            bytesDownloaded = if (partFile.exists()) partFile.length() else 0L,
                            totalBytes = spec.expectedSizeBytes,
                            errorMessage = e.message ?: "Download failed"
                        )
                    )
                }
            } finally {
                activeCalls.remove(modelId)
                activeJobs.remove(modelId)
            }
        }
        activeJobs[modelId] = job
    }

    private fun isTransientNetworkError(e: Throwable): Boolean {
        if (e is SocketException ||
            e is SocketTimeoutException ||
            e is SSLException ||
            e is EOFException ||
            e is ProtocolException ||
            e is InterruptedIOException ||
            e is UnknownHostException
        ) {
            return true
        }
        val msg = e.message?.lowercase().orEmpty()
        return msg.contains("software caused connection abort") ||
            msg.contains("connection reset") ||
            msg.contains("broken pipe") ||
            msg.contains("unexpected end of stream") ||
            msg.contains("timeout")
    }

    /** Pauses all currently active downloads (e.g., from the background notification Pause button). */
    fun pauseAllDownloads() {
        val activeIds = (activeJobs.keys + activeCalls.keys).toSet()
        activeIds.forEach { cancelDownload(it) }
    }

    /** Pauses the active download immediately while preserving partial bytes for resume. */
    fun cancelDownload(modelId: String) {
        cancelledIds.add(modelId)
        activeCalls.remove(modelId)?.cancel()
        activeJobs.remove(modelId)?.cancel()
        progressMap.remove(modelId)
        refresh()
    }

    /** Stops the active download immediately and deletes any partial .part file. */
    fun stopAndDiscardDownload(modelId: String) {
        cancelledIds.add(modelId)
        activeCalls.remove(modelId)?.cancel()
        activeJobs.remove(modelId)?.cancel()
        progressMap.remove(modelId)
        val entry = _models.value.firstOrNull { it.spec.id == modelId }
        if (entry != null) {
            File(modelsDir, "${entry.spec.fileName}.part").delete()
        }
        refresh()
    }

    fun deleteModel(modelId: String) {
        stopAndDiscardDownload(modelId)
        val entry = _models.value.firstOrNull { it.spec.id == modelId } ?: return
        File(modelsDir, entry.spec.fileName).delete()
        File(modelsDir, "${entry.spec.fileName}.part").delete()
        if (entry.spec.isCustom) {
            database.deleteCustomModel(modelId)
        }
        progressMap.remove(modelId)
        refresh()
    }

    suspend fun importLocalModel(uri: Uri): Result<CatalogModelSpec> = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = appContext.contentResolver
            var displayName = "imported_${System.currentTimeMillis()}.litertlm"
            var fileSize = 0L

            resolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0) {
                        displayName = cursor.getString(nameIdx) ?: displayName
                    }
                    if (sizeIdx >= 0) {
                        fileSize = cursor.getLong(sizeIdx)
                    }
                }
            }

            if (!displayName.endsWith(".litertlm", ignoreCase = true) &&
                !displayName.endsWith(".task", ignoreCase = true)
            ) {
                throw IllegalArgumentException("Please select a .litertlm or .task model file.")
            }

            val sanitizedName = displayName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val destFile = File(modelsDir, sanitizedName)
            val tmpFile = File(modelsDir, "$sanitizedName.import")

            resolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tmpFile).use { output ->
                    input.copyTo(output, bufferSize = 256 * 1024)
                }
            } ?: throw IOException("Could not open selected file.")

            if (destFile.exists()) destFile.delete()
            if (!tmpFile.renameTo(destFile)) {
                throw IOException("Failed to save imported model into app storage.")
            }

            val actualBytes = destFile.length()
            val isTensorNpu = sanitizedName.contains("google_tensor", ignoreCase = true)
            val supportsVision = ModelCatalog.inferVisionSupport(sanitizedName)
            val supportsAudio = ModelCatalog.inferAudioSupport(sanitizedName)
            val prettyName = sanitizedName.substringBeforeLast('.').replace('_', ' ')
            val spec = CatalogModelSpec(
                id = "custom_${UUID.randomUUID().toString().take(8)}",
                name = prettyName,
                family = ModelFamily.CUSTOM,
                category = ModelCategory.GENERAL,
                parameterLabel = "Imported",
                quantizationLabel = if (isTensorNpu) "Tensor NPU" else ".litertlm",
                description = "Locally imported LiteRT-LM model ($sanitizedName).",
                fileName = sanitizedName,
                downloadUrl = "",
                expectedSizeBytes = if (actualBytes > 0L) actualBytes else fileSize,
                minRecommendedRamGb = 6,
                contextTokens = 4096,
                isTensorNpuVariant = isTensorNpu,
                supportsVision = supportsVision,
                supportsAudio = supportsAudio,
                badgeText = if (supportsVision) "Imported · Vision" else "Imported",
                isCustom = true
            )
            database.saveCustomModel(spec)
            refresh()
            spec
        }
    }

    fun addCustomUrlModel(
        displayName: String,
        url: String,
        expectedSizeBytes: Long = 0L,
        forceVision: Boolean? = null
    ): Result<CatalogModelSpec> {
        return runCatching {
            val trimmedUrl = url.trim()
            if (!trimmedUrl.startsWith("https://")) {
                throw IllegalArgumentException("URL must start with https://")
            }
            val fileName = trimmedUrl.substringAfterLast('/').substringBefore('?')
            if (!fileName.endsWith(".litertlm", ignoreCase = true) &&
                !fileName.endsWith(".task", ignoreCase = true)
            ) {
                throw IllegalArgumentException("URL must point directly to a .litertlm or .task file (e.g. Hugging Face /resolve/main/...).")
            }
            val safeFile = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val isTensorNpu = safeFile.contains("google_tensor", ignoreCase = true)
            val supportsVision = forceVision ?: ModelCatalog.inferVisionSupport(safeFile)
            val supportsAudio = ModelCatalog.inferAudioSupport(safeFile)
            val spec = CatalogModelSpec(
                id = "url_${UUID.randomUUID().toString().take(8)}",
                name = displayName.trim().ifBlank { safeFile.substringBeforeLast('.').replace('_', ' ') },
                family = ModelFamily.CUSTOM,
                category = ModelCategory.GENERAL,
                parameterLabel = "Hugging Face",
                quantizationLabel = if (isTensorNpu) "Tensor NPU" else if (supportsVision) "GPU / CPU · Vision" else "GPU / CPU",
                description = "Community model from $trimmedUrl",
                fileName = safeFile,
                downloadUrl = trimmedUrl,
                expectedSizeBytes = expectedSizeBytes,
                minRecommendedRamGb = 6,
                contextTokens = 4096,
                isTensorNpuVariant = isTensorNpu,
                supportsVision = supportsVision,
                supportsAudio = supportsAudio,
                badgeText = if (supportsVision) "Custom · Vision" else "Custom HF",
                isCustom = true
            )
            database.saveCustomModel(spec)
            refresh()
            spec
        }
    }

    fun addHuggingFaceFile(file: HuggingFaceModelFile): Result<CatalogModelSpec> {
        val prettyName = file.fileName.substringBeforeLast('.').replace('_', ' ')
        return addCustomUrlModel(
            displayName = prettyName,
            url = file.downloadUrl,
            expectedSizeBytes = file.sizeBytes,
            forceVision = file.supportsVision
        )
    }

    private fun updateProgress(modelId: String, progress: ModelDownloadProgress) {
        progressMap[modelId] = progress
        refresh()
    }
}
