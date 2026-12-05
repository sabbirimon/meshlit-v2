package com.meshlit.core.inference.models

import kotlinx.serialization.Serializable

/**
 * The configuration keys Meshlit understands, mirroring LM Studio's
 * dotted-key KV schema.
 *
 * LM Studio organises its configuration as a flat store of dotted
 * keys rather than nested objects. That shape is worth copying for
 * three reasons:
 *
 *  - A single store can hold settings for several engines (llama.cpp,
 *    MLX, vLLM) without the shape changing per engine.
 *  - "Which layer does this value come from" becomes a property of
 *    the key rather than of the object holding it, so the resolution
 *    order can be expressed once.
 *  - Per-model defaults can be stored under a key namespace without
 *    duplicating the global schema.
 *
 * The names below are LM Studio's names so that a config exported
 * from LM Studio is recognisable, but the semantics are Meshlit's
 * own: a key that Meshlit cannot honour is reported as unsupported
 * rather than silently ignored.
 */
@Serializable
enum class ConfigKey(val dottedKey: String) {
    // ---- Load-time (llm.load.*) ----
    CONTEXT_LENGTH("llm.load.contextLength"),
    AUTO_FIT("llm.load.autoFit"),
    AUTO_FIT_MIN_CONTEXT_LENGTH("llm.load.autoFitMinContextLength"),
    SEED("llm.load.seed"),
    PROMPT_TEMPLATE("llm.load.promptTemplate"),
    OFFLOAD_KV_CACHE_TO_GPU("llm.load.offloadKVCacheToGpu"),
    LAZY_MODE("llm.load.lazyMode"),
    NUM_PARALLEL_SESSIONS("llm.load.numParallelSessions"),
    NUM_EXPERTS("llm.load.numExperts"),

    // ---- llama.cpp engine (llm.load.llama.*) ----
    GPU_OFFLOAD_RATIO("llm.load.llama.acceleration.offloadRatio"),
    CPU_THREAD_POOL_SIZE("llm.load.llama.cpuThreadPoolSize"),
    EVAL_BATCH_SIZE("llm.load.llama.evalBatchSize"),
    PHYSICAL_BATCH_SIZE("llm.load.llama.physicalBatchSize"),
    FLASH_ATTENTION("llm.load.llama.flashAttention"),
    KEEP_MODEL_IN_MEMORY("llm.load.llama.keepModelInMemory"),
    TRY_MMAP("llm.load.llama.tryMmap"),
    TRY_DIRECT_IO("llm.load.llama.tryDirectIO"),
    USE_FP16_FOR_KV_CACHE("llm.load.llama.useFp16ForKVCache"),
    K_CACHE_QUANTIZATION_TYPE("llm.load.llama.kCacheQuantizationType"),
    V_CACHE_QUANTIZATION_TYPE("llm.load.llama.vCacheQuantizationType"),
    ROPE_FREQUENCY_BASE("llm.load.llama.ropeFrequencyBase"),
    ROPE_FREQUENCY_SCALE("llm.load.llama.ropeFrequencyScale"),

    // ---- Prediction-time (llm.prediction.*) ----
    MAX_TOKENS("llm.prediction.maxTokens"),
    TEMPERATURE("llm.prediction.temperature"),
    TOP_P_SAMPLING("llm.prediction.topPSampling"),
    TOP_K_SAMPLING("llm.prediction.topKSampling"),
    MIN_P_SAMPLING("llm.prediction.minPSampling"),
    REPEAT_PENALTY("llm.prediction.repeatPenalty"),
    STOP_STRINGS("llm.prediction.stopStrings"),
    SYSTEM_PROMPT("llm.prediction.systemPrompt"),
    PRESENCE_PENALTY("llm.prediction.presencePenalty"),
    FREQUENCY_PENALTY("llm.prediction.frequencyPenalty"),
    CONTEXT_OVERFLOW_POLICY("llm.prediction.contextOverflowPolicy"),
    REASONING_ENABLED("llm.prediction.reasoning.enableThinking"),
    REASONING_BUDGET_TOKENS("llm.prediction.reasoning.budgetTokens"),

    // ---- Server ----
    SERVER_PORT("server.port"),
    SERVER_BIND_ADDRESS("server.bindAddress"),
    SERVER_REQUIRE_AUTH("server.requireAuth"),
    SERVER_CORS("server.cors"),
    SERVER_JIT_LOADING("server.jitLoading"),
    SERVER_AUTO_UNLOAD("server.autoUnload"),

    // ---- Meshlit extensions -----------------------------------------
    //
    // LM Studio has no equivalent because it runs one engine per
    // process. Meshlit routes a conversation between the local
    // runtime, a cluster of peers and a cloud provider, so the
    // choice is a first-class setting rather than a per-model one.

    /** The backend a conversation is routed to. */
    BACKEND("meshlit.backend"),

    ;

    companion object {
        private val byKey = entries.associateBy { it.dottedKey }

        /** Looks up a key by its dotted name, or null when unknown. */
        fun fromDottedKey(key: String): ConfigKey? = byKey[key]
    }
}

/**
 * The control a setting is edited with.
 *
 * Having the control type in the schema (rather than in each screen)
 * is what lets one renderer draw the whole settings surface, and what
 * lets the chat surface expose the same settings as commands.
 */
@Serializable
enum class ConfigControl {
    /** A boolean toggle. */
    TOGGLE,

    /** A whole number with optional bounds. */
    NUMBER,

    /** A bounded number rendered as a slider. */
    SLIDER,

    /** A decimal number. */
    DECIMAL,

    /** One value chosen from a fixed set. */
    SELECT,

    /** A free-text value. */
    TEXT,

    /** A multi-line free-text value. */
    PARAGRAPH,

    /** A list of strings. */
    STRING_LIST,
}

/**
 * The definition of one setting: its type, its bounds and its
 * meaning.
 *
 * @param key The dotted key this setting is stored under.
 * @param control How the setting is edited.
 * @param label A short human-readable name.
 * @param description A longer explanation shown under the control.
 * @param defaultValue The value used when no layer supplies one.
 * @param min The smallest accepted value, for numeric settings.
 * @param max The largest accepted value, for numeric settings.
 * @param step The increment for sliders.
 * @param options The accepted values, for select settings.
 * @param unit A unit suffix shown next to the value.
 * @param experimental Whether the setting is hidden behind a toggle.
 * @param modelCentric Whether the setting only makes sense for a
 *   specific model and must not appear in global-only surfaces.
 * @param machineDependent Whether the setting is specific to the
 *   current device and should not be shared between devices.
 * @param advanced Whether the setting belongs under "advanced".
 */
@Serializable
data class ConfigField(
    val key: ConfigKey,
    val control: ConfigControl,
    val label: String,
    val description: String,
    val defaultValue: ConfigValue,
    val min: Double? = null,
    val max: Double? = null,
    val step: Double? = null,
    val options: List<String> = emptyList(),
    val unit: String? = null,
    val experimental: Boolean = false,
    val modelCentric: Boolean = false,
    val machineDependent: Boolean = false,
    val advanced: Boolean = false,
) {
    /** Whether a value is within this field's accepted range. */
    fun accepts(value: ConfigValue): Boolean {
        when (control) {
            ConfigControl.SELECT -> return value !is ConfigValue.Text || value.value in options
            ConfigControl.TOGGLE -> return value is ConfigValue.Bool
            ConfigControl.TEXT, ConfigControl.PARAGRAPH -> return value is ConfigValue.Text
            ConfigControl.STRING_LIST -> return value is ConfigValue.TextList
            ConfigControl.NUMBER, ConfigControl.SLIDER, ConfigControl.DECIMAL -> {
                val numeric = value.asNumberOrNull() ?: return false
                if (min != null && numeric < min) return false
                if (max != null && numeric > max) return false
                return true
            }
        }
        return false
    }
}

/**
 * A configuration value.
 *
 * LM Studio's schema uses a tagged union for values; this mirrors it
 * so a value read from an LM Studio server has the same shape as one
 * stored locally.
 */
@Serializable
sealed class ConfigValue {
    @Serializable
    data class Bool(val value: Boolean) : ConfigValue()

    @Serializable
    data class Num(val value: Double) : ConfigValue()

    @Serializable
    data class Text(val value: String) : ConfigValue()

    @Serializable
    data class TextList(val value: List<String>) : ConfigValue()

    /** The numeric value, or null when this is not numeric. */
    fun asNumberOrNull(): Double? = when (this) {
        is Num -> value
        is Bool -> if (value) 1.0 else 0.0
        else -> null
    }

    /** The text value, or null when this is not text. */
    fun asTextOrNull(): String? = when (this) {
        is Text -> value
        is Bool -> value.toString()
        is Num -> value.toString()
        is TextList -> value.joinToString(",")
    }

    /** The boolean value, or null when this is not a boolean. */
    fun asBoolOrNull(): Boolean? = when (this) {
        is Bool -> value
        is Num -> value != 0.0
        else -> null
    }

    /** The list value, or null when this is not a list. */
    fun asListOrNull(): List<String>? = when (this) {
        is TextList -> value
        is Text -> listOf(value)
        else -> null
    }

    companion object {
        /** Wraps a boolean. */
        fun of(value: Boolean): ConfigValue = Bool(value)

        /** Wraps a number. */
        fun of(value: Int): ConfigValue = Num(value.toDouble())

        /** Wraps a number. */
        fun of(value: Double): ConfigValue = Num(value)

        /** Wraps text. */
        fun of(value: String): ConfigValue = Text(value)

        /** Wraps a list of strings. */
        fun of(value: List<String>): ConfigValue = TextList(value)
    }
}

/**
 * The schema: every setting Meshlit supports, with its bounds and
 * meaning.
 *
 * The set is deliberately smaller than LM Studio's. A field is only
 * present when Meshlit can actually honour it — a setting that is
 * displayed but ignored would violate the project's rule that
 * unsupported capabilities must report themselves as unavailable.
 */
object LmStudioConfigSchema {

    /** How the context overflow is handled when the context fills. */
    val CONTEXT_OVERFLOW_POLICIES = listOf("stopAtLimit", "truncateMiddle", "rollingWindow")

    /** How the KV cache can be quantised. */
    val CACHE_QUANTIZATION_TYPES = listOf("f32", "f16", "q8_0", "q4_0", "q4_1", "iq4_nl", "q5_0", "q5_1")

    /** How much of the model runs on the GPU. */
    val GPU_OFFLOAD_RATIOS = listOf("off", "max")

    /** Whether tensors are loaded on demand. */
    val LAZY_MODES = listOf("auto", "on", "off")

    /** Every field, in the order they should be presented. */
    val fields: List<ConfigField> = listOf(
        // ---- Load ----
        ConfigField(
            key = ConfigKey.CONTEXT_LENGTH,
            control = ConfigControl.SLIDER,
            label = "Context length",
            description = "How many tokens the model keeps in context. Longer context uses more memory.",
            defaultValue = ConfigValue.of(2048),
            min = 512.0,
            max = 8192.0,
            step = 512.0,
            unit = "tokens",
            machineDependent = true,
        ),
        ConfigField(
            key = ConfigKey.AUTO_FIT,
            control = ConfigControl.TOGGLE,
            label = "Auto-fit",
            description = "Choose the context length and GPU placement that fit this device.",
            defaultValue = ConfigValue.of(true),
            machineDependent = true,
        ),
        ConfigField(
            key = ConfigKey.GPU_OFFLOAD_RATIO,
            control = ConfigControl.SELECT,
            label = "GPU offload",
            description = "How many layers run on the GPU. On a phone this is all or nothing: " +
                "splitting the model across the CPU and GPU bus costs more than it saves.",
            defaultValue = ConfigValue.of("max"),
            options = GPU_OFFLOAD_RATIOS,
            advanced = true,
            machineDependent = true,
        ),
        ConfigField(
            key = ConfigKey.CPU_THREAD_POOL_SIZE,
            control = ConfigControl.NUMBER,
            label = "CPU threads",
            description = "How many threads the engine uses. More threads than the phone has " +
                "fast cores makes generation slower, not faster.",
            defaultValue = ConfigValue.of(4),
            min = 1.0,
            max = 8.0,
            machineDependent = true,
        ),
        ConfigField(
            key = ConfigKey.EVAL_BATCH_SIZE,
            control = ConfigControl.NUMBER,
            label = "Evaluation batch size",
            description = "How many tokens are evaluated in one pass.",
            defaultValue = ConfigValue.of(2048),
            min = 1.0,
            max = 8192.0,
            advanced = true,
            machineDependent = true,
        ),
        ConfigField(
            key = ConfigKey.PHYSICAL_BATCH_SIZE,
            control = ConfigControl.NUMBER,
            label = "Physical batch size",
            description = "How many tokens are processed together in the compute backend.",
            defaultValue = ConfigValue.of(512),
            min = 1.0,
            max = 8192.0,
            advanced = true,
            experimental = true,
            machineDependent = true,
        ),
        ConfigField(
            key = ConfigKey.FLASH_ATTENTION,
            control = ConfigControl.TOGGLE,
            label = "Flash attention",
            description = "Use the faster attention kernel where the device supports it.",
            defaultValue = ConfigValue.of(false),
            experimental = true,
            advanced = true,
            machineDependent = true,
        ),
        ConfigField(
            key = ConfigKey.KEEP_MODEL_IN_MEMORY,
            control = ConfigControl.TOGGLE,
            label = "Keep model in memory",
            description = "Keep the model loaded instead of releasing it when it is idle.",
            defaultValue = ConfigValue.of(true),
            advanced = true,
            machineDependent = true,
        ),
        ConfigField(
            key = ConfigKey.TRY_MMAP,
            control = ConfigControl.TOGGLE,
            label = "Use memory mapping",
            description = "Map the model file instead of reading it into memory.",
            defaultValue = ConfigValue.of(true),
            advanced = true,
            machineDependent = true,
        ),
        ConfigField(
            key = ConfigKey.TRY_DIRECT_IO,
            control = ConfigControl.TOGGLE,
            label = "Use direct I/O",
            description = "Read the model file with direct I/O where the device supports it.",
            defaultValue = ConfigValue.of(false),
            advanced = true,
            experimental = true,
            machineDependent = true,
        ),
        ConfigField(
            key = ConfigKey.OFFLOAD_KV_CACHE_TO_GPU,
            control = ConfigControl.TOGGLE,
            label = "Offload KV cache to GPU",
            description = "Keep the KV cache in GPU memory.",
            defaultValue = ConfigValue.of(true),
            advanced = true,
            machineDependent = true,
        ),
        ConfigField(
            key = ConfigKey.USE_FP16_FOR_KV_CACHE,
            control = ConfigControl.TOGGLE,
            label = "Use FP16 for KV cache",
            description = "Store the KV cache at half precision.",
            defaultValue = ConfigValue.of(true),
            advanced = true,
            machineDependent = true,
        ),
        ConfigField(
            key = ConfigKey.K_CACHE_QUANTIZATION_TYPE,
            control = ConfigControl.SELECT,
            label = "K cache quantisation",
            description = "How the key half of the KV cache is stored.",
            defaultValue = ConfigValue.of("f16"),
            options = CACHE_QUANTIZATION_TYPES,
            advanced = true,
            experimental = true,
            machineDependent = true,
        ),
        ConfigField(
            key = ConfigKey.V_CACHE_QUANTIZATION_TYPE,
            control = ConfigControl.SELECT,
            label = "V cache quantisation",
            description = "How the value half of the KV cache is stored.",
            defaultValue = ConfigValue.of("f16"),
            options = CACHE_QUANTIZATION_TYPES,
            advanced = true,
            experimental = true,
            machineDependent = true,
        ),
        ConfigField(
            key = ConfigKey.LAZY_MODE,
            control = ConfigControl.SELECT,
            label = "On-demand tensor loading",
            description = "Load tensors only when they are needed.",
            defaultValue = ConfigValue.of("auto"),
            options = LAZY_MODES,
            advanced = true,
            experimental = true,
            machineDependent = true,
        ),
        ConfigField(
            key = ConfigKey.NUM_PARALLEL_SESSIONS,
            control = ConfigControl.NUMBER,
            label = "Concurrent predictions",
            description = "How many requests may be generated at the same time.",
            defaultValue = ConfigValue.of(1),
            min = 1.0,
            max = 16.0,
            advanced = true,
            machineDependent = true,
        ),
        ConfigField(
            key = ConfigKey.SEED,
            control = ConfigControl.NUMBER,
            label = "Random seed",
            description = "Fix the seed so the same prompt gives the same answer. Leave at -1 for a random seed.",
            defaultValue = ConfigValue.of(-1),
            min = -1.0,
            max = 2147483647.0,
            advanced = true,
            machineDependent = true,
        ),
        ConfigField(
            key = ConfigKey.PROMPT_TEMPLATE,
            control = ConfigControl.TEXT,
            label = "Prompt template",
            description = "Override the chat template embedded in the model file.",
            defaultValue = ConfigValue.of(""),
            advanced = true,
            modelCentric = true,
        ),

        // ---- Prediction ----
        ConfigField(
            key = ConfigKey.TEMPERATURE,
            control = ConfigControl.SLIDER,
            label = "Temperature",
            description = "How random the answer is. Low values are more repeatable; high values are less predictable.",
            defaultValue = ConfigValue.of(0.8),
            min = 0.0,
            max = 2.0,
            step = 0.05,
            modelCentric = true,
        ),
        ConfigField(
            key = ConfigKey.TOP_P_SAMPLING,
            control = ConfigControl.SLIDER,
            label = "Top P",
            description = "Nucleus sampling: consider only the most likely tokens within this share of the probability.",
            defaultValue = ConfigValue.of(0.95),
            min = 0.0,
            max = 1.0,
            step = 0.05,
            advanced = true,
            modelCentric = true,
        ),
        ConfigField(
            key = ConfigKey.TOP_K_SAMPLING,
            control = ConfigControl.NUMBER,
            label = "Top K",
            description = "Consider only the K most likely tokens.",
            defaultValue = ConfigValue.of(40),
            min = 0.0,
            max = 200.0,
            advanced = true,
            modelCentric = true,
        ),
        ConfigField(
            key = ConfigKey.MIN_P_SAMPLING,
            control = ConfigControl.SLIDER,
            label = "Min P",
            description = "Keep tokens whose probability is at least this share of the most likely token's.",
            defaultValue = ConfigValue.of(0.05),
            min = 0.0,
            max = 1.0,
            step = 0.01,
            advanced = true,
            modelCentric = true,
        ),
        ConfigField(
            key = ConfigKey.REPEAT_PENALTY,
            control = ConfigControl.SLIDER,
            label = "Repeat penalty",
            description = "Penalise tokens that already appeared in the context.",
            defaultValue = ConfigValue.of(1.1),
            min = 1.0,
            max = 2.0,
            step = 0.05,
            modelCentric = true,
        ),
        ConfigField(
            key = ConfigKey.MAX_TOKENS,
            control = ConfigControl.NUMBER,
            label = "Max tokens",
            description = "The longest answer the model will produce.",
            defaultValue = ConfigValue.of(1000),
            min = 1.0,
            max = 8192.0,
            modelCentric = true,
        ),
        ConfigField(
            key = ConfigKey.STOP_STRINGS,
            control = ConfigControl.STRING_LIST,
            label = "Stop sequences",
            description = "Text that ends the answer when it appears.",
            defaultValue = ConfigValue.of(emptyList<String>()),
            modelCentric = true,
        ),
        ConfigField(
            key = ConfigKey.SYSTEM_PROMPT,
            control = ConfigControl.PARAGRAPH,
            label = "System prompt",
            description = "Instructions sent before the conversation.",
            defaultValue = ConfigValue.of(""),
            modelCentric = true,
        ),
        ConfigField(
            key = ConfigKey.PRESENCE_PENALTY,
            control = ConfigControl.SLIDER,
            label = "Presence penalty",
            description = "Penalise tokens that already appeared.",
            defaultValue = ConfigValue.of(0.0),
            min = -2.0,
            max = 2.0,
            step = 0.1,
            advanced = true,
            modelCentric = true,
        ),
        ConfigField(
            key = ConfigKey.FREQUENCY_PENALTY,
            control = ConfigControl.SLIDER,
            label = "Frequency penalty",
            description = "Penalise tokens in proportion to how often they appeared.",
            defaultValue = ConfigValue.of(0.0),
            min = -2.0,
            max = 2.0,
            step = 0.1,
            advanced = true,
            modelCentric = true,
        ),
        ConfigField(
            key = ConfigKey.CONTEXT_OVERFLOW_POLICY,
            control = ConfigControl.SELECT,
            label = "When the context fills",
            description = "What to do when the conversation no longer fits the context length.",
            defaultValue = ConfigValue.of("truncateMiddle"),
            options = CONTEXT_OVERFLOW_POLICIES,
            advanced = true,
            modelCentric = true,
        ),
        ConfigField(
            key = ConfigKey.REASONING_ENABLED,
            control = ConfigControl.TOGGLE,
            label = "Enable thinking",
            description = "Let models that support it show their reasoning before the answer.",
            defaultValue = ConfigValue.of(true),
            modelCentric = true,
        ),
        ConfigField(
            key = ConfigKey.REASONING_BUDGET_TOKENS,
            control = ConfigControl.NUMBER,
            label = "Thinking budget",
            description = "How many tokens the model may spend thinking.",
            defaultValue = ConfigValue.of(1024),
            min = 0.0,
            max = 32768.0,
            advanced = true,
            modelCentric = true,
        ),

        // ---- Server ----
        ConfigField(
            key = ConfigKey.SERVER_PORT,
            control = ConfigControl.NUMBER,
            label = "Server port",
            description = "The port the local API server listens on.",
            defaultValue = ConfigValue.of(8080),
            min = 1024.0,
            max = 65535.0,
        ),
        ConfigField(
            key = ConfigKey.SERVER_BIND_ADDRESS,
            control = ConfigControl.TOGGLE,
            label = "Allow network access",
            description = "Let other devices on the network reach this server. Requires an API key.",
            defaultValue = ConfigValue.of(false),
        ),
        ConfigField(
            key = ConfigKey.SERVER_REQUIRE_AUTH,
            control = ConfigControl.TOGGLE,
            label = "Require API key",
            description = "Clients must send an API key with every request.",
            defaultValue = ConfigValue.of(false),
        ),
        ConfigField(
            key = ConfigKey.SERVER_CORS,
            control = ConfigControl.TOGGLE,
            label = "Allow browser access",
            description = "Allow web pages to call this server. Only safe with an API key.",
            defaultValue = ConfigValue.of(false),
            advanced = true,
        ),
        ConfigField(
            key = ConfigKey.SERVER_JIT_LOADING,
            control = ConfigControl.TOGGLE,
            label = "Load models on demand",
            description = "Load a model the first time a request asks for it.",
            defaultValue = ConfigValue.of(false),
            advanced = true,
        ),
        ConfigField(
            key = ConfigKey.SERVER_AUTO_UNLOAD,
            control = ConfigControl.TOGGLE,
            label = "Unload idle models",
            description = "Release a model that has not been used for a while.",
            defaultValue = ConfigValue.of(false),
            advanced = true,
        ),
        // ---- Meshlit extension ----
        ConfigField(
            key = ConfigKey.BACKEND,
            control = ConfigControl.SELECT,
            label = "Backend",
            description = "Where a conversation runs: on this device, across the cluster, or in the cloud.",
            defaultValue = ConfigValue.of("local"),
            options = listOf("local", "cluster", "cloud"),
            machineDependent = true,
        ),
    )

    private val byKey = fields.associateBy { it.key }

    /** The definition of a setting, or null when the key is unknown. */
    fun field(key: ConfigKey): ConfigField? = byKey[key]

    /** The definition of a setting by dotted name, or null when unknown. */
    fun field(dottedKey: String): ConfigField? = byKey[ConfigKey.fromDottedKey(dottedKey)]

    /** The default value of a setting. */
    fun defaultFor(key: ConfigKey): ConfigValue =
        byKey[key]?.defaultValue ?: ConfigValue.of("")

    /**
     * The settings that only make sense for a specific model, so they
     * must not appear in a global-only surface.
     */
    val modelCentricFields: List<ConfigField> get() = fields.filter { it.modelCentric }

    /**
     * The settings that depend on the device, so they should not be
     * shared between devices.
     */
    val machineDependentFields: List<ConfigField> get() = fields.filter { it.machineDependent }

    /**
     * The settings shown without the "advanced" toggle.
     */
    val basicFields: List<ConfigField> get() = fields.filter { !it.advanced && !it.experimental }
}
