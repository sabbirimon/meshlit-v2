package com.meshlit.core.inference.models

import kotlinx.serialization.Serializable

/**
 * The layers a configuration value can come from.
 *
 * The order matters: the first layer that holds a value wins. This
 * mirrors LM Studio's resolution stack, trimmed to the layers that
 * make sense on a phone.
 *
 *  - [CONVERSATION_SPECIFIC] — set for one conversation only. The
 *    highest precedence, because it is the most deliberate.
 *  - [PRESET] — a named bundle of settings the user picked.
 *  - [LOAD_OVERRIDE] — set for one load, overriding everything else.
 *  - [USER_MODEL_DEFAULT] — the settings saved against one model.
 *    This is what a "remember settings for this model" toggle writes.
 *  - [MODEL_DEFAULT] — the settings the model itself declares.
 *  - [GLOBAL_DEFAULT] — the app-wide settings.
 *
 * A value that no layer supplies falls back to the schema's default.
 */
@Serializable
enum class ConfigLayer {
    CONVERSATION_SPECIFIC,
    PRESET,
    LOAD_OVERRIDE,
    USER_MODEL_DEFAULT,
    MODEL_DEFAULT,
    GLOBAL_DEFAULT,
    ;

    /** Lower numbers win. */
    val precedence: Int get() = ordinal
}

/**
 * A store of configuration values, split across [ConfigLayer]s.
 *
 * The store is deliberately simple: a map of layer to a map of key to
 * value, with resolution done on read. It has no notion of where the
 * values came from beyond the layer name, so it can be backed by
 * preferences, a file, or an LM Studio server without changing.
 */
@Serializable
data class LayeredConfig(
    val layers: Map<ConfigLayer, Map<ConfigKey, ConfigValue>> = emptyMap(),
) {

    /** The value a key resolves to, or null when no layer supplies one. */
    fun resolve(key: ConfigKey): ConfigValue? {
        for (layer in ConfigLayer.entries.sortedBy { it.precedence }) {
            layers[layer]?.get(key)?.let { return it }
        }
        return null
    }

    /** The value a key resolves to, falling back to the schema default. */
    fun resolveOrDefault(key: ConfigKey): ConfigValue =
        resolve(key) ?: LmStudioConfigSchema.defaultFor(key)

    /**
     * The layer a key's value came from, or null when no layer
     * supplies one.
     */
    fun sourceLayer(key: ConfigKey): ConfigLayer? {
        for (layer in ConfigLayer.entries.sortedBy { it.precedence }) {
            if (layers[layer]?.containsKey(key) == true) return layer
        }
        return null
    }

    /** The values a key holds in each layer, for diagnostics. */
    fun allValuesFor(key: ConfigKey): Map<ConfigLayer, ConfigValue> =
        ConfigLayer.entries
            .mapNotNull { layer -> layers[layer]?.get(key)?.let { layer to it } }
            .toMap()

    /**
     * Returns a copy with a value set in one layer.
     *
     * @param modelId When set, the value is stored against that model
     *   rather than globally. Per-model values live in
     *   [ConfigLayer.USER_MODEL_DEFAULT].
     */
    fun with(
        key: ConfigKey,
        value: ConfigValue,
        layer: ConfigLayer = ConfigLayer.GLOBAL_DEFAULT,
        modelId: String? = null,
    ): LayeredConfig {
        val targetLayer = if (modelId != null && layer == ConfigLayer.USER_MODEL_DEFAULT) {
            ConfigLayer.USER_MODEL_DEFAULT
        } else {
            layer
        }
        val existing = layers[targetLayer].orEmpty()
        return copy(layers = layers + (targetLayer to (existing + (key to value))))
    }

    /** Returns a copy with a value removed from one layer. */
    fun without(
        key: ConfigKey,
        layer: ConfigLayer = ConfigLayer.GLOBAL_DEFAULT,
    ): LayeredConfig {
        val existing = layers[layer].orEmpty() - key
        return if (existing.isEmpty()) {
            copy(layers = layers - layer)
        } else {
            copy(layers = layers + (layer to existing))
        }
    }

    /** Returns a copy with every value in one layer removed. */
    fun clearLayer(layer: ConfigLayer): LayeredConfig =
        if (layers.containsKey(layer)) copy(layers = layers - layer) else this

    /** Whether any layer holds a value for the key. */
    fun contains(key: ConfigKey): Boolean = resolve(key) != null

    companion object {
        /** An empty store. Every value resolves to its schema default. */
        val EMPTY = LayeredConfig()

        /**
         * Builds a store from a flat map of dotted keys, which is the
         * shape LM Studio's REST API uses.
         *
         * Unknown keys are ignored rather than rejected, so a config
         * exported from a newer LM Studio still loads.
         */
        fun fromDottedMap(
            values: Map<String, ConfigValue>,
            layer: ConfigLayer = ConfigLayer.GLOBAL_DEFAULT,
        ): LayeredConfig {
            val parsed = values.mapNotNull { (dotted, value) ->
                val key = ConfigKey.fromDottedKey(dotted) ?: return@mapNotNull null
                key to value
            }.toMap()
            if (parsed.isEmpty()) return EMPTY
            return LayeredConfig(mapOf(layer to parsed))
        }

        /** Converts a store back to the flat dotted-key shape. */
        fun toDottedMap(
            config: LayeredConfig,
            layer: ConfigLayer = ConfigLayer.GLOBAL_DEFAULT,
        ): Map<String, ConfigValue> =
            config.layers[layer].orEmpty().mapKeys { (key, _) -> key.dottedKey }
    }
}

/**
 * Applies a configuration to a model load.
 *
 * This is where the config layer stops being data and starts being
 * behaviour: the resolved values become the load parameters and the
 * sampling parameters the engine actually uses.
 */
object ConfigApplier {

    /** The load parameters produced by a configuration. */
    data class LoadPlan(
        val contextSize: Int,
        val gpuLayers: Int,
        val cpuThreads: Int,
        val flashAttention: Boolean,
        val keepModelInMemory: Boolean,
        val useMmap: Boolean,
        val offloadKvCacheToGpu: Boolean,
        val keyCacheType: String,
        val valueCacheType: String,
        val seed: Int,
        val autoFit: Boolean,
        val parallelSessions: Int,
    )

    /** The sampling parameters produced by a configuration. */
    data class PredictionPlan(
        val temperature: Double,
        val topP: Double,
        val topK: Int,
        val minP: Double,
        val repeatPenalty: Double,
        val maxTokens: Int,
        val stopSequences: List<String>,
        val systemPrompt: String,
        val presencePenalty: Double,
        val frequencyPenalty: Double,
        val contextOverflowPolicy: String,
        val reasoningEnabled: Boolean,
        val reasoningBudgetTokens: Int,
    )

    /**
     * Builds the load plan.
     *
     * @param config The resolved configuration.
     * @param totalLayers The model's layer count, used to turn the GPU
     *   offload ratio into a layer count.
     * @param gpuSupported Whether a working GPU backend was probed.
     * @param recommendedThreads The thread count the device profile
     *   suggests, used when the configuration does not set one.
     */
    fun loadPlan(
        config: LayeredConfig,
        totalLayers: Int,
        gpuSupported: Boolean,
        recommendedThreads: Int,
    ): LoadPlan {
        val context = config.resolveOrDefault(ConfigKey.CONTEXT_LENGTH).asNumberOrNull()?.toInt()
            ?: GgufMemoryModel.DEFAULT_CONTEXT
        val offloadRatio = config.resolveOrDefault(ConfigKey.GPU_OFFLOAD_RATIO).asTextOrNull() ?: "max"
        val gpuLayers = when {
            !gpuSupported -> 0
            offloadRatio == "off" -> 0
            offloadRatio == "max" -> totalLayers.coerceAtLeast(0)
            else -> (totalLayers * offloadRatio.toDouble()).toInt().coerceIn(0, totalLayers)
        }
        val configuredThreads = config.resolveOrDefault(ConfigKey.CPU_THREAD_POOL_SIZE).asNumberOrNull()?.toInt()
        return LoadPlan(
            contextSize = context.coerceIn(GgufMemoryModel.MIN_CONTEXT, GgufMemoryModel.MAX_CONTEXT),
            gpuLayers = gpuLayers,
            cpuThreads = (configuredThreads ?: recommendedThreads).coerceIn(1, 8),
            flashAttention = config.resolveOrDefault(ConfigKey.FLASH_ATTENTION).asBoolOrNull() ?: false,
            keepModelInMemory = config.resolveOrDefault(ConfigKey.KEEP_MODEL_IN_MEMORY).asBoolOrNull() ?: true,
            useMmap = config.resolveOrDefault(ConfigKey.TRY_MMAP).asBoolOrNull() ?: true,
            offloadKvCacheToGpu = config.resolveOrDefault(ConfigKey.OFFLOAD_KV_CACHE_TO_GPU).asBoolOrNull() ?: true,
            keyCacheType = config.resolveOrDefault(ConfigKey.K_CACHE_QUANTIZATION_TYPE).asTextOrNull() ?: "f16",
            valueCacheType = config.resolveOrDefault(ConfigKey.V_CACHE_QUANTIZATION_TYPE).asTextOrNull() ?: "f16",
            seed = config.resolveOrDefault(ConfigKey.SEED).asNumberOrNull()?.toInt() ?: -1,
            autoFit = config.resolveOrDefault(ConfigKey.AUTO_FIT).asBoolOrNull() ?: true,
            parallelSessions = config.resolveOrDefault(ConfigKey.NUM_PARALLEL_SESSIONS).asNumberOrNull()?.toInt() ?: 1,
        )
    }

    /** Builds the sampling plan. */
    fun predictionPlan(config: LayeredConfig): PredictionPlan {
        val stops = config.resolveOrDefault(ConfigKey.STOP_STRINGS).asListOrNull().orEmpty()
            .filter { it.isNotBlank() }
        return PredictionPlan(
            temperature = config.resolveOrDefault(ConfigKey.TEMPERATURE).asNumberOrNull() ?: 0.8,
            topP = config.resolveOrDefault(ConfigKey.TOP_P_SAMPLING).asNumberOrNull() ?: 0.95,
            topK = config.resolveOrDefault(ConfigKey.TOP_K_SAMPLING).asNumberOrNull()?.toInt() ?: 40,
            minP = config.resolveOrDefault(ConfigKey.MIN_P_SAMPLING).asNumberOrNull() ?: 0.05,
            repeatPenalty = config.resolveOrDefault(ConfigKey.REPEAT_PENALTY).asNumberOrNull() ?: 1.1,
            maxTokens = config.resolveOrDefault(ConfigKey.MAX_TOKENS).asNumberOrNull()?.toInt() ?: 1000,
            stopSequences = stops,
            systemPrompt = config.resolveOrDefault(ConfigKey.SYSTEM_PROMPT).asTextOrNull().orEmpty(),
            presencePenalty = config.resolveOrDefault(ConfigKey.PRESENCE_PENALTY).asNumberOrNull() ?: 0.0,
            frequencyPenalty = config.resolveOrDefault(ConfigKey.FREQUENCY_PENALTY).asNumberOrNull() ?: 0.0,
            contextOverflowPolicy = config.resolveOrDefault(ConfigKey.CONTEXT_OVERFLOW_POLICY).asTextOrNull()
                ?: "truncateMiddle",
            reasoningEnabled = config.resolveOrDefault(ConfigKey.REASONING_ENABLED).asBoolOrNull() ?: true,
            reasoningBudgetTokens = config.resolveOrDefault(ConfigKey.REASONING_BUDGET_TOKENS).asNumberOrNull()?.toInt() ?: 1024,
        )
    }
}
