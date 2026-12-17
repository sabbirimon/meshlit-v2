package com.meshlit.models

import android.content.Context
import com.meshlit.core.inference.models.ConfigKey
import com.meshlit.core.inference.models.ConfigLayer
import com.meshlit.core.inference.models.ConfigValue
import com.meshlit.core.inference.models.LayeredConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The storage operations the layered configuration needs.
 *
 * The interface exists so the settings that the chat control surface
 * writes can be exercised without an Android `Context`. The
 * production implementation is [LayeredConfigStore]; the tests use
 * an in-memory one.
 */
interface LayeredConfigStorage {
    /** Reads every layer for one model, merged with the global defaults. */
    suspend fun read(modelId: String): LayeredConfig

    /** Writes the values of one layer for one model. */
    suspend fun writeLayer(modelId: String, layer: ConfigLayer, values: Map<ConfigKey, ConfigValue>)

    /** Removes one layer for one model. */
    suspend fun clearLayer(modelId: String, layer: ConfigLayer)

    /** The models that have a saved configuration. */
    suspend fun configuredModels(): List<String>
}

/**
 * Persistent store for the layered model configuration.
 *
 * LM Studio keeps several layers of settings — a global default, a
 * per-model default, a per-load override — and resolves them with a
 * fixed precedence. Meshlit adopts the same idea because it solves a
 * real problem: a user who changes the context length for one model
 * should not have that change applied to every other model, and a
 * change made in the chat should not be lost the next time the model
 * list is opened.
 *
 * The layers are stored as one JSON file per model, plus one file for
 * the global defaults. Each file holds the values of that layer only;
 * resolution happens at read time.
 *
 * The files use the dotted-key shape (`llm.load.contextLength`) that
 * LM Studio's own REST API uses, so a configuration exported from
 * LM Studio is recognisable here.
 *
 * The store is deliberately simple: the number of layers and the
 * number of keys are both small, so the whole file is read and
 * written on each change. There is no database because there is
 * nothing here that needs one.
 */
class LayeredConfigStore(private val context: Context) : LayeredConfigStorage {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val serializer = MapSerializer(String.serializer(), ConfigValue.serializer())

    /** The directory the layer files live in. */
    private val root: File get() = File(context.filesDir, "model-config").apply { mkdirs() }

    /** The file for one model's layers. */
    private fun modelFile(modelId: String): File {
        require(modelId.matches(Regex("[A-Za-z0-9._-]{1,180}"))) { "Invalid model identifier" }
        return File(root, "$modelId.json")
    }

    /** The file for the global defaults. */
    private fun globalFile(): File = File(root, "_global.json")

    /**
     * Reads every layer for one model, merged with the global
     * defaults.
     *
     * A missing file is not an error — it simply means no layer has
     * been written yet, and the schema defaults apply.
     *
     * An empty [modelId] reads the global layer alone. That is the
     * read used before any model is loaded.
     */
    override suspend fun read(modelId: String): LayeredConfig = withContext(Dispatchers.IO) {
        val global = readLayer(globalFile())
        val model = if (modelId.isBlank()) emptyMap() else readLayer(modelFile(modelId))
        LayeredConfig(
            mapOf(
                ConfigLayer.GLOBAL_DEFAULT to global,
                ConfigLayer.USER_MODEL_DEFAULT to model,
            ),
        )
    }

    /**
     * Writes the values of one layer for one model.
     *
     * Only the layer's own values are replaced; the other layers are
     * untouched.
     */
    override suspend fun writeLayer(
        modelId: String,
        layer: ConfigLayer,
        values: Map<ConfigKey, ConfigValue>,
    ): Unit = withContext(Dispatchers.IO) {
        val target = when (layer) {
            ConfigLayer.GLOBAL_DEFAULT -> globalFile()
            else -> {
                // A per-model layer with no model to attach it to has
                // nowhere to go. The caller decides what to do; the
                // store refuses rather than writing to a shared file
                // that would leak one model's settings into another's.
                require(modelId.isNotBlank()) { "A model id is required to write a per-model layer" }
                modelFile(modelId)
            }
        }
        val existing = readLayer(target).toMutableMap()
        existing.putAll(values)
        writeLayer(target, existing)
    }

    /** Removes one layer for one model. */
    override suspend fun clearLayer(modelId: String, layer: ConfigLayer): Unit = withContext(Dispatchers.IO) {
        when (layer) {
            ConfigLayer.GLOBAL_DEFAULT -> globalFile().delete()
            else -> {
                require(modelId.isNotBlank()) { "A model id is required to clear a per-model layer" }
                modelFile(modelId).delete()
            }
        }
    }

    /**
     * The models that have a saved configuration.
     */
    override suspend fun configuredModels(): List<String> = withContext(Dispatchers.IO) {
        root.listFiles()?.map { it.name.removeSuffix(".json") }
            ?.filter { !it.startsWith("_") }
            ?.sorted()
            .orEmpty()
    }

    /** Reads one layer file. A missing or corrupt file yields an empty map. */
    private fun readLayer(file: File): Map<ConfigKey, ConfigValue> {
        if (!file.isFile) return emptyMap()
        val raw = runCatching { file.readText() }.getOrNull() ?: return emptyMap()
        if (raw.isBlank()) return emptyMap()
        val decoded = runCatching { json.decodeFromString(serializer, raw) }.getOrNull() ?: return emptyMap()
        return decoded.mapNotNull { (dotted, value) ->
            ConfigKey.fromDottedKey(dotted)?.let { it to value }
        }.toMap()
    }

    /** Writes one layer file. */
    private fun writeLayer(file: File, values: Map<ConfigKey, ConfigValue>) {
        file.parentFile?.mkdirs()
        val encoded = json.encodeToString(serializer, values.mapKeys { it.key.dottedKey })
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(encoded)
        check(temp.renameTo(file)) { "Cannot save the model configuration" }
    }
}
