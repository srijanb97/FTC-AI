package com.localside.ai.engine

enum class BackendPreference(val label: String, val description: String) {
    AUTO(
        label = "Auto (Best Available)",
        description = "Tensor TPU/NPU for Tensor models on Pixel, GPU on compatible phones, CPU fallback everywhere"
    ),
    TENSOR_NPU(
        label = "Google Tensor NPU",
        description = "Prefer Pixel Tensor TPU/NPU for NPU-compiled models (falls back to GPU/CPU)"
    ),
    GPU(
        label = "GPU (OpenCL / Vulkan)",
        description = "Fast universal path on modern phones (falls back to CPU)"
    ),
    CPU(
        label = "CPU (XNNPACK)",
        description = "Maximum compatibility on all Play Store Android devices"
    )
}

enum class ActiveBackend(val badgeLabel: String) {
    TENSOR_NPU("Tensor NPU"),
    GPU("GPU"),
    CPU("CPU · XNNPACK")
}

enum class RepetitionGuard(val label: String, val penalty: Float?, val ngramSize: Int?) {
    OFF("Off", null, null),
    LIGHT("Light", 1.08f, null),
    STRICT("Strict", 1.15f, 4)
}

enum class SpeculativePreference(val label: String) {
    OFF("Off"),
    ADAPTIVE("Adaptive"),
    ON("On")
}

enum class PrecisionPreference(val label: String) {
    AUTO("Auto"),
    FP16("FP16"),
    FP32("FP32")
}

enum class SystemPersona(val label: String, val prompt: String) {
    BALANCED(
        label = "Balanced",
        prompt = "You are a concise, accurate, on-device assistant named Neo. Answer directly without starting your response with your name or role label. Format code clearly inside fenced markdown blocks with the language tag on its own line."
    ),
    CONCISE(
        label = "Concise",
        prompt = "Be direct and brief. Give the exact answer first with zero filler. Use short bullets or fenced code blocks."
    ),
    ENGINEER(
        label = "Coder",
        prompt = "You are a senior software engineer. Lead with clean, idiomatic, production-ready code in fenced blocks, handle edge cases, and keep explanations crisp."
    ),
    TUTOR(
        label = "Tutor",
        prompt = "Explain concepts step-by-step from first principles with clear examples and check for common pitfalls."
    ),
    CUSTOM(
        label = "Custom",
        prompt = ""
    )
}

data class SamplingParameters(
    val topK: Int = 40,
    val topP: Double = 0.95,
    val temperature: Double = 0.7
) {
    companion object {
        val CODING = SamplingParameters(topK = 20, topP = 0.85, temperature = 0.2)
        val PRECISE = SamplingParameters(topK = 20, topP = 0.9, temperature = 0.3)
        val BALANCED = SamplingParameters(topK = 40, topP = 0.95, temperature = 0.7)
        val CREATIVE = SamplingParameters(topK = 64, topP = 0.98, temperature = 0.95)
    }
}

data class GenerationTuning(
    val thinkingEnabled: Boolean = false,
    val thinkingBudget: Int = 512,
    val repetitionGuard: RepetitionGuard = RepetitionGuard.LIGHT,
    val maxOutputTokens: Int = 0 // 0 = Auto/Unlimited
)

data class EngineRuntimeTuning(
    val maxContextTokens: Int = 0, // 0 = Model default
    val speculative: SpeculativePreference = SpeculativePreference.ADAPTIVE,
    val precision: PrecisionPreference = PrecisionPreference.AUTO
)

data class InferenceMetrics(
    val timeToFirstTokenMs: Long = 0L,
    val totalDurationMs: Long = 0L,
    val estimatedTokens: Int = 0,
    val activeBackend: ActiveBackend = ActiveBackend.CPU,
    val modelName: String = ""
) {
    val tokensPerSecond: Double
        get() {
            val decodeMs = (totalDurationMs - timeToFirstTokenMs).coerceAtLeast(1L)
            return if (estimatedTokens > 0) {
                (estimatedTokens * 1000.0) / decodeMs.toDouble()
            } else {
                0.0
            }
        }
}

sealed interface StreamEvent {
    data class Token(
        val delta: String,
        val accumulated: String,
        val thought: String = ""
    ) : StreamEvent

    data class Completed(
        val fullText: String,
        val metrics: InferenceMetrics,
        val thought: String = ""
    ) : StreamEvent

    data class Error(val message: String) : StreamEvent
}

enum class LowRamModePreference(val label: String) {
    AUTO("Auto"),
    ON("On"),
    OFF("Off")
}

object BackendSelector {
    /**
     * Builds an ordered list of hardware backends to attempt for a given model and device.
     *
     * AOT-compiled Google Tensor NPU bundles (`*_Google_Tensor_G*.litertlm`) only contain NPU
     * dispatch signatures and cannot run on CPU/GPU, so they strictly target [ActiveBackend.TENSOR_NPU]
     * rather than falling back to GPU/CPU (which would fail with "Signature not found: decode").
     * On compact-RAM (<6.5 GB) phones or CPU-first micro models in AUTO mode, CPU (XNNPACK) runs
     * first to avoid OpenCL shader RAM spikes and SurfaceFlinger UI contention.
     */
    fun resolveBackendOrder(
        isTensorNpuModel: Boolean,
        hardwareProfile: DeviceHardwareProfile,
        preference: BackendPreference,
        preferCpuForLowRam: Boolean = false,
        modelPrefersCpu: Boolean = false
    ): List<ActiveBackend> {
        if (isTensorNpuModel) {
            return if (hardwareProfile.supportsTensorNpu) {
                listOf(ActiveBackend.TENSOR_NPU)
            } else {
                emptyList()
            }
        }
        return when (preference) {
            BackendPreference.CPU -> listOf(ActiveBackend.CPU)
            BackendPreference.GPU -> listOf(ActiveBackend.GPU, ActiveBackend.CPU)
            BackendPreference.TENSOR_NPU,
            BackendPreference.AUTO -> {
                if (preferCpuForLowRam || modelPrefersCpu) {
                    listOf(ActiveBackend.CPU)
                } else {
                    listOf(ActiveBackend.GPU, ActiveBackend.CPU)
                }
            }
        }
    }
}
