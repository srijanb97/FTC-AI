package com.localside.ai.data

import com.localside.ai.engine.DeviceHardwareProfile
import com.localside.ai.engine.TensorGeneration

enum class ModelFamily(val label: String) {
    GEMMA("Gemma"),
    QWEN("Qwen"),
    LITE("Lite"),
    CUSTOM("Custom")
}

enum class ModelCategory(val label: String) {
    GENERAL("General"),
    CODING("Coding"),
    FAST("Ultra-Fast"),
    PRO("High Capability")
}

data class CatalogModelSpec(
    val id: String,
    val name: String,
    val family: ModelFamily,
    val category: ModelCategory,
    val parameterLabel: String,
    val quantizationLabel: String,
    val description: String,
    val fileName: String,
    val downloadUrl: String,
    val expectedSizeBytes: Long,
    val minRecommendedRamGb: Int,
    val contextTokens: Int,
    val isTensorNpuVariant: Boolean = false,
    val supportsVision: Boolean = false,
    val supportsAudio: Boolean = false,
    val preferCpuBackend: Boolean = false,
    val supportsToolCalling: Boolean = true,
    val badgeText: String? = null,
    val isCustom: Boolean = false
)

enum class DownloadStatus {
    NOT_DOWNLOADED,
    DOWNLOADING,
    DOWNLOADED,
    ERROR
}

data class ModelDownloadProgress(
    val status: DownloadStatus = DownloadStatus.NOT_DOWNLOADED,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val errorMessage: String? = null
) {
    val fraction: Float
        get() = if (totalBytes > 0L) {
            (bytesDownloaded.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }
}

data class ModelEntry(
    val spec: CatalogModelSpec,
    val localPath: String?,
    val actualSizeBytes: Long,
    val downloadProgress: ModelDownloadProgress
) {
    val isReady: Boolean
        get() = downloadProgress.status == DownloadStatus.DOWNLOADED && localPath != null
}

object ModelCatalog {
    /**
     * Returns curated, ungated .litertlm models from Hugging Face litert-community.
     * - On Pixel 11 (Tensor G6) and Pixel 10 (Tensor G5), surfaces the AOT Google Tensor NPU build
     *   of Gemma 4 E2B first while keeping universal GPU/CPU models available.
     * - On compact-RAM (<=6 GB) phones, prioritizes ultra-light 99M-600M models at the top so
     *   users immediately pick smooth, zero-lag options.
     */
    fun defaultModelsFor(profile: DeviceHardwareProfile): List<CatalogModelSpec> {
        val list = mutableListOf<CatalogModelSpec>()

        // 1. Pixel Tensor NPU-accelerated flagship option (only shown on matching Tensor G6/G5 hardware)
        if (profile.tensorGeneration == TensorGeneration.TENSOR_G6) {
            list += CatalogModelSpec(
                id = "gemma-4-e2b-tensor-g6",
                name = "Gemma 4 E2B (Tensor G6 TPU)",
                family = ModelFamily.GEMMA,
                category = ModelCategory.GENERAL,
                parameterLabel = "2B Effective",
                quantizationLabel = "Tensor G6 NPU · Vision · Audio",
                description = "AOT-compiled for Pixel 11 Google Tensor G6 TPU/NPU. Supports camera/image & native multilingual voice understanding, writing, reasoning, and tool tasks.",
                fileName = "gemma-4-E2B-it_Google_Tensor_G6.litertlm",
                downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it_Google_Tensor_G6.litertlm",
                expectedSizeBytes = 3_453_960_202L,
                minRecommendedRamGb = 8,
                contextTokens = 4096,
                isTensorNpuVariant = true,
                supportsVision = true,
                supportsAudio = true,
                badgeText = "Pixel 11 TPU · Vision · Audio"
            )
        } else if (profile.tensorGeneration == TensorGeneration.TENSOR_G5) {
            list += CatalogModelSpec(
                id = "gemma-4-e2b-tensor-g5",
                name = "Gemma 4 E2B (Tensor G5 TPU)",
                family = ModelFamily.GEMMA,
                category = ModelCategory.GENERAL,
                parameterLabel = "2B Effective",
                quantizationLabel = "Tensor G5 NPU · Vision · Audio",
                description = "AOT-compiled for Pixel 10 Google Tensor G5 TPU/NPU with multimodal vision and native voice audio support.",
                fileName = "gemma-4-E2B-it_Google_Tensor_G5.litertlm",
                downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it_Google_Tensor_G5.litertlm",
                expectedSizeBytes = 3_206_299_658L,
                minRecommendedRamGb = 8,
                contextTokens = 4096,
                isTensorNpuVariant = true,
                supportsVision = true,
                supportsAudio = true,
                badgeText = "Pixel 10 TPU · Vision · Audio"
            )
        }

        // Ultra-compact models designed specifically for 4-6 GB RAM phones (all verified ungated)
        val smolLm2360m = CatalogModelSpec(
            id = "smollm2-360m-instruct",
            name = "SmolLM2 360M (Ultra-Light)",
            family = ModelFamily.LITE,
            category = ModelCategory.FAST,
            parameterLabel = "360M",
            quantizationLabel = "INT8 · CPU-Optimized",
            description = "Built for 4–6 GB RAM phones: ~40% lighter compute than 0.6B models for smooth, lag-free offline chat, drafts, and summaries.",
            fileName = "SmolLM2_360M_instruct.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/SmolLM2-360M-Instruct/resolve/main/SmolLM2_360M_instruct.litertlm",
            expectedSizeBytes = 373_719_040L,
            minRecommendedRamGb = 3,
            contextTokens = 4096,
            preferCpuBackend = true,
            supportsToolCalling = false,
            badgeText = "Best for 4 GB RAM"
        )

        val lfm25Vl450m = CatalogModelSpec(
            id = "lfm2.5-vl-450m-int4",
            name = "LFM2.5-VL 450M (Compact Vision)",
            family = ModelFamily.LITE,
            category = ModelCategory.FAST,
            parameterLabel = "450M",
            quantizationLabel = "INT4 · Vision · CPU/GPU",
            description = "Ultra-compact 398 MB vision-language model bringing offline camera & photo understanding to 4–6 GB RAM phones.",
            fileName = "LFM2.5-VL-450M_int4_fixB_v0200.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/LFM2.5-VL-450M/resolve/main/LFM2.5-VL-450M_int4_fixB_v0200.litertlm",
            expectedSizeBytes = 416_989_184L,
            minRecommendedRamGb = 4,
            contextTokens = 4096,
            supportsVision = true,
            preferCpuBackend = true,
            supportsToolCalling = false,
            badgeText = "4 GB RAM · Vision"
        )

        val klm16Micro = CatalogModelSpec(
            id = "klm-1.6-chat-99m",
            name = "KLM 1.6 Chat (99M Micro)",
            family = ModelFamily.LITE,
            category = ModelCategory.FAST,
            parameterLabel = "99M",
            quantizationLabel = "INT8 · CPU Micro",
            description = "Tiny 106 MB hybrid chat model for extreme low-RAM (3–4 GB) phones with instant load times and minimal battery/memory footprint.",
            fileName = "KLM-1.6-Chat_int8.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/KLM-1.6-Chat/resolve/main/KLM-1.6-Chat_int8.litertlm",
            expectedSizeBytes = 111_163_776L,
            minRecommendedRamGb = 2,
            contextTokens = 4096,
            preferCpuBackend = true,
            supportsToolCalling = false,
            badgeText = "106 MB · Ultra-Tiny"
        )

        // 2. Universal Qwen 3 0.6B — tiny 328 MB starter for instant testing & side-by-side on ANY phone
        val qwen3Starter = CatalogModelSpec(
            id = "qwen3-0.6b-int4",
            name = "Qwen 3 0.6B (Fast INT4)",
            family = ModelFamily.QWEN,
            category = ModelCategory.FAST,
            parameterLabel = "0.6B",
            quantizationLabel = "INT4 · GPU/CPU",
            description = "Compact 328 MB model with blazing token speed. Ideal starter for quick rewrites, summaries, and side-by-side testing on any phone.",
            fileName = "Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm",
            expectedSizeBytes = 343_490_560L,
            minRecommendedRamGb = 4,
            contextTokens = 4096,
            supportsToolCalling = false,
            badgeText = "Fast Starter"
        )

        if (profile.isCompactRamDevice) {
            // Put smooth 3-4 GB models right at the top on <=6 GB RAM phones
            list += smolLm2360m
            list += lfm25Vl450m
            list += qwen3Starter
            list += klm16Micro
        } else {
            list += qwen3Starter
        }

        // 3. Universal Gemma 4 E2B — runs on GPU + CPU on every Play Store device with Vision & Audio!
        list += CatalogModelSpec(
            id = "gemma-4-e2b-universal",
            name = "Gemma 4 E2B (Universal)",
            family = ModelFamily.GEMMA,
            category = ModelCategory.GENERAL,
            parameterLabel = "2B Effective",
            quantizationLabel = "Mixed 2/4/8-bit · Vision · Audio",
            description = "Google's multimodal Gemma 4 model with camera/image & native multilingual voice audio understanding across Pixel and non-Pixel phones.",
            fileName = "gemma-4-E2B-it.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
            expectedSizeBytes = 2_481_831_936L,
            minRecommendedRamGb = 6,
            contextTokens = 32768,
            supportsVision = true,
            supportsAudio = true,
            badgeText = if (profile.supportsTensorNpu) "GPU / CPU · Vision · Audio" else "Recommended · Vision · Audio"
        )

        // 4. Qwen 2.5 Coder 1.5B INT4 — fast mobile coding assistant
        list += CatalogModelSpec(
            id = "qwen2.5-coder-1.5b-int4",
            name = "Qwen 2.5 Coder 1.5B",
            family = ModelFamily.QWEN,
            category = ModelCategory.CODING,
            parameterLabel = "1.5B",
            quantizationLabel = "INT4 · GPU/CPU",
            description = "Purpose-built for mobile coding: fast code generation, bug fixes, Kotlin/Python/JS helpers, and refactoring in 1.04 GB.",
            fileName = "Qwen2.5-Coder-1.5B-Instruct_int4.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen2.5-Coder-1.5B-Instruct/resolve/main/Qwen2.5-Coder-1.5B-Instruct_int4.litertlm",
            expectedSizeBytes = 1_118_076_928L,
            minRecommendedRamGb = 6,
            contextTokens = 4096,
            badgeText = "Best Fast Coder"
        )

        // 5. Qwen 2.5 1.5B Instruct — balanced assistant & multilingual
        list += CatalogModelSpec(
            id = "qwen2.5-1.5b-instruct",
            name = "Qwen 2.5 1.5B Instruct",
            family = ModelFamily.QWEN,
            category = ModelCategory.GENERAL,
            parameterLabel = "1.5B",
            quantizationLabel = "INT8 · GPU/CPU",
            description = "High-precision 8-bit Qwen 2.5 assistant for multilingual translation, Q&A, and crisp structured explanations.",
            fileName = "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
            expectedSizeBytes = 1_597_922_856L,
            minRecommendedRamGb = 6,
            contextTokens = 4096
        )

        // 6. Qwen 2.5 Coder 3B — deep coding assistant
        list += CatalogModelSpec(
            id = "qwen2.5-coder-3b",
            name = "Qwen 2.5 Coder 3B",
            family = ModelFamily.QWEN,
            category = ModelCategory.CODING,
            parameterLabel = "3B",
            quantizationLabel = "INT8 · GPU/CPU",
            description = "Stronger multi-file reasoning, algorithm design, debugging, and unit tests. Ideal for Pixel 11 (12–16 GB RAM).",
            fileName = "Qwen2.5_Coder_3B_It.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/Qwen2.5-Coder-3B-Instruct/resolve/main/Qwen2.5_Coder_3B_It.litertlm",
            expectedSizeBytes = 3_433_083_824L,
            minRecommendedRamGb = 8,
            contextTokens = 4096,
            badgeText = "Pro Coder"
        )

        // 7. Gemma 4 E4B — highest capability flagship multimodal open model
        list += CatalogModelSpec(
            id = "gemma-4-e4b-universal",
            name = "Gemma 4 E4B (Flagship)",
            family = ModelFamily.GEMMA,
            category = ModelCategory.PRO,
            parameterLabel = "4B Effective",
            quantizationLabel = "Mixed INT4/8 · Vision · Audio",
            description = "Highest-quality on-device Gemma 4 with vision & native multilingual audio for photos, voice notes, screenshots, and complex reasoning. Shines on 12 GB+ devices.",
            fileName = "gemma-4-E4B-it.litertlm",
            downloadUrl = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm",
            expectedSizeBytes = 3_486_040_064L,
            minRecommendedRamGb = 12,
            contextTokens = 32768,
            supportsVision = true,
            supportsAudio = true,
            badgeText = "12 GB+ · Vision · Audio"
        )

        if (!profile.isCompactRamDevice) {
            // Keep ultra-compact models available on 8-16 GB phones too (great for ultra-fast offline/battery mode)
            list += smolLm2360m
            list += lfm25Vl450m
            list += klm16Micro
        }

        return list
    }

    fun inferVisionSupport(fileName: String): Boolean {
        val lower = fileName.lowercase()
        return lower.contains("gemma-4") ||
            lower.contains("gemma4") ||
            lower.contains("gemma-3n") ||
            lower.contains("-vl-") ||
            lower.contains("vlm") ||
            lower.contains("vision") ||
            lower.contains("multimodal")
    }

    fun inferAudioSupport(fileName: String): Boolean {
        val lower = fileName.lowercase()
        return lower.contains("gemma-4") ||
            lower.contains("gemma4") ||
            lower.contains("gemma-3n") ||
            lower.contains("audio") ||
            lower.contains("multimodal")
    }
}
