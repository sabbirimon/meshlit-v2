package com.meshlit.models

import android.content.Context
import com.meshlit.core.inference.models.VllmClient
import com.meshlit.core.inference.models.VllmEndpoint
import com.meshlit.core.inference.models.VllmGroup
import com.meshlit.core.inference.models.VllmGroupBuilder
import com.meshlit.core.inference.models.VllmGroupMode
import com.meshlit.core.inference.models.VllmHealth
import com.meshlit.core.inference.models.VllmMember
import com.meshlit.core.inference.models.VllmMetrics
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The registry of vLLM servers Meshlit knows about.
 *
 * vLLM is a server-side stack, so a Meshlit deployment that uses it
 * is really a *client* of a fleet the user runs themselves. The
 * registry is where that fleet is described: the endpoints, their
 * health, their metrics and the groups they form.
 *
 * The registry is app-side because it owns storage and the network.
 * The model — [VllmEndpoint], [VllmGroup] — lives in core-inference
 * so it can be shared with the chat control surface and unit tested
 * without Android.
 *
 * Everything the registry reports is real. An endpoint that cannot
 * be reached is reported as unreachable with the reason; it is never
 * shown as healthy because the probe timed out.
 */
class VllmRegistry(
    private val context: Context,
    private val client: VllmClient = VllmClient(),
    private val appScope: CoroutineScope,
) {
    private val prefs = context.getSharedPreferences("vllm-registry-v1", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    private val _endpoints = MutableStateFlow<List<VllmEndpoint>>(emptyList())
    /** The registered endpoints. */
    val endpoints: StateFlow<List<VllmEndpoint>> = _endpoints.asStateFlow()

    private val _health = MutableStateFlow<Map<String, VllmHealth>>(emptyMap())
    /** The last health reading for each endpoint id. */
    val health: StateFlow<Map<String, VllmHealth>> = _health.asStateFlow()

    private val _metrics = MutableStateFlow<Map<String, VllmMetrics>>(emptyMap())
    /** The last metrics reading for each endpoint id. */
    val metrics: StateFlow<Map<String, VllmMetrics>> = _metrics.asStateFlow()

    private val _activeGroupId = MutableStateFlow(prefs.getString("active-group", "").orEmpty())
    /** The id of the group the chat routes through. */
    val activeGroupId: StateFlow<String> = _activeGroupId.asStateFlow()

    private val _activeModel = MutableStateFlow(prefs.getString("active-model", "").orEmpty())
    /** The model the chat asks for, when the user has picked one. */
    val activeModel: StateFlow<String> = _activeModel.asStateFlow()

    private val _probing = MutableStateFlow(false)
    /** Whether a probe is running right now. */
    val probing: StateFlow<Boolean> = _probing.asStateFlow()

    private val loadLock = Mutex()

    init {
        appScope.launch(Dispatchers.IO) { reload() }
    }

    /** Reads the saved endpoints back from storage. */
    private suspend fun reload() = loadLock.withLock {
        val saved = runCatching {
            json.decodeFromString<List<VllmEndpoint>>(prefs.getString("endpoints", "[]")!!)
        }.getOrDefault(emptyList())
        _endpoints.value = saved.filter { runCatching { it.validate() }.isSuccess }
    }

    /** Registers an endpoint. An endpoint with the same id replaces the old one. */
    suspend fun upsert(endpoint: VllmEndpoint) = loadLock.withLock {
        endpoint.validate()
        val existing = _endpoints.value
        _endpoints.value = (existing.filterNot { it.id == endpoint.id } + endpoint)
            .sortedBy { it.name.lowercase() }
        persist()
    }

    /** Removes an endpoint and everything the registry remembered about it. */
    suspend fun remove(id: String) = loadLock.withLock {
        _endpoints.value = _endpoints.value.filterNot { it.id == id }
        _health.value = _health.value - id
        _metrics.value = _metrics.value - id
        if (_activeGroupId.value.isNotEmpty() && groups().none { it.id == _activeGroupId.value }) {
            _activeGroupId.value = ""
            prefs.edit().remove("active-group").commit()
        }
        persist()
    }

    private fun persist() {
        prefs.edit().putString("endpoints", json.encodeToString(_endpoints.value)).commit()
    }

    /** Picks the group the chat routes through. */
    suspend fun setActiveGroup(groupId: String) {
        require(groupId.isEmpty() || groups().any { it.id == groupId }) { "That group does not exist" }
        _activeGroupId.value = groupId
        prefs.edit().putString("active-group", groupId).commit()
    }

    /** Picks the model the chat asks for. */
    suspend fun setActiveModel(model: String) {
        require(model.length <= 200) { "That model name is too long" }
        _activeModel.value = model
        prefs.edit().putString("active-model", model).commit()
    }

    /**
     * The groups the registered endpoints form.
     *
     * The topology follows from the configuration: endpoints serving
     * the same model become a group, endpoints serving different
     * models become a cluster, and the device joins in when a local
     * model is loaded.
     */
    suspend fun groups(localModel: String = "", localModelName: String = "On-device model"): List<VllmGroup> {
        val built = VllmGroupBuilder.build(
            endpoints = _endpoints.value,
            health = _health.value,
            localModel = localModel,
            localModelName = localModelName,
        )
        return built.sortedWith(compareBy({ it.mode != VllmGroupMode.HYBRID }, { it.name.lowercase() }))
    }

    /** The group the chat routes through, if one is active and usable. */
    suspend fun activeGroup(localModel: String = ""): VllmGroup? {
        val all = groups(localModel)
        val chosen = _activeGroupId.value
        if (chosen.isNotEmpty()) {
            all.firstOrNull { it.id == chosen }?.let { return it }
        }
        // Fall back to the first ready group, so a fresh install with
        // one endpoint routes without the user configuring anything.
        return all.firstOrNull { it.ready }
    }

    /**
     * Probes every endpoint.
     *
     * The probes run together rather than one after another, because
     * a user with several servers does not want to wait for them in
     * sequence. A failure is recorded as an unreachable endpoint, not
     * thrown.
     */
    suspend fun probeAll() {
        val targets = _endpoints.value
        if (targets.isEmpty()) return
        _probing.value = true
        try {
            coroutineScope {
                targets.map { endpoint ->
                    async(Dispatchers.IO) {
                        val reading = client.probe(endpoint)
                        val counters = runCatching { client.metrics(endpoint) }.getOrNull()
                        ProbeResult(endpoint.id, reading, counters)
                    }
                }.awaitAll().forEach { result ->
                    _health.value = _health.value + (result.id to result.health)
                    result.metrics?.let { _metrics.value = _metrics.value + (result.id to it) }
                }
            }
        } finally {
            _probing.value = false
        }
    }

    /** The result of probing one endpoint. */
    private data class ProbeResult(val id: String, val health: VllmHealth, val metrics: VllmMetrics?)

    /** Probes one endpoint. */
    suspend fun probe(endpointId: String): VllmHealth? {
        val endpoint = _endpoints.value.firstOrNull { it.id == endpointId } ?: return null
        val reading = client.probe(endpoint)
        _health.value = _health.value + (endpointId to reading)
        if (reading.serving) {
            runCatching { client.metrics(endpoint) }.getOrNull()?.let {
                _metrics.value = _metrics.value + (endpointId to it)
            }
        }
        return reading
    }

    /**
     * The endpoint a request for a model should go to.
     *
     * The choice is the group's routing rule: the heaviest member
     * that serves the model and is currently serving. When no group
     * is active the first enabled endpoint that serves the model is
     * used.
     */
    suspend fun routeEndpoint(model: String = _activeModel.value): VllmEndpoint? {
        val group = activeGroup()
        val member = group?.route(model.ifBlank { group.defaultModel }) ?: return null
        val endpointId = member.endpointId ?: return null
        return _endpoints.value.firstOrNull { it.id == endpointId }
    }

    /**
     * Runs a chat completion against the routed vLLM server.
     *
     * The endpoint is resolved from the active group and the active
     * model, so the chat composer does not have to know how the fleet
     * is arranged.
     */
    suspend fun chat(
        messages: List<com.meshlit.core.inference.models.OnlineMessage>,
        system: String = "",
        maxTokens: Int = 1024,
        temperature: Float = 0.7f,
        topP: Float = 0.95f,
    ): com.meshlit.core.inference.models.OnlineReply {
        val endpoint = routeEndpoint() ?: error("No vLLM endpoint is available. Add one in the vLLM screen.")
        return chat(endpoint, messages, system, maxTokens, temperature, topP)
    }

    /**
     * Runs a chat completion against a specific endpoint.
     *
     * The caller has already resolved the endpoint — the chat
     * composer does that, so it can name the server in the
     * transcript — so the routing is not repeated here.
     */
    suspend fun chat(
        endpoint: VllmEndpoint,
        messages: List<com.meshlit.core.inference.models.OnlineMessage>,
        system: String = "",
        maxTokens: Int = 1024,
        temperature: Float = 0.7f,
        topP: Float = 0.95f,
    ): com.meshlit.core.inference.models.OnlineReply {
        val target = if (endpoint.model.isNotBlank()) endpoint else endpoint.copy(model = _activeModel.value)
        return client.chat(target, messages, system, maxTokens, temperature, topP)
    }
}
