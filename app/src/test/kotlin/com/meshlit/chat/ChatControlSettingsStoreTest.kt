package com.meshlit.chat

import com.meshlit.core.inference.models.ChatControlSettings
import com.meshlit.core.inference.models.ConfigKey
import com.meshlit.core.inference.models.ConfigLayer
import com.meshlit.core.inference.models.ConfigValue
import com.meshlit.core.inference.models.LayeredConfig
import com.meshlit.models.LayeredConfigStorage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The in-memory layered store the tests write against. It mirrors
 * the file store's semantics: the global layer is shared, and every
 * other layer belongs to one model.
 */
private class MemoryConfigStorage : LayeredConfigStorage {
    val global = mutableMapOf<ConfigKey, ConfigValue>()
    val models = mutableMapOf<String, MutableMap<ConfigKey, ConfigValue>>()

    override suspend fun read(modelId: String): LayeredConfig = LayeredConfig(
        mapOf(
            ConfigLayer.GLOBAL_DEFAULT to global.toMap(),
            ConfigLayer.USER_MODEL_DEFAULT to (models[modelId]?.toMap() ?: emptyMap()),
        ),
    )

    override suspend fun writeLayer(modelId: String, layer: ConfigLayer, values: Map<ConfigKey, ConfigValue>) {
        when (layer) {
            ConfigLayer.GLOBAL_DEFAULT -> global.putAll(values)
            else -> models.getOrPut(modelId) { mutableMapOf() }.putAll(values)
        }
    }

    override suspend fun clearLayer(modelId: String, layer: ConfigLayer) {
        when (layer) {
            ConfigLayer.GLOBAL_DEFAULT -> global.clear()
            else -> models.remove(modelId)
        }
    }

    override suspend fun configuredModels(): List<String> = models.keys.sorted()
}

class ChatControlSettingsStoreTest {

    private val storage = MemoryConfigStorage()
    private val store = ChatControlSettingsStore(storage)

    @Test fun anUntouchedSettingComesFromTheSchema() = runTest {
        val settings = store.read("model-a")
        assertEquals(2048, settings.contextSize)
        assertEquals(0.8f, settings.temperature)
        assertEquals(4, settings.threads)
        assertEquals("local", settings.backend)
    }

    @Test fun aChangedValueIsWrittenToTheGlobalLayer() = runTest {
        val before = store.read("model-a")
        val after = before.copy(threads = 6, gpuOffload = false, backend = "cluster")
        store.write(before, after, "model-a")
        assertEquals(ConfigValue.Num(6.0), storage.global[ConfigKey.CPU_THREAD_POOL_SIZE])
        assertEquals(ConfigValue.Text("off"), storage.global[ConfigKey.GPU_OFFLOAD_RATIO])
        assertEquals(ConfigValue.Text("cluster"), storage.global[ConfigKey.BACKEND])
    }

    @Test fun aChangedValueIsWrittenToTheModelLayer() = runTest {
        val before = store.read("model-a")
        val after = before.copy(contextSize = 4096, temperature = 0.9f, maxTokens = 2048)
        store.write(before, after, "model-a")
        assertEquals(ConfigValue.Num(4096.0), storage.models["model-a"]?.get(ConfigKey.CONTEXT_LENGTH))
        assertEquals(ConfigValue.Num(0.9), storage.models["model-a"]?.get(ConfigKey.TEMPERATURE))
        assertEquals(ConfigValue.Num(2048.0), storage.models["model-a"]?.get(ConfigKey.MAX_TOKENS))
    }

    @Test fun aChangeForOneModelDoesNotAffectAnother() = runTest {
        val before = store.read("model-a")
        store.write(before, before.copy(contextSize = 8192), "model-a")
        val other = store.read("model-b")
        assertEquals(2048, other.contextSize)
        assertEquals(8192, store.read("model-a").contextSize)
    }

    @Test fun anUnchangedValueIsNotWritten() = runTest {
        val before = store.read("model-a")
        store.write(before, before.copy(threads = 8), "model-a")
        // The context length was not touched, so it must not appear
        // in the written layer at all.
        assertNull(storage.models["model-a"]?.get(ConfigKey.CONTEXT_LENGTH))
    }

    @Test fun theSystemPromptAndStopSequencesAreStored() = runTest {
        val before = store.read("model-a")
        store.write(before, before.copy(systemPrompt = "Be brief.", stopSequences = listOf("END")), "model-a")
        assertEquals(ConfigValue.Text("Be brief."), storage.models["model-a"]?.get(ConfigKey.SYSTEM_PROMPT))
        assertEquals(ConfigValue.TextList(listOf("END")), storage.models["model-a"]?.get(ConfigKey.STOP_STRINGS))
    }

    @Test fun theStoredValuesAreReadBack() = runTest {
        val before = store.read("model-a")
        store.write(before, before.copy(contextSize = 4096, temperature = 1.2f, stopSequences = listOf("STOP")), "model-a")
        val after = store.read("model-a")
        assertEquals(4096, after.contextSize)
        assertEquals(1.2f, after.temperature)
        assertEquals(listOf("STOP"), after.stopSequences)
    }

    @Test fun aModelLevelChangeWithNoModelIsNotWritten() = runTest {
        val before = store.read(null)
        store.write(before, before.copy(contextSize = 4096), null)
        // The machine-level values still land in the global layer,
        // but there is no model to attach the context length to.
        assertTrue(storage.models.isEmpty())
    }

    @Test fun theStopSequencesAreReadAsAList() = runTest {
        val before = store.read("model-a")
        store.write(before, before.copy(stopSequences = listOf("A", "B")), "model-a")
        assertEquals(listOf("A", "B"), store.read("model-a").stopSequences)
    }

    @Test fun theBackendIsReadBackFromTheGlobalLayer() = runTest {
        val before = store.read("model-a")
        store.write(before, before.copy(backend = "cloud"), "model-a")
        assertEquals("cloud", store.read("model-a").backend)
    }

    @Test fun theGpuOffloadIsReadBackAsABoolean() = runTest {
        val before = store.read("model-a")
        store.write(before, before.copy(gpuOffload = false), "model-a")
        assertEquals(false, store.read("model-a").gpuOffload)
        val off = store.read("model-a")
        store.write(off, off.copy(gpuOffload = true), "model-a")
        assertTrue(store.read("model-a").gpuOffload)
    }

    @Test fun theSettingsMapToTheSchemaKeys() = runTest {
        val settings = ChatControlSettings(contextSize = 1024, temperature = 0.5f, topP = 0.8f, maxTokens = 512, threads = 2)
        val config = settings.toConfig()
        assertEquals(ConfigValue.Num(1024.0), config[ConfigKey.CONTEXT_LENGTH])
        assertEquals(ConfigValue.Num(0.5), config[ConfigKey.TEMPERATURE])
        assertEquals(ConfigValue.Num(0.8), config[ConfigKey.TOP_P_SAMPLING])
        assertEquals(ConfigValue.Num(512.0), config[ConfigKey.MAX_TOKENS])
        assertEquals(ConfigValue.Num(2.0), config[ConfigKey.CPU_THREAD_POOL_SIZE])
    }
}
