package com.localside.ai.engine

import android.app.ActivityManager
import android.content.Context
import android.os.Build

enum class TensorGeneration(val displayLabel: String) {
    TENSOR_G6("Google Tensor G6 (Pixel 11)"),
    TENSOR_G5("Google Tensor G5 (Pixel 10)"),
    TENSOR_LEGACY("Google Tensor"),
    NONE("Standard Android SoC")
}

enum class RamTier(val label: String) {
    HIGH_12GB_PLUS("12 GB+ RAM"),
    MEDIUM_8GB("8 GB RAM"),
    COMPACT("≤ 6 GB RAM")
}

data class DeviceHardwareProfile(
    val manufacturer: String,
    val model: String,
    val device: String,
    val socManufacturer: String,
    val socModel: String,
    val totalRamGb: Double,
    val tensorGeneration: TensorGeneration,
    val ramTier: RamTier,
    val supportsTensorNpu: Boolean
) {
    val isCompactRamDevice: Boolean
        get() = ramTier == RamTier.COMPACT

    val shortHardwareSummary: String
        get() = buildString {
            if (supportsTensorNpu) {
                append(tensorGeneration.displayLabel)
            } else {
                val chip = socModel.ifBlank { "$manufacturer $model" }
                append(chip)
            }
            append(" · ")
            append(String.format("%.1f GB RAM", totalRamGb))
        }

    companion object {
        fun detect(context: Context): DeviceHardwareProfile {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(memInfo)
            val totalRamGb = memInfo.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)

            val socManufacturer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Build.SOC_MANUFACTURER.orEmpty()
            } else {
                ""
            }
            val socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Build.SOC_MODEL.orEmpty()
            } else {
                Build.HARDWARE.orEmpty()
            }

            return classify(
                manufacturer = Build.MANUFACTURER.orEmpty(),
                model = Build.MODEL.orEmpty(),
                device = Build.DEVICE.orEmpty(),
                hardware = Build.HARDWARE.orEmpty(),
                socManufacturer = socManufacturer,
                socModel = socModel,
                totalRamGb = totalRamGb
            )
        }

        fun sampleLiveMemory(context: Context): MemorySnapshot {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(memInfo)
            val totalGb = (memInfo.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)).coerceAtLeast(2.0)
            val availGb = (memInfo.availMem.toDouble() / (1024.0 * 1024.0 * 1024.0)).coerceAtLeast(0.5)
            return MemorySnapshot(
                totalRamGb = totalGb,
                availableRamGb = availGb,
                isLowMemory = memInfo.lowMemory
            )
        }

        internal fun classify(
            manufacturer: String,
            model: String,
            device: String,
            hardware: String,
            socManufacturer: String,
            socModel: String,
            totalRamGb: Double
        ): DeviceHardwareProfile {
            val socLower = "$socManufacturer $socModel $hardware".lowercase()
            val deviceLower = device.trim().lowercase()
            val modelLower = model.trim().lowercase()
            val combined = "$manufacturer $model $device $hardware $socManufacturer $socModel".lowercase()

            val isLegacyTensorSoc = socLower.contains("tensor g4") ||
                socLower.contains("tensor g3") ||
                socLower.contains("tensor g2") ||
                socLower.contains("zuma") ||
                socLower.contains("cloudripper") ||
                socLower.contains("gs101") ||
                socLower.contains("gs201") ||
                socLower.contains("gs301") ||
                deviceLower in setOf("stallion", "tegu", "tokay", "caiman", "komodo", "comet") ||
                modelLower.contains("pixel 10a")

            val tensorGen = when {
                // 1. Authoritative SoC / codename check for legacy Tensor (including Pixel 10a on Tensor G4)
                isLegacyTensorSoc -> TensorGeneration.TENSOR_LEGACY

                // 2. Tensor G6 (Pixel 11 / 11 Pro / 11 Pro XL / 11 Pro Fold)
                socLower.contains("tensor g6") ||
                    socLower.contains("gs601") ||
                    socLower.contains("malibu") ||
                    deviceLower in setOf("cubs", "grizzly", "kodiak", "yogi", "malibu") ||
                    (modelLower.contains("pixel 11") && !modelLower.contains("pixel 11a")) ->
                    TensorGeneration.TENSOR_G6

                // 3. Tensor G5 (Pixel 10 / 10 Pro / 10 Pro XL / 10 Pro Fold — excluding Pixel 10a)
                socLower.contains("tensor g5") ||
                    socLower.contains("laguna") ||
                    deviceLower in setOf("frankel", "blazer", "mustang", "rango", "laguna") ||
                    (modelLower.contains("pixel 10") && !modelLower.contains("pixel 10a")) ->
                    TensorGeneration.TENSOR_G5

                // 4. Older Google Tensor / Pixel devices (GPU/CPU universal models)
                combined.contains("tensor") ||
                    (manufacturer.equals("Google", ignoreCase = true) && combined.contains("pixel")) ->
                    TensorGeneration.TENSOR_LEGACY

                else -> TensorGeneration.NONE
            }

            val ramTier = when {
                totalRamGb >= 10.5 -> RamTier.HIGH_12GB_PLUS
                totalRamGb >= 7.0 -> RamTier.MEDIUM_8GB
                else -> RamTier.COMPACT
            }

            val supportsTensorNpu =
                tensorGen == TensorGeneration.TENSOR_G6 || tensorGen == TensorGeneration.TENSOR_G5

            return DeviceHardwareProfile(
                manufacturer = manufacturer,
                model = model,
                device = device,
                socManufacturer = socManufacturer,
                socModel = socModel,
                totalRamGb = totalRamGb,
                tensorGeneration = tensorGen,
                ramTier = ramTier,
                supportsTensorNpu = supportsTensorNpu
            )
        }
    }
}
