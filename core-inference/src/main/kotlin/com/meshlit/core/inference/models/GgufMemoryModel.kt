package com.meshlit.core.inference.models

/**
 * A memory estimate for loading a model at a given context length.
 *
 * The estimate is deliberately pessimistic. Under-estimating memory is
 * what causes the OS to kill the process mid-generation, which looks
 * to the user like a random crash. Over-estimating only makes the
 * recommendation conservative.
 */
data class ModelMemoryEstimate(
    /** Bytes the weights themselves occupy. */
    val weightBytes: Long,
    /** Bytes the KV cache occupies at the chosen context. */
    val kvBytes: Long,
    /** Bytes reserved for compute buffers, allocator overhead and the native runtime. */
    val overheadBytes: Long,
    /** The sum of the three. */
    val totalBytes: Long,
)

/**
 * Estimates how much memory a GGUF needs, and finds the largest
 * context length that still fits.
 *
 * The KV cache size is derived from the model's own header rather
 * than from a device table, so it is correct for any architecture the
 * reader understands instead of only the popular ones.
 *
 * The overhead term is a calibration rather than a derivation: it
 * accounts for the compute graph, the allocator's fragmentation and
 * the native runtime's own allocations, none of which are visible in
 * the GGUF header. It errs high for the same reason the total does.
 */
object GgufMemoryModel {

    private const val MB = 1024L * 1024
    private const val KB = 1024L

    /**
     * Calibrated overhead: a fixed base plus a fraction of the weight
     * file plus a small per-token term.
     *
     * A reference measurement on a Vulkan device: a 1.5B Q4_K_M model
     * at 4096 context grew the process by roughly 1813 MB, made up of
     * about 1066 MB of weights, 112 MB of KV cache and the remainder
     * in compute buffers and allocator overhead.
     */
    fun overheadBytes(fileBytes: Long, contextTokens: Int): Long {
        if (fileBytes <= 0L) return 0L
        return 400L * MB + (fileBytes * 0.2).toLong() + contextTokens.toLong() * 4L * KB
    }

    /**
     * Estimates the memory needed to load a model at [contextTokens].
     *
     * @param metadata The model's header facts. When the KV size cannot
     *   be derived the estimate falls back to a conservative
     *   per-token assumption.
     */
    fun estimate(
        metadata: GgufModelMetadata,
        fileBytes: Long,
        contextTokens: Int,
        keyCacheType: String = "f16",
    ): ModelMemoryEstimate {
        val context = contextTokens.coerceAtLeast(0)
        val kv = metadata.kvBytes(context, keyCacheType)
            ?: fallbackKvBytes(context)
        val overhead = overheadBytes(fileBytes, context)
        return ModelMemoryEstimate(
            weightBytes = fileBytes.coerceAtLeast(0L),
            kvBytes = kv,
            overheadBytes = overhead,
            totalBytes = fileBytes.coerceAtLeast(0L) + kv + overhead,
        )
    }

    /**
     * Fallback KV estimate for models whose header the reader could
     * not fully decode.
     *
     * A mid-sized transformer uses roughly 32 KiB of KV cache per
     * token per layer group at f16. The figure is high on purpose.
     */
    fun fallbackKvBytes(contextTokens: Int): Long =
        contextTokens.toLong().coerceAtLeast(0L) * 128L * KB

    /**
     * Finds the largest context length whose memory estimate still
     * fits in [availableBytes].
     *
     * The search is binary over 512-token aligned steps. Alignment
     * matters because a context length that is not a multiple of the
     * block size buys nothing while still costing a whole block of
     * KV cache.
     *
     * @param modelMaxContext The model's trained context, used as the
     *   upper bound. Null means "no known limit".
     * @return The recommended context, or null when even the smallest
     *   supported context does not fit.
     */
    fun maxContextFitting(
        metadata: GgufModelMetadata,
        fileBytes: Long,
        availableBytes: Long,
        keyCacheType: String = "f16",
        minContext: Int = MIN_CONTEXT,
        modelMaxContext: Int? = metadata.maxContext,
        step: Int = CONTEXT_STEP,
    ): Int? {
        if (availableBytes <= 0L) return null
        val upper = (modelMaxContext ?: MAX_CONTEXT).coerceIn(minContext, MAX_CONTEXT)

        // Confirm the smallest supported context fits at all.
        if (!fits(metadata, fileBytes, minContext, availableBytes, keyCacheType)) return null

        var low = minContext
        var high = upper
        var best = minContext
        while (low <= high) {
            val mid = ((low + high) / 2 / step) * step
            val candidate = mid.coerceAtLeast(minContext)
            if (fits(metadata, fileBytes, candidate, availableBytes, keyCacheType)) {
                best = candidate
                low = candidate + step
            } else {
                high = candidate - step
            }
        }
        return best
    }

    /** Whether the model fits at [contextTokens] within [availableBytes]. */
    fun fits(
        metadata: GgufModelMetadata,
        fileBytes: Long,
        contextTokens: Int,
        availableBytes: Long,
        keyCacheType: String = "f16",
    ): Boolean {
        val total = estimate(metadata, fileBytes, contextTokens, keyCacheType).totalBytes
        return total in 1..availableBytes
    }

    /**
     * The largest context that is both supported by the model and
     * affordable, plus the estimate at that context.
     */
    fun recommend(
        metadata: GgufModelMetadata,
        fileBytes: Long,
        availableBytes: Long,
        keyCacheType: String = "f16",
        preferredContext: Int = DEFAULT_CONTEXT,
        modelMaxContext: Int? = metadata.maxContext,
    ): Recommendation {
        val ceiling = (modelMaxContext ?: MAX_CONTEXT).coerceIn(MIN_CONTEXT, MAX_CONTEXT)
        val preferred = preferredContext.coerceIn(MIN_CONTEXT, ceiling)
        val affordable = maxContextFitting(
            metadata = metadata,
            fileBytes = fileBytes,
            availableBytes = availableBytes,
            keyCacheType = keyCacheType,
            modelMaxContext = ceiling,
        )
        val chosen = when {
            affordable == null -> null
            affordable >= preferred -> preferred
            else -> affordable
        }
        val estimateAt = chosen?.let {
            estimate(metadata, fileBytes, it, keyCacheType)
        }
        return Recommendation(
            contextSize = chosen,
            estimate = estimateAt,
            affordableContext = affordable,
            reason = when {
                affordable == null ->
                    "This model does not fit in the available memory even at the minimum context length"
                chosen == null ->
                    "This model does not fit in the available memory"
                chosen < preferred ->
                    "Context reduced from $preferred to $chosen tokens to fit in the available memory"
                else -> null
            },
        )
    }

    /** The outcome of a context recommendation. */
    data class Recommendation(
        /** The recommended context, or null when the model does not fit. */
        val contextSize: Int?,
        /** The estimate at [contextSize], or null when it does not fit. */
        val estimate: ModelMemoryEstimate?,
        /** The largest context that would fit, ignoring preference. */
        val affordableContext: Int?,
        /** Why the recommendation differs from the preferred value. */
        val reason: String?,
    )

    /** Smallest context the runtime will accept. */
    const val MIN_CONTEXT = 512

    /** Largest context the runtime will accept. */
    const val MAX_CONTEXT = 8192

    /** Context lengths are offered in steps of this size. */
    const val CONTEXT_STEP = 512

    /** The context the runtime uses when nothing else is specified. */
    const val DEFAULT_CONTEXT = 2048
}
