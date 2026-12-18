package com.localside.ai.data

import com.google.gson.JsonParser
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

data class HuggingFaceModelFile(
    val repoId: String,
    val path: String,
    val sizeBytes: Long,
    val downloadUrl: String,
    val supportsVision: Boolean,
    val isTensorNpu: Boolean
) {
    val fileName: String
        get() = path.substringAfterLast('/')
}

/**
 * Inspects any Hugging Face model repository (via owner/repo or huggingface.co URL)
 * and lists all compatible .litertlm / .task model bundles with their exact sizes.
 */
object HuggingFaceRepoInspector {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    /**
     * Normalizes user input such as:
     * - "owner/repo"
     * - "https://huggingface.co/owner/repo"
     * - "https://huggingface.co/owner/repo/tree/main"
     * - "https://huggingface.co/owner/repo/blob/main/file.litertlm"
     * into "owner/repo", or returns null if invalid.
     */
    fun normalizeRepoId(rawInput: String): String? {
        val trimmed = rawInput.trim().removeSuffix("/")
        if (trimmed.isEmpty()) return null

        val withoutPrefix = trimmed
            .removePrefix("https://huggingface.co/")
            .removePrefix("http://huggingface.co/")
            .removePrefix("huggingface.co/")
            .trimStart('/')

        val segments = withoutPrefix.split('/').filter { it.isNotBlank() }
        if (segments.size < 2) return null
        val owner = segments[0]
        val repo = segments[1]
        val validPart = Regex("^[A-Za-z0-9._-]+$")
        if (!validPart.matches(owner) || !validPart.matches(repo)) return null
        return "$owner/$repo"
    }

    fun isDirectModelUrl(rawInput: String): Boolean {
        val trimmed = rawInput.trim().substringBefore('?')
        return trimmed.startsWith("https://") &&
            (trimmed.endsWith(".litertlm", ignoreCase = true) ||
                trimmed.endsWith(".task", ignoreCase = true)) &&
            trimmed.contains("/resolve/")
    }

    suspend fun listCompatibleFiles(
        rawInput: String,
        hfToken: String = ""
    ): Result<List<HuggingFaceModelFile>> = withContext(Dispatchers.IO) {
        runCatching {
            val repoId = normalizeRepoId(rawInput)
                ?: throw IllegalArgumentException("Enter a valid Hugging Face repo (e.g. owner/repo) or URL.")

            val treeUrl = "https://huggingface.co/api/models/$repoId/tree/main?recursive=true"
            val reqBuilder = Request.Builder()
                .url(treeUrl)
                .header("User-Agent", "LocalSideAI-Android/1.0")
                .header("Accept", "application/json")

            val token = hfToken.trim()
            if (token.isNotEmpty()) {
                reqBuilder.header("Authorization", "Bearer $token")
            }

            httpClient.newCall(reqBuilder.build()).execute().use { res ->
                if (!res.isSuccessful) {
                    val hint = when (res.code) {
                        401, 403 -> "Repo is gated or private. Add your Hugging Face token in Settings."
                        404 -> "Repository '$repoId' not found on Hugging Face."
                        else -> "Hugging Face API error (HTTP ${res.code})."
                    }
                    throw IllegalStateException(hint)
                }
                val body = res.body?.string().orEmpty()
                val files = parseTreeJson(repoId, body)
                if (files.isEmpty()) {
                    throw IllegalStateException(
                        "No .litertlm or .task files found in '$repoId'. (GGUF/Safetensors models must be converted to .litertlm first.)"
                    )
                }
                files
            }
        }
    }

    internal fun parseTreeJson(repoId: String, json: String): List<HuggingFaceModelFile> {
        val element = JsonParser.parseString(json)
        if (!element.isJsonArray) return emptyList()
        val arr = element.asJsonArray
        val out = mutableListOf<HuggingFaceModelFile>()
        for (item in arr) {
            if (!item.isJsonObject) continue
            val obj = item.asJsonObject
            val type = obj.get("type")?.asString.orEmpty()
            if (type != "file") continue
            val path = obj.get("path")?.asString.orEmpty()
            if (!path.endsWith(".litertlm", ignoreCase = true) &&
                !path.endsWith(".task", ignoreCase = true)
            ) {
                continue
            }
            val lfsSize = obj.getAsJsonObject("lfs")?.get("size")?.asLong ?: 0L
            val directSize = obj.get("size")?.asLong ?: 0L
            val size = if (lfsSize > 0L) lfsSize else directSize
            val downloadUrl = "https://huggingface.co/$repoId/resolve/main/$path"
            out += HuggingFaceModelFile(
                repoId = repoId,
                path = path,
                sizeBytes = size,
                downloadUrl = downloadUrl,
                supportsVision = ModelCatalog.inferVisionSupport(path) || ModelCatalog.inferVisionSupport(repoId),
                isTensorNpu = path.contains("google_tensor", ignoreCase = true)
            )
        }
        return out.sortedBy { it.sizeBytes }
    }
}
