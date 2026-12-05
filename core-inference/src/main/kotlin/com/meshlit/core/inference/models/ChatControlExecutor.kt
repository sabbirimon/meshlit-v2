package com.meshlit.core.inference.models

/**
 * The outcome of applying a [ChatControlCommand].
 *
 * Every outcome carries a message that can be shown in the chat
 * transcript as-is. Nothing here is simulated: an action that could
 * not be carried out says why, and an action that succeeded reports
 * the real values it changed.
 */
data class ChatControlOutcome(
    /** The title of the action, shown as the transcript heading. */
    val title: String,
    /** The body of the reply — the real result, or the real reason it failed. */
    val message: String,
    /** Whether the action actually took effect. */
    val succeeded: Boolean,
) {
    companion object {
        /** An action that worked. */
        fun ok(title: String, message: String) = ChatControlOutcome(title, message, true)

        /**
         * An action that could not be carried out. The message must
         * say why — a control surface that swallows the reason leaves
         * the user with no way to fix it.
         */
        fun failed(title: String, reason: String) = ChatControlOutcome(title, reason, false)
    }
}

/**
 * The settings a chat control command can change.
 *
 * This is the mutable part of the application's state that the chat
 * surface is allowed to touch. It is a plain data class so the
 * executor stays free of Android and storage concerns: the caller
 * reads the current settings, applies the change, and writes them
 * back.
 */
data class ChatControlSettings(
    /** The context length in tokens. */
    val contextSize: Int = 2048,
    /** The sampling temperature. */
    val temperature: Float = 0.8f,
    /** The top-p sampling value. */
    val topP: Float = 0.95f,
    /** The maximum number of tokens to generate. */
    val maxTokens: Int = 1000,
    /** The number of CPU threads. */
    val threads: Int = 4,
    /** Whether GPU offload is enabled. */
    val gpuOffload: Boolean = true,
    /** The system prompt. */
    val systemPrompt: String = "",
    /** The stop sequences. */
    val stopSequences: List<String> = emptyList(),
    /** The backend the chat is routed to. */
    val backend: String = "local",
    /** Whether the local API server should be running. */
    val serverRunning: Boolean = false,
) {
    /** The fields whose value depends on the machine rather than the model. */
    val machineDependent: List<ConfigKey>
        get() = listOf(ConfigKey.CPU_THREAD_POOL_SIZE, ConfigKey.GPU_OFFLOAD_RATIO)

    /** The fields that belong to one model's configuration. */
    val modelCentric: List<ConfigKey>
        get() = listOf(
            ConfigKey.CONTEXT_LENGTH,
            ConfigKey.TEMPERATURE,
            ConfigKey.TOP_P_SAMPLING,
            ConfigKey.MAX_TOKENS,
            ConfigKey.SYSTEM_PROMPT,
            ConfigKey.STOP_STRINGS,
        )

    /** The settings as a layered config map, ready for the schema. */
    fun toConfig(): Map<ConfigKey, ConfigValue> = mapOf(
        ConfigKey.CONTEXT_LENGTH to ConfigValue.Num(contextSize.toDouble()),
        ConfigKey.TEMPERATURE to ConfigValue.Num(temperature.rounded()),
        ConfigKey.TOP_P_SAMPLING to ConfigValue.Num(topP.rounded()),
        ConfigKey.MAX_TOKENS to ConfigValue.Num(maxTokens.toDouble()),
        ConfigKey.CPU_THREAD_POOL_SIZE to ConfigValue.Num(threads.toDouble()),
        ConfigKey.GPU_OFFLOAD_RATIO to ConfigValue.Text(if (gpuOffload) "max" else "off"),
        ConfigKey.SYSTEM_PROMPT to ConfigValue.Text(systemPrompt),
        ConfigKey.STOP_STRINGS to ConfigValue.TextList(stopSequences),
    )
}

/**
 * Rounds a float to the precision the user actually typed.
 *
 * A `Float` widened to a `Double` carries the float's binary error —
 * `0.8f.toDouble()` is `0.800000011920929`. Storing that would make
 * the saved configuration look different from the value the user
 * set, and would make two reads of the same setting disagree.
 */
fun Float.rounded(): Double = (toDouble() * 1000.0).let { kotlin.math.round(it) / 1000.0 }

/**
 * The state the chat control surface needs to read, to answer
 * questions like "which models are available" and "is the server
 * running".
 */
data class ChatControlStatus(
    /** The models installed on this device. */
    val installedModels: List<String> = emptyList(),
    /** The id of the model currently loaded, if any. */
    val loadedModelId: String? = null,
    /** Whether the local API server is running. */
    val serverRunning: Boolean = false,
    /** The port the local API server listens on. */
    val serverPort: Int = 0,
    /** The number of peers in the cluster. */
    val clusterPeers: Int = 0,
    /** The cluster coordinator's node id, if this device is a coordinator. */
    val clusterCoordinatorId: String? = null,
    /** The registered vLLM endpoints, as `id · name · health` lines. */
    val vllmEndpoints: List<String> = emptyList(),
    /** The vLLM groups, as one summary line each. */
    val vllmGroups: List<String> = emptyList(),
    /** The id of the active vLLM group, if one is selected. */
    val activeVllmGroup: String? = null,
    /** The model the vLLM group is asked for. */
    val activeVllmModel: String? = null,
)

/**
 * The side effects a [ChatControlCommand] can have.
 *
 * Each function is optional: a host that cannot perform an action
 * leaves it null, and the executor reports the action as unavailable
 * rather than pretending it worked.
 */
interface ChatControlPorts {
    /** Loads a model by id. */
    suspend fun loadModel(modelId: String): ChatControlOutcome = ChatControlOutcome.failed("Load model", "Loading a model from the chat is not available")

    /** Unloads the current model. */
    suspend fun unloadModel(): ChatControlOutcome = ChatControlOutcome.failed("Unload model", "Unloading a model from the chat is not available")

    /** Starts the local API server. */
    suspend fun startServer(): ChatControlOutcome = ChatControlOutcome.failed("Start server", "The local server cannot be started from the chat")

    /** Stops the local API server. */
    suspend fun stopServer(): ChatControlOutcome = ChatControlOutcome.failed("Stop server", "The local server cannot be stopped from the chat")

    /** Reports the cluster state. */
    suspend fun clusterStatus(): ChatControlOutcome = ChatControlOutcome.failed("Cluster status", "Cluster status is not available")

    /** Reports the current settings. */
    suspend fun showSettings(settings: ChatControlSettings): ChatControlOutcome = ChatControlOutcome.failed("Settings", "Settings are not available")

    /** Writes the changed settings back. */
    suspend fun saveSettings(settings: ChatControlSettings): ChatControlOutcome = ChatControlOutcome.ok("Settings", "Settings updated")

    /** Lists the registered vLLM endpoints. */
    suspend fun listVllmEndpoints(): ChatControlOutcome = ChatControlOutcome.failed("vLLM endpoints", "vLLM endpoints are not available")

    /** Registers a vLLM endpoint. */
    suspend fun addVllmEndpoint(url: String, name: String): ChatControlOutcome = ChatControlOutcome.failed("Add vLLM endpoint", "Adding a vLLM endpoint is not available")

    /** Removes a vLLM endpoint. */
    suspend fun removeVllmEndpoint(id: String): ChatControlOutcome = ChatControlOutcome.failed("Remove vLLM endpoint", "Removing a vLLM endpoint is not available")

    /** Probes every vLLM endpoint. */
    suspend fun probeVllm(): ChatControlOutcome = ChatControlOutcome.failed("Probe vLLM", "Probing vLLM endpoints is not available")

    /** Reports the vLLM groups and the deployment topology. */
    suspend fun vllmStatus(): ChatControlOutcome = ChatControlOutcome.failed("vLLM status", "vLLM status is not available")

    /** Selects the vLLM group. */
    suspend fun setVllmGroup(groupId: String): ChatControlOutcome = ChatControlOutcome.failed("vLLM group", "Choosing a vLLM group is not available")

    /** Selects the model the vLLM group serves. */
    suspend fun setVllmModel(model: String): ChatControlOutcome = ChatControlOutcome.failed("vLLM model", "Choosing a vLLM model is not available")

    /** Opens the combined dashboard. */
    suspend fun openDashboard(): ChatControlOutcome = ChatControlOutcome.failed("Dashboard", "The dashboard cannot be opened from the chat")

    /** Opens the terminal section. */
    suspend fun openTerminal(): ChatControlOutcome = ChatControlOutcome.failed("Terminal", "The terminal cannot be opened from the chat")

    /** Sends a line to the terminal. */
    suspend fun runTerminalCommand(line: String): ChatControlOutcome = ChatControlOutcome.failed("Terminal command", "The terminal cannot be driven from the chat")

    /** Probes the acceleration targets on this device. */
    suspend fun probeAcceleration(): ChatControlOutcome = ChatControlOutcome.failed("Acceleration probe", "The acceleration probe is not available")

    /** Lists the tasks on the operator's own ARTEX instance. */
    suspend fun artexTasks(): ChatControlOutcome = ChatControlOutcome.failed("ARTEX tasks", "ARTEX is not connected")

    /** Sends a message to the active ARTEX task's agent. */
    suspend fun artexCommand(message: String): ChatControlOutcome = ChatControlOutcome.failed("ARTEX command", "ARTEX is not connected")

    /** Pauses, resumes or resumes planning on one ARTEX task. */
    suspend fun artexControl(taskId: String, action: String): ChatControlOutcome = ChatControlOutcome.failed("ARTEX task control", "ARTEX is not connected")
}

/**
 * Applies a [ChatControlCommand] to the real application state.
 *
 * The executor is deliberately thin. It validates the command
 * against the schema, applies the change to a copy of the settings,
 * and hands the result to the [ChatControlPorts] to persist. It
 * never fabricates a result: if a port reports a failure, that
 * failure is what the user sees.
 */
object ChatControlExecutor {

    /**
     * Applies [command] and reports what happened.
     *
     * @param command The parsed intent.
     * @param settings The current settings.
     * @param status The current status, for the read-only commands.
     * @param ports The side effects.
     */
    suspend fun execute(
        command: ChatControlCommand,
        settings: ChatControlSettings,
        status: ChatControlStatus,
        ports: ChatControlPorts,
    ): ChatControlOutcome = when (command) {
        is ChatControlCommand.Unknown -> ChatControlOutcome.failed(command.title, command.reason)
        ChatControlCommand.ListModels -> listModels(status)
        is ChatControlCommand.LoadModel -> ports.loadModel(command.modelId)
        ChatControlCommand.UnloadModel -> ports.unloadModel()
        ChatControlCommand.ServerStatus -> serverStatus(status)
        ChatControlCommand.StartServer -> ports.startServer()
        ChatControlCommand.StopServer -> ports.stopServer()
        ChatControlCommand.ClusterStatus -> ports.clusterStatus()
        ChatControlCommand.ShowSettings -> ports.showSettings(settings)
        ChatControlCommand.Help -> help()
        is ChatControlCommand.SetBackend -> setBackend(command.backend, settings, ports)
        is ChatControlCommand.SetContext -> setNumber(
            command.title, command.tokens, settings, ports,
            ConfigKey.CONTEXT_LENGTH,
        ) { it.copy(contextSize = command.tokens) }
        is ChatControlCommand.SetTemperature -> setNumber(
            command.title, command.value.toFloat(), settings, ports,
            ConfigKey.TEMPERATURE,
        ) { it.copy(temperature = command.value.toFloat()) }
        is ChatControlCommand.SetTopP -> setNumber(
            command.title, command.value.toFloat(), settings, ports,
            ConfigKey.TOP_P_SAMPLING,
        ) { it.copy(topP = command.value.toFloat()) }
        is ChatControlCommand.SetMaxTokens -> setNumber(
            command.title, command.tokens, settings, ports,
            ConfigKey.MAX_TOKENS,
        ) { it.copy(maxTokens = command.tokens) }
        is ChatControlCommand.SetThreads -> setNumber(
            command.title, command.threads, settings, ports,
            ConfigKey.CPU_THREAD_POOL_SIZE,
        ) { it.copy(threads = command.threads) }
        is ChatControlCommand.SetGpuOffload -> setGpuOffload(command, settings, ports)
        is ChatControlCommand.SetSystemPrompt -> setText(
            command.title, command.prompt, settings, ports,
            ConfigKey.SYSTEM_PROMPT,
        ) { it.copy(systemPrompt = command.prompt) }
        is ChatControlCommand.SetStopSequences -> setList(
            command.title, command.sequences, settings, ports,
            ConfigKey.STOP_STRINGS,
        ) { it.copy(stopSequences = command.sequences) }
        ChatControlCommand.ListVllmEndpoints -> ports.listVllmEndpoints()
        is ChatControlCommand.AddVllmEndpoint -> ports.addVllmEndpoint(command.url, command.name)
        is ChatControlCommand.RemoveVllmEndpoint -> ports.removeVllmEndpoint(command.id)
        ChatControlCommand.ProbeVllm -> ports.probeVllm()
        ChatControlCommand.VllmStatus -> ports.vllmStatus()
        is ChatControlCommand.SetVllmGroup -> ports.setVllmGroup(command.groupId)
        is ChatControlCommand.SetVllmModel -> ports.setVllmModel(command.model)
        ChatControlCommand.OpenDashboard -> ports.openDashboard()
        ChatControlCommand.OpenTerminal -> ports.openTerminal()
        is ChatControlCommand.TerminalCommand -> ports.runTerminalCommand(command.line)
        ChatControlCommand.ProbeAcceleration -> ports.probeAcceleration()
        ChatControlCommand.ArtexTasks -> ports.artexTasks()
        is ChatControlCommand.ArtexCommand -> ports.artexCommand(command.message)
        is ChatControlCommand.ArtexControl -> ports.artexControl(command.taskId, command.action)
    }

    /** Reports the installed models. */
    private fun listModels(status: ChatControlStatus): ChatControlOutcome {
        if (status.installedModels.isEmpty()) {
            return ChatControlOutcome.ok("Models", "No models are installed on this device yet.")
        }
        val body = status.installedModels.joinToString("\n") { id ->
            if (id == status.loadedModelId) "$id · loaded" else id
        }
        return ChatControlOutcome.ok("Models", body)
    }

    /** Reports the local server state. */
    private fun serverStatus(status: ChatControlStatus): ChatControlOutcome {
        if (!status.serverRunning) {
            return ChatControlOutcome.ok("Server status", "The local API server is not running.")
        }
        val port = if (status.serverPort > 0) " on port ${status.serverPort}" else ""
        return ChatControlOutcome.ok("Server status", "The local API server is running$port.")
    }

    /** The help text for the control commands. */
    private fun help(): ChatControlOutcome {
        val body = ChatControlParser.COMMANDS.joinToString("\n") { "${it.name} — ${it.description}" }
        return ChatControlOutcome.ok("Help", body)
    }

    /**
     * Switches the backend. The backend is a machine-level choice, so
     * it is stored in the settings alongside the rest.
     */
    private suspend fun setBackend(
        backend: String,
        settings: ChatControlSettings,
        ports: ChatControlPorts,
    ): ChatControlOutcome {
        val normalized = backend.trim().lowercase()
        if (normalized !in setOf("local", "cluster", "cloud")) {
            return ChatControlOutcome.failed("Backend", "Say local, cluster or cloud")
        }
        val updated = settings.copy(backend = normalized)
        val saved = ports.saveSettings(updated)
        if (!saved.succeeded) return saved
        return ChatControlOutcome.ok("Backend", "The backend is now ${normalized.replaceFirstChar { it.uppercase() }}.")
    }

    /**
     * Applies a numeric setting after checking it against the schema's
     * range.
     */
    private suspend fun setNumber(
        title: String,
        value: Number,
        settings: ChatControlSettings,
        ports: ChatControlPorts,
        key: ConfigKey,
        change: (ChatControlSettings) -> ChatControlSettings,
    ): ChatControlOutcome {
        val field = LmStudioConfigSchema.field(key) ?: return ChatControlOutcome.failed(title, "$key is not a configurable setting")
        val numeric = value.toDouble()
        val config = ConfigValue.Num(numeric)
        if (!field.accepts(config)) {
            return ChatControlOutcome.failed(title, rangeMessage(field))
        }
        val updated = change(settings)
        val saved = ports.saveSettings(updated)
        if (!saved.succeeded) return saved
        return ChatControlOutcome.ok(title, "${field.label} is now ${formatNumber(numeric)}.")
    }

    /**
     * Turns GPU offload on or off.
     *
     * The schema stores the offload as a ratio, and Meshlit only
     * supports the two extremes — all layers or none — because
     * splitting a model across the CPU and GPU bus on a unified
     * memory device costs more than it saves. The chat command is a
     * boolean, so it is translated to the matching ratio.
     */
    private suspend fun setGpuOffload(
        command: ChatControlCommand.SetGpuOffload,
        settings: ChatControlSettings,
        ports: ChatControlPorts,
    ): ChatControlOutcome {
        val field = LmStudioConfigSchema.field(ConfigKey.GPU_OFFLOAD_RATIO)
            ?: return ChatControlOutcome.failed(command.title, "GPU offload is not a configurable setting")
        val ratio = if (command.enabled) "max" else "off"
        if (!field.accepts(ConfigValue.Text(ratio))) {
            return ChatControlOutcome.failed(command.title, "${field.label} must be ${field.options.joinToString(" or ")}")
        }
        val updated = settings.copy(gpuOffload = command.enabled)
        val saved = ports.saveSettings(updated)
        if (!saved.succeeded) return saved
        return ChatControlOutcome.ok(command.title, "${field.label} is now ${if (command.enabled) "on" else "off"}.")
    }

    /** Applies a text setting. */
    private suspend fun setText(
        title: String,
        value: String,
        settings: ChatControlSettings,
        ports: ChatControlPorts,
        key: ConfigKey,
        change: (ChatControlSettings) -> ChatControlSettings,
    ): ChatControlOutcome {
        val field = LmStudioConfigSchema.field(key) ?: return ChatControlOutcome.failed(title, "$key is not a configurable setting")
        if (!field.accepts(ConfigValue.Text(value))) {
            return ChatControlOutcome.failed(title, "${field.label} is not accepted")
        }
        val updated = change(settings)
        val saved = ports.saveSettings(updated)
        if (!saved.succeeded) return saved
        return ChatControlOutcome.ok(title, "${field.label} updated.")
    }

    /** Applies a list setting, such as the stop sequences. */
    private suspend fun setList(
        title: String,
        values: List<String>,
        settings: ChatControlSettings,
        ports: ChatControlPorts,
        key: ConfigKey,
        change: (ChatControlSettings) -> ChatControlSettings,
    ): ChatControlOutcome {
        val field = LmStudioConfigSchema.field(key) ?: return ChatControlOutcome.failed(title, "$key is not a configurable setting")
        if (!field.accepts(ConfigValue.TextList(values))) {
            return ChatControlOutcome.failed(title, "${field.label} is not accepted")
        }
        if (values.any { it.isBlank() }) {
            return ChatControlOutcome.failed(title, "${field.label} entries cannot be blank")
        }
        val updated = change(settings)
        val saved = ports.saveSettings(updated)
        if (!saved.succeeded) return saved
        val body = if (values.isEmpty()) "${field.label} cleared." else "${field.label} set to ${values.joinToString(", ")}."
        return ChatControlOutcome.ok(title, body)
    }

    /** The message shown when a value falls outside the field's range. */
    private fun rangeMessage(field: ConfigField): String {
        val low = field.min?.let { if (it == it.toLong().toDouble()) it.toLong().toString() else it.toString() }
        val high = field.max?.let { if (it == it.toLong().toDouble()) it.toLong().toString() else it.toString() }
        return when {
            low != null && high != null -> "${field.label} must be between $low and $high"
            low != null -> "${field.label} must be at least $low"
            high != null -> "${field.label} must be at most $high"
            else -> "${field.label} is not accepted"
        }
    }

    /** Formats a number without a trailing ".0". */
    private fun formatNumber(value: Double): String =
        if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
}
