package com.meshlit.chat

import android.content.Context
import android.content.Intent
import com.meshlit.core.inference.InferenceCoordinator
import com.meshlit.core.inference.models.ChatControlOutcome
import com.meshlit.core.inference.models.ChatControlPorts
import com.meshlit.core.inference.models.ChatControlSettings
import com.meshlit.core.inference.models.ChatControlStatus
import com.meshlit.core.inference.models.VllmEndpoint
import com.meshlit.core.inference.net.InferenceHttpServer
import com.meshlit.hyperl.AccelerationProbeHolder
import com.meshlit.inference.HostingStatus
import com.meshlit.inference.InferenceForegroundService
import com.meshlit.models.ModelLibrary
import com.meshlit.models.VllmRegistry
import com.meshlit.pipeline.PipelineHost
import com.meshlit.terminal.TerminalHub

/**
 * The app-side implementation of [ChatControlPorts].
 *
 * Every action here touches real state: the model library really
 * loads and unloads, the foreground service really starts and stops
 * the local API server, the layered store really persists the
 * settings. Nothing is simulated — an action that cannot be
 * performed reports the real reason it could not be performed.
 */
class MeshlitChatControlPorts(
    private val context: Context,
    private val library: ModelLibrary,
    private val coordinator: InferenceCoordinator,
    private val pipeline: PipelineHost,
    private val settingsStore: ChatControlSettingsStore,
    private val vllm: VllmRegistry,
    private val navigation: ChatNavigation,
    private val terminal: TerminalHub,
    private val acceleration: AccelerationProbeHolder,
    private val artexStore: com.meshlit.artex.ArtexSessionStore? = null,
) : ChatControlPorts {

    /**
     * The layered settings store. The controller reads the current
     * settings through it so that a change is written back to the
     * layer it belongs to.
     */
    val settings: ChatControlSettingsStore get() = settingsStore

    override suspend fun loadModel(modelId: String): ChatControlOutcome {
        val entry = library.models.value.firstOrNull { it.id == modelId }
            ?: return ChatControlOutcome.failed(
                "Load model",
                "No model named \"$modelId\" is installed. Run /models to see what is available.",
            )
        if (!entry.installed) {
            return ChatControlOutcome.failed(
                "Load model",
                "${entry.name} is not installed yet (${entry.phase}). Download or import it first.",
            )
        }
        return try {
            library.load(entry.id)
            ChatControlOutcome.ok("Load model", "${entry.name} is loaded.")
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ChatControlOutcome.failed("Load model", error.message ?: "The model could not be loaded")
        }
    }

    override suspend fun unloadModel(): ChatControlOutcome {
        val loaded = coordinator.loadedModel()
            ?: return ChatControlOutcome.failed("Unload model", "No model is loaded.")
        return try {
            coordinator.unloadModel()
            ChatControlOutcome.ok("Unload model", "The model was unloaded and its memory released.")
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ChatControlOutcome.failed("Unload model", error.message ?: "The model could not be unloaded")
        }
    }

    override suspend fun startServer(): ChatControlOutcome {
        if (InferenceForegroundService.hostingState.value is HostingStatus.Active) {
            return ChatControlOutcome.ok(
                "Start server",
                "The local API server is already running on port ${InferenceHttpServer.DEFAULT_PORT}.",
            )
        }
        return try {
            InferenceForegroundService.startForInference(context)
            ChatControlOutcome.ok(
                "Start server",
                "The local API server is starting on port ${InferenceHttpServer.DEFAULT_PORT}.",
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ChatControlOutcome.failed("Start server", error.message ?: "The local server could not be started")
        }
    }

    override suspend fun stopServer(): ChatControlOutcome {
        if (InferenceForegroundService.hostingState.value is HostingStatus.Stopped) {
            return ChatControlOutcome.failed("Stop server", "The local API server is not running.")
        }
        return try {
            context.stopService(Intent(context, InferenceForegroundService::class.java))
            ChatControlOutcome.ok("Stop server", "The local API server was stopped.")
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ChatControlOutcome.failed("Stop server", error.message ?: "The local server could not be stopped")
        }
    }

    override suspend fun clusterStatus(): ChatControlOutcome {
        val status = pipeline.status.value
        val peers = pipeline.peers()
        val body = buildString {
            append("Group: ${pipeline.activeGroup()}")
            append("\nPaired peers: ${peers.size}")
            if (status.coordinatorId != null) append("\nCoordinator: ${status.coordinatorId}")
            if (status.memoryBudgetBytes > 0) {
                append("\nMemory budget: ${status.memoryBudgetBytes / (1024 * 1024)} MiB")
            }
            if (status.error != null) append("\nLast error: ${status.error}")
            if (peers.isEmpty() && status.error == null) {
                append("\nNo peers are paired yet. Pair a worker from the Cluster screen.")
            }
        }
        return ChatControlOutcome.ok("Cluster status", body)
    }

    override suspend fun showSettings(settings: ChatControlSettings): ChatControlOutcome {
        val body = buildString {
            append("Context: ${settings.contextSize} tokens")
            append("\nTemperature: ${settings.temperature}")
            append("\nTop P: ${settings.topP}")
            append("\nMax tokens: ${settings.maxTokens}")
            append("\nThreads: ${settings.threads}")
            append("\nGPU offload: ${if (settings.gpuOffload) "on" else "off"}")
            append("\nBackend: ${settings.backend}")
            append("\nStop sequences: ${if (settings.stopSequences.isEmpty()) "none" else settings.stopSequences.joinToString(", ")}")
            if (settings.systemPrompt.isNotBlank()) {
                append("\nSystem prompt: ${settings.systemPrompt.take(200)}")
            }
        }
        return ChatControlOutcome.ok("Settings", body)
    }

    override suspend fun saveSettings(settings: ChatControlSettings): ChatControlOutcome {
        val modelId = loadedModelId()
        val previous = settingsStore.read(modelId)
        return try {
            settingsStore.write(previous, settings, modelId)
            ChatControlOutcome.ok("Settings", "Settings updated")
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ChatControlOutcome.failed("Settings", error.message ?: "The settings could not be saved")
        }
    }

    /**
     * The id of the model that is currently loaded, or null when no
     * model is loaded.
     *
     * Model-level settings are saved against this model, so a change
     * made for one model does not affect the others — which is the
     * whole point of the layered store.
     */
    fun loadedModelId(): String? {
        val path = coordinator.loadedModel()?.modelPath ?: return null
        return library.models.value.firstOrNull { it.path == path }?.id
    }

    /**
     * The status the executor reads for the read-only commands.
     */
    suspend fun status(): ChatControlStatus {
        val hosting = InferenceForegroundService.hostingState.value
        val endpoints = vllm.endpoints.value
        val groups = vllm.groups(localModelName = loadedModelName())
        return ChatControlStatus(
            installedModels = library.models.value.filter { it.installed }.map { it.id },
            loadedModelId = loadedModelId(),
            serverRunning = hosting is HostingStatus.Active,
            serverPort = if (hosting is HostingStatus.Active) InferenceHttpServer.DEFAULT_PORT else 0,
            clusterPeers = pipeline.peers().size,
            clusterCoordinatorId = pipeline.status.value.coordinatorId,
            vllmEndpoints = endpoints.map { endpoint ->
                val reading = vllm.health.value[endpoint.id]
                val state = reading?.summary() ?: "not probed yet"
                "${endpoint.id} · ${endpoint.name} · $state"
            },
            vllmGroups = groups.map { "${it.id} · ${it.summary()}" },
            activeVllmGroup = vllm.activeGroupId.value.ifEmpty { null },
            activeVllmModel = vllm.activeModel.value.ifEmpty { null },
        )
    }

    // ------------------------------------------------------------------
    // vLLM
    // ------------------------------------------------------------------

    override suspend fun listVllmEndpoints(): ChatControlOutcome {
        val endpoints = vllm.endpoints.value
        if (endpoints.isEmpty()) {
            return ChatControlOutcome.ok(
                "vLLM endpoints",
                "No vLLM servers are registered. Add one with /vllm-add <url> [name].",
            )
        }
        val body = endpoints.joinToString("\n") { endpoint ->
            val reading = vllm.health.value[endpoint.id]
            val state = reading?.summary() ?: "not probed yet"
            val model = endpoint.model.ifBlank { "server default" }
            "${endpoint.id} · ${endpoint.name} · $model\n  ${endpoint.endpoint}\n  $state"
        }
        return ChatControlOutcome.ok("vLLM endpoints", body)
    }

    override suspend fun addVllmEndpoint(url: String, name: String): ChatControlOutcome {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) {
            return ChatControlOutcome.failed("Add vLLM endpoint", "Give the address of the server, for example http://192.168.1.20:8000")
        }
        // The name is optional; without one the host name is used, so
        // the user only has to type the address.
        val label = name.trim().ifEmpty {
            runCatching { trimmed.trimEnd('/').substringBefore("/v1").substringAfterLast("//").substringBefore(':') }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: "vLLM server"
        }
        // The id is derived from the address, so adding the same
        // server twice updates it rather than creating a duplicate.
        val id = runCatching {
            trimmed.trimEnd('/').substringBefore("/v1").substringAfterLast("//")
                .replace(Regex("[^a-zA-Z0-9_-]"), "-")
                .trim('-')
                .take(80)
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "vllm"
        val endpoint = VllmEndpoint(
            id = id,
            name = label,
            endpoint = trimmed.trimEnd('/').let { if (it.endsWith("/v1")) it.dropLast(3) else it },
            // A private-network address is allowed to use cleartext
            // HTTP, which is how a LAN vLLM is actually deployed.
            allowInsecure = VllmEndpoint.isPrivateHost(hostOf(trimmed)),
        )
        return try {
            endpoint.validate()
            vllm.upsert(endpoint)
            val reading = vllm.probe(endpoint.id)
            ChatControlOutcome.ok(
                "Add vLLM endpoint",
                "Registered ${endpoint.name} at ${endpoint.endpoint} — ${reading?.summary() ?: "not probed"}",
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ChatControlOutcome.failed("Add vLLM endpoint", error.message ?: "The endpoint could not be registered")
        }
    }

    override suspend fun removeVllmEndpoint(id: String): ChatControlOutcome {
        val trimmed = id.trim()
        val existing = vllm.endpoints.value.firstOrNull {
            it.id.equals(trimmed, ignoreCase = true) || it.name.equals(trimmed, ignoreCase = true)
        } ?: return ChatControlOutcome.failed(
            "Remove vLLM endpoint",
            "No vLLM endpoint named \"$trimmed\" is registered. Run /vllm-endpoints to see them.",
        )
        vllm.remove(existing.id)
        return ChatControlOutcome.ok("Remove vLLM endpoint", "${existing.name} was removed.")
    }

    override suspend fun probeVllm(): ChatControlOutcome {
        val endpoints = vllm.endpoints.value
        if (endpoints.isEmpty()) {
            return ChatControlOutcome.failed("Probe vLLM", "No vLLM servers are registered yet.")
        }
        vllm.probeAll()
        val body = vllm.endpoints.value.joinToString("\n") { endpoint ->
            val reading = vllm.health.value[endpoint.id]
            "${endpoint.name} · ${reading?.summary() ?: "no reading"}"
        }
        return ChatControlOutcome.ok("Probe vLLM", body)
    }

    override suspend fun vllmStatus(): ChatControlOutcome {
        val groups = vllm.groups(localModelName = loadedModelName())
        if (groups.isEmpty()) {
            return ChatControlOutcome.ok(
                "vLLM status",
                "No vLLM servers are registered. Add one with /vllm-add <url> [name].",
            )
        }
        val active = vllm.activeGroup()
        val body = buildString {
            append("Active group: ${active?.name ?: "none"}")
            append("\nActive model: ${vllm.activeModel.value.ifEmpty { "server default" }}")
            append("\n\nGroups:")
            groups.forEach { group ->
                append("\n  ${group.id} · ${group.summary()}")
                group.members.forEach { member ->
                    val state = if (member.local) "on device" else member.health?.summary() ?: "not probed"
                    append("\n    ${member.name} · ${member.model.ifBlank { "default" }} · $state")
                }
            }
        }
        return ChatControlOutcome.ok("vLLM status", body)
    }

    override suspend fun setVllmGroup(groupId: String): ChatControlOutcome {
        val trimmed = groupId.trim()
        if (trimmed.isEmpty()) {
            return ChatControlOutcome.failed("vLLM group", "Name the group to use. Run /vllm-status to see them.")
        }
        val groups = vllm.groups(localModelName = loadedModelName())
        val match = groups.firstOrNull { it.id.equals(trimmed, ignoreCase = true) }
            ?: groups.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
            ?: return ChatControlOutcome.failed(
                "vLLM group",
                "There is no group named \"$trimmed\". Run /vllm-status to see them.",
            )
        return try {
            vllm.setActiveGroup(match.id)
            ChatControlOutcome.ok("vLLM group", "Requests now route through ${match.name}.")
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ChatControlOutcome.failed("vLLM group", error.message ?: "The group could not be selected")
        }
    }

    override suspend fun setVllmModel(model: String): ChatControlOutcome {
        val trimmed = model.trim()
        if (trimmed.isEmpty()) {
            return ChatControlOutcome.failed("vLLM model", "Name the model to request. Run /vllm-status to see them.")
        }
        val known = vllm.endpoints.value.flatMap { endpoint ->
            val health = vllm.health.value[endpoint.id]
            listOfNotNull(endpoint.model.takeIf { it.isNotBlank() }) + health?.models.orEmpty()
        }.distinct()
        if (known.isNotEmpty() && known.none { it.equals(trimmed, ignoreCase = true) || it.startsWith(trimmed, ignoreCase = true) }) {
            return ChatControlOutcome.failed(
                "vLLM model",
                "None of the registered servers advertise \"$trimmed\". Known models: ${known.joinToString(", ")}",
            )
        }
        return try {
            vllm.setActiveModel(trimmed)
            ChatControlOutcome.ok("vLLM model", "Requests now ask for $trimmed.")
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ChatControlOutcome.failed("vLLM model", error.message ?: "The model could not be selected")
        }
    }

    // ------------------------------------------------------------------
    // Navigation and the terminal
    // ------------------------------------------------------------------

    override suspend fun openDashboard(): ChatControlOutcome {
        navigation.open(ChatNavigation.Destinations.DASHBOARD)
        return ChatControlOutcome.ok("Dashboard", "The dashboard is open.")
    }

    override suspend fun openTerminal(): ChatControlOutcome {
        navigation.open(ChatNavigation.Destinations.TERMINAL)
        return ChatControlOutcome.ok("Terminal", "The terminal is open.")
    }

    override suspend fun runTerminalCommand(line: String): ChatControlOutcome {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) {
            return ChatControlOutcome.failed("Terminal command", "Give a command to run.")
        }
        val session = terminal.session()
        return try {
            session.execute(trimmed)
            val output = session.transcriptTail()
            ChatControlOutcome.ok("Terminal command", if (output.isBlank()) "$trimmed" else "$trimmed\n\n$output")
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ChatControlOutcome.failed("Terminal command", error.message ?: "The command could not be run")
        }
    }

    override suspend fun probeAcceleration(): ChatControlOutcome {
        val report = acceleration.probe.probe()
        val body = buildString {
            append("Acceleration targets:")
            report.targets.forEach { probe ->
                append("\n  ${probe.target} · ${if (probe.present) "present" else "absent"}")
                if (probe.present) {
                    probe.runtimeRevision?.let { append(" · $it") }
                    probe.elementsPerSecond?.let { append(" · ${"%.1f".format(it)} elem/s") }
                    probe.reason?.let { append(" · $it") }
                } else {
                    probe.reason?.let { append(" · $it") }
                }
            }
            report.fastest?.let { append("\nFastest: $it") }
        }
        return ChatControlOutcome.ok("Acceleration probe", body)
    }

    // ------------------------------------------------------------------
    // ARTEX
    // ------------------------------------------------------------------

    /**
     * The companion for the operator's own ARTEX instance.
     *
     * It is null when ARTEX was not connected from the StrongStools screen.
     * The chat then reports that ARTEX is unavailable, rather than
     * pretending a command reached a platform that was never addressed.
     */
    private var artex: com.meshlit.artex.ArtexCompanion? = null

    /**
     * Records a signed-in ARTEX session.
     *
     * The token is held in memory for this session only. Meshlit never
     * stores the ARTEX admin password.
     */
    fun connectArtex(baseUrl: String, token: String) {
        artex = com.meshlit.artex.ArtexCompanion(baseUrl, token)
        artexStore?.signIn(baseUrl, token)
    }

    /** Forgets the ARTEX session. */
    fun disconnectArtex() {
        artex = null
        artexStore?.signOut()
    }

    /** Whether an ARTEX session is currently held. */
    val artexConnected: Boolean get() = artex != null

    /**
     * The live ARTEX companion, or null when no session is held.
     *
     * The StrongStools screen uses this so that the screen and the chat
     * composer speak to the same signed-in session, instead of each
     * building a client of its own.
     */
    val artexClient: com.meshlit.artex.ArtexCompanion? get() = artex

    override suspend fun artexTasks(): ChatControlOutcome {
        val companion = artex
            ?: return ChatControlOutcome.failed("ARTEX tasks", "ARTEX is not connected. Open StrongStools and sign in to your ARTEX instance first.")
        return try {
            val result = companion.tasks()
            val body = if (result.tasks.isEmpty()) {
                "ARTEX reports no tasks."
            } else {
                result.tasks.joinToString("\n") { task ->
                    val label = task.name.ifBlank { task.id }
                    val active = if (task.id == result.activeTaskId) " · active" else ""
                    "$label · ${task.status}$active · findings ${task.findings.ifBlank { "none reported" }}"
                }
            }
            ChatControlOutcome.ok("ARTEX tasks", body)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ChatControlOutcome.failed("ARTEX tasks", error.message ?: "ARTEX could not be reached")
        }
    }

    override suspend fun artexCommand(message: String): ChatControlOutcome {
        val companion = artex
            ?: return ChatControlOutcome.failed("ARTEX command", "ARTEX is not connected. Open StrongStools and sign in to your ARTEX instance first.")
        val trimmed = message.trim()
        if (trimmed.isEmpty()) {
            return ChatControlOutcome.failed("ARTEX command", "Give a message to send to the ARTEX agent.")
        }
        return try {
            val result = companion.send(trimmed)
            when {
                result.answered -> ChatControlOutcome.ok("ARTEX command", result.reply!!)
                result.mode == "llm" -> ChatControlOutcome.ok(
                    "ARTEX command",
                    "ARTEX accepted the message and its agent is working on it. This is not an answer yet.",
                )
                else -> ChatControlOutcome.ok(
                    "ARTEX command",
                    "ARTEX accepted the message (status ${result.status}). This is not an answer yet.",
                )
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ChatControlOutcome.failed("ARTEX command", error.message ?: "ARTEX could not be reached")
        }
    }

    override suspend fun artexControl(taskId: String, action: String): ChatControlOutcome {
        val companion = artex
            ?: return ChatControlOutcome.failed("ARTEX task control", "ARTEX is not connected. Open StrongStools and sign in to your ARTEX instance first.")
        val selected = when (action) {
            "pause" -> com.meshlit.artex.ArtexAction.PAUSE
            "resume" -> com.meshlit.artex.ArtexAction.RESUME
            "resume_planning" -> com.meshlit.artex.ArtexAction.RESUME_PLANNING
            else -> return ChatControlOutcome.failed("ARTEX task control", "Say pause, resume or resume_planning.")
        }
        return try {
            companion.control(taskId, selected)
            ChatControlOutcome.ok("ARTEX task control", "${selected.label} sent for task $taskId.")
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            ChatControlOutcome.failed("ARTEX task control", error.message ?: "ARTEX could not be reached")
        }
    }

    /**
     * The host part of an address, used to decide whether cleartext
     * HTTP is acceptable for it.
     */
    private fun hostOf(address: String): String {
        val withoutScheme = address.substringAfter("://", address)
        val withoutPath = withoutScheme.substringBefore('/').substringBefore('?')
        if (withoutPath.startsWith("[")) return withoutPath.substringBefore(']').removePrefix("[")
        return withoutPath.substringBefore(':')
    }

    /** The name of the loaded model, for the hybrid group's label. */
    private fun loadedModelName(): String {
        val id = loadedModelId() ?: return "On-device model"
        return library.models.value.firstOrNull { it.id == id }?.name ?: id
    }
}
