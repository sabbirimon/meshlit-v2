package com.meshlit.chat

import com.meshlit.core.inference.models.ChatControlSettings
import com.meshlit.core.inference.models.rounded
import com.meshlit.core.inference.models.ConfigKey
import com.meshlit.core.inference.models.ConfigLayer
import com.meshlit.core.inference.models.ConfigValue
import com.meshlit.core.inference.models.LayeredConfig
import com.meshlit.core.inference.models.LmStudioConfigSchema
import com.meshlit.models.LayeredConfigStorage

/**
 * The settings the chat control surface can change, persisted in
 * the layered configuration store.
 *
 * Two things make this more than a wrapper around
 * [ChatControlSettings]:
 *
 *  - It knows which layer a value belongs to. A machine-level value
 *    (the CPU thread count, the GPU offload ratio) is a global
 *    default; a model-level value (the context length, the
 *    temperature) is saved against the model it applies to, so
 *    changing the context for one model does not change it for the
 *    others. This is the problem the layered store exists to solve.
 *  - It reads back through [LayeredConfig.resolveOrDefault], so a
 *    value the user has never touched comes from the schema's
 *    default rather than from a stale cached copy.
 */
class ChatControlSettingsStore(private val store: LayeredConfigStorage) {

    /**
     * The id of the model the settings currently apply to.
     *
     * The control surface writes model-level values against the
     * loaded model, so the store has to know which one it is. The
     * ports set this whenever the loaded model changes.
     */
    @Volatile var modelId: String? = null

    /**
     * Reads the current settings for [modelId], falling back to the
     * global defaults for the machine-level values.
     */
    suspend fun read(modelId: String? = this.modelId): ChatControlSettings {
        val config = store.read(modelId.orEmpty())
        val prediction = com.meshlit.core.inference.models.ConfigApplier.predictionPlan(config)
        val load = com.meshlit.core.inference.models.ConfigApplier.loadPlan(
            config = config,
            totalLayers = 0,
            gpuSupported = false,
            recommendedThreads = 4,
        )
        val gpuOffload = config.resolveOrDefault(ConfigKey.GPU_OFFLOAD_RATIO).asTextOrNull() != "off"
        return ChatControlSettings(
            contextSize = load.contextSize,
            temperature = prediction.temperature.toFloat(),
            topP = prediction.topP.toFloat(),
            maxTokens = prediction.maxTokens,
            threads = load.cpuThreads,
            gpuOffload = gpuOffload,
            systemPrompt = prediction.systemPrompt,
            stopSequences = prediction.stopSequences,
            backend = backendOf(config),
            serverRunning = false,
        )
    }

    /**
     * Writes the changed settings back.
     *
     * The machine-level values go to the global layer; the
     * model-level values go to the model that is currently loaded. A
     * value that did not change is not written, so an untouched
     * setting keeps whatever layer it already had.
     */
    suspend fun write(previous: ChatControlSettings, updated: ChatControlSettings, modelId: String? = this.modelId) {
        val model = modelId
        val machine = mutableMapOf<ConfigKey, ConfigValue>()
        val perModel = mutableMapOf<ConfigKey, ConfigValue>()

        if (previous.threads != updated.threads) {
            machine[ConfigKey.CPU_THREAD_POOL_SIZE] = ConfigValue.Num(updated.threads.toDouble())
        }
        if (previous.gpuOffload != updated.gpuOffload) {
            machine[ConfigKey.GPU_OFFLOAD_RATIO] = ConfigValue.Text(if (updated.gpuOffload) "max" else "off")
        }
        if (previous.backend != updated.backend) {
            machine[ConfigKey.BACKEND] = ConfigValue.Text(updated.backend)
        }
        if (previous.contextSize != updated.contextSize) {
            perModel[ConfigKey.CONTEXT_LENGTH] = ConfigValue.Num(updated.contextSize.toDouble())
        }
        if (previous.temperature != updated.temperature) {
            perModel[ConfigKey.TEMPERATURE] = ConfigValue.Num(updated.temperature.rounded())
        }
        if (previous.topP != updated.topP) {
            perModel[ConfigKey.TOP_P_SAMPLING] = ConfigValue.Num(updated.topP.rounded())
        }
        if (previous.maxTokens != updated.maxTokens) {
            perModel[ConfigKey.MAX_TOKENS] = ConfigValue.Num(updated.maxTokens.toDouble())
        }
        if (previous.systemPrompt != updated.systemPrompt) {
            perModel[ConfigKey.SYSTEM_PROMPT] = ConfigValue.Text(updated.systemPrompt)
        }
        if (previous.stopSequences != updated.stopSequences) {
            perModel[ConfigKey.STOP_STRINGS] = ConfigValue.TextList(updated.stopSequences)
        }

        if (machine.isNotEmpty()) {
            store.writeLayer(model.orEmpty(), ConfigLayer.GLOBAL_DEFAULT, machine)
        }
        if (perModel.isNotEmpty() && model != null) {
            store.writeLayer(model, ConfigLayer.USER_MODEL_DEFAULT, perModel)
        }
    }

    /** The backend name stored in the global layer. */
    private fun backendOf(config: LayeredConfig): String =
        config.resolveOrDefault(ConfigKey.BACKEND).asTextOrNull()?.takeIf { it.isNotBlank() } ?: "local"

    companion object {
        /**
         * The fields that belong to one model rather than to the
         * machine. Exposed so the settings UI can show the same
         * split the chat surface applies.
         */
        val MODEL_FIELDS: List<ConfigKey> = listOf(
            ConfigKey.CONTEXT_LENGTH,
            ConfigKey.TEMPERATURE,
            ConfigKey.TOP_P_SAMPLING,
            ConfigKey.MAX_TOKENS,
            ConfigKey.SYSTEM_PROMPT,
            ConfigKey.STOP_STRINGS,
        )

        /** The fields that depend on the machine, not on the model. */
        val MACHINE_FIELDS: List<ConfigKey> = listOf(
            ConfigKey.CPU_THREAD_POOL_SIZE,
            ConfigKey.GPU_OFFLOAD_RATIO,
        )

        /** The label of a field, for the settings surface. */
        fun label(key: ConfigKey): String = LmStudioConfigSchema.field(key)?.label ?: key.dottedKey
    }
}
