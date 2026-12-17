package com.meshlit.core.inference.models

import kotlinx.serialization.Serializable

/**
 * Decides how many transformer layers to run on the GPU.
 *
 * On a phone the GPU shares system RAM with the CPU (a unified memory
 * architecture). That has two consequences the offload policy has to
 * respect:
 *
 *  1. Offloading a layer does not need extra memory — the weights are
 *     already resident. So there is no memory argument for splitting
 *     the model between CPU and GPU.
 *  2. Splitting it *does* cost bandwidth. Every layer boundary forces
 *     the activations across the CPU<->GPU bus. A model with a single
 *     boundary (all layers on the GPU) pays that cost once per token;
 *     a model with ten boundaries pays it ten times.
 *
 * So the policy is deliberately **all or nothing**: either every layer
 * that fits runs on the GPU, or none do. A partially offloaded model
 * is the worst of both worlds on a phone.
 *
 * Some GPUs are excluded outright. These are drivers and shader
 * compilers that misbehave with llama.cpp's Vulkan backend rather
 * than merely being slow, and a garbled token stream is far worse
 * than a slower but correct one.
 */
object GpuOffloadPolicy {

    /** Vendor identifiers that are known to be unstable or unsupported. */
    private val BLOCKED_GPU_PATTERNS = listOf(
        "powervr",
        "img ",
        "mali-t",          // Arm Mali-T (Midgard) — pre-Mali-G generations
        "mali-t6",
        "mali-t7",
        "mali-t8",
    )

    /**
     * Adreno generations below 640 predate a stable Vulkan path for
     * llama.cpp. The number is matched as a standalone token so
     * "Adreno (TM) 640" matches but "Adreno 642" also does not
     * accidentally match "64".
     */
    private val ADRENO_BLOCKED = Regex("""\badreno[^\d]{0,20}(\d{3,4})\b""", RegexOption.IGNORE_CASE)

    /**
     * Recommends the number of layers to offload.
     *
     * @param gpuName    Reported GPU name; blank or null means unknown.
     * @param vulkanSupported Whether a working Vulkan backend was probed.
     * @param apiLevel   Android API level of the device.
     * @param freeRamBytes Currently free RAM.
     * @param totalLayers Total transformer layers in the model.
     * @param forcedGpu  User explicitly forced GPU despite the blocklist.
     * @return The number of layers to offload. `0` means CPU-only.
     */
    fun recommendLayers(
        gpuName: String?,
        vulkanSupported: Boolean,
        apiLevel: Int,
        freeRamBytes: Long,
        totalLayers: Int,
        forcedGpu: Boolean = false,
    ): Int {
        if (totalLayers <= 0) return 0
        if (!vulkanSupported) return 0

        // Vulkan requires Android 12 (API 31) for a usable driver
        // surface on the devices this policy targets.
        if (apiLevel < MIN_VULKAN_API_LEVEL) return 0

        val name = gpuName.orEmpty()
        if (!forcedGpu && isBlockedGpu(name)) return 0

        // A phone needs headroom for the OS, the UI and the model
        // itself. Below roughly one gigabyte of free RAM the GPU
        // allocation would fail mid-load.
        if (freeRamBytes < MIN_FREE_RAM_BYTES) return 0

        // All-or-nothing: offload every layer, or none.
        return totalLayers
    }

    /**
     * Whether the GPU is excluded for stability reasons.
     *
     * @param forcedGpu When true the blocklist is ignored, but the
     *   caller is still responsible for the API-level gate.
     */
    fun isBlockedGpu(gpuName: String): Boolean {
        if (gpuName.isBlank()) return false
        val lower = gpuName.lowercase()
        if (BLOCKED_GPU_PATTERNS.any { lower.contains(it) }) return true

        val adreno = ADRENO_BLOCKED.find(lower)
        if (adreno != null) {
            val number = adreno.groupValues[1].toIntOrNull()
            if (number != null && number < MIN_ADRENO_GPU_ID) return true
        }
        return false
    }

    /** Human-readable reason a GPU was rejected, or null when it was not. */
    fun rejectionReason(gpuName: String?, apiLevel: Int, vulkanSupported: Boolean): String? {
        if (!vulkanSupported) return "No working Vulkan backend was detected on this device"
        if (apiLevel < MIN_VULKAN_API_LEVEL) {
            return "GPU acceleration needs Android 12 (API $MIN_VULKAN_API_LEVEL) or newer; this device reports API $apiLevel"
        }
        val name = gpuName.orEmpty()
        if (name.isNotBlank() && isBlockedGpu(name)) {
            return "The $name GPU is excluded from Vulkan offload because its driver is not reliable with llama.cpp"
        }
        return null
    }

    /** Minimum Android API level for a supported Vulkan path. */
    const val MIN_VULKAN_API_LEVEL = 31

    /** Adreno GPU id at or above this number is considered usable. */
    const val MIN_ADRENO_GPU_ID = 640

    /** Roughly one gigabyte of free RAM is required before offloading. */
    const val MIN_FREE_RAM_BYTES = 1024L * 1024 * 1024
}

/**
 * Chipset guidance that changes *which* model or quantisation to
 * recommend, or how the engine must be configured.
 */
@Serializable
enum class SocFamily {
    GOOGLE_TENSOR,
    QUALCOMM,
    MEDIATEK,
    EXYNOS,
    UNISOC,
    ROCKCHIP,
    HUAWEI,
    OTHER,
    UNKNOWN,
}

/**
 * A chipset-specific recommendation.
 *
 * @param warning  A message shown to the user when the combination is
 *   risky. Null when the combination is fine.
 * @param maxThreads Threads to cap the engine at, or null for no cap.
 * @param preferredQuantization Quantisation to prefer, or null.
 * @param avoidQuantization Quantisation to steer away from, or null.
 */
@Serializable
data class SocGuidance(
    val family: SocFamily,
    val warning: String? = null,
    val maxThreads: Int? = null,
    val preferredQuantization: String? = null,
    val avoidQuantization: String? = null,
)

/**
 * Maps a device to the guidance that applies to it.
 *
 * The rules here come from observed behaviour on real hardware, not
 * from documentation:
 *
 *  - **Google Tensor** has a known defect where Q4_K_M models produce
 *    empty or garbled output. It is not a general Tensor problem, so
 *    the warning is scoped to that quantisation only.
 *  - **Google Tensor with Gemma** additionally races the KV cache
 *    dequantisation when more than one thread runs, so the engine is
 *    capped at a single thread for that combination.
 */
object SocProfile {

    /**
     * Parses a chipset name into a family.
     *
     * @param hardware The `Hardware:` field from `/proc/cpuinfo`, or a
     *   marketing chipset name.
     * @param soc The `soc` field from the device runtime snapshot.
     */
    fun detectFamily(hardware: String?, soc: String? = null): SocFamily {
        val haystack = listOfNotNull(hardware, soc)
            .joinToString(" ")
            .lowercase()

        if (haystack.isBlank()) return SocFamily.UNKNOWN

        // Tensor is identified by the "gs" core names or an explicit
        // Tensor mention. Checked first because Tensor parts are also
        // manufactured by Samsung and it is the more specific rule.
        if (haystack.contains("tensor") ||
            Regex("""\bgs\d{3}\b""").containsMatchIn(haystack) ||
            haystack.contains("gs101") || haystack.contains("gs201")
        ) return SocFamily.GOOGLE_TENSOR

        if (haystack.contains("exynos")) return SocFamily.EXYNOS
        if (haystack.contains("unisoc") || haystack.contains("spreadtrum") ||
            Regex("""\bsc\d{4}\b""").containsMatchIn(haystack)
        ) return SocFamily.UNISOC
        if (haystack.contains("rockchip") || Regex("""\brk\d{4}\b""").containsMatchIn(haystack)) {
            return SocFamily.ROCKCHIP
        }
        if (haystack.contains("hisilicon") || haystack.contains("kirin") ||
            haystack.contains("huawei")
        ) return SocFamily.HUAWEI
        if (haystack.contains("mediatek") || haystack.contains("dimensity") ||
            haystack.contains("helio") || Regex("""\bmt[68]\d{3}\b""").containsMatchIn(haystack)
        ) return SocFamily.MEDIATEK
        if (haystack.contains("qcom") || haystack.contains("qualcomm") ||
            haystack.contains("snapdragon") || Regex("""\bsm\d{4}\b""").containsMatchIn(haystack)
        ) return SocFamily.QUALCOMM

        return SocFamily.OTHER
    }

    /**
     * The guidance that applies to a chipset for a given model.
     *
     * @param quantization The model's quantisation, e.g. `Q4_K_M`.
     * @param modelName The model name, used to detect Gemma.
     */
    fun guidance(
        family: SocFamily,
        quantization: String? = null,
        modelName: String? = null,
    ): SocGuidance {
        val quant = quantization?.uppercase()
        val isGemma = modelName?.contains("gemma", ignoreCase = true) == true

        return when (family) {
            SocFamily.GOOGLE_TENSOR -> {
                val tensorQ4 = quant == "Q4_K_M"
                SocGuidance(
                    family = family,
                    warning = when {
                        tensorQ4 ->
                            "Google Tensor chipsets have a known defect that makes Q4_K_M models produce empty or garbled output. Choose Q4_0, Q5_K_M or Q8_0 for this device."
                        isGemma ->
                            "Google Tensor chipsets have a known KV-cache dequantisation race with Gemma models. This model will run on a single thread for correctness."
                        else -> null
                    },
                    maxThreads = if (isGemma) 1 else null,
                    preferredQuantization = if (tensorQ4) "Q5_K_M" else null,
                    avoidQuantization = if (tensorQ4) "Q4_K_M" else null,
                )
            }
            else -> SocGuidance(family = family)
        }
    }

    /** The warning to show for a model, or null when there is none. */
    fun warningFor(
        family: SocFamily,
        quantization: String? = null,
        modelName: String? = null,
    ): String? = guidance(family, quantization, modelName).warning
}
