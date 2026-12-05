package com.meshlit.core.inference.models

/**
 * A control action the chat surface can carry out.
 *
 * The chat composer is the primary control surface for Meshlit: the
 * user should be able to load a model, change the context length,
 * start the local server or inspect the cluster by asking in the
 * chat, without navigating to a settings screen.
 *
 * An action is the *intent* — it says what should happen. The chat
 * controller decides how, and reports whether it succeeded. That
 * split keeps the parsing logic pure and testable, and keeps the
 * action surface free of any UI or Android dependency.
 */
sealed class ChatControlCommand {

    /** A short label for the action, shown in the chat transcript. */
    abstract val title: String

    /** Lists the available models. */
    data object ListModels : ChatControlCommand() {
        override val title: String get() = "Models"
    }

    /** Loads a model by id. */
    data class LoadModel(val modelId: String) : ChatControlCommand() {
        override val title: String get() = "Load model"
    }

    /** Unloads the current model. */
    data object UnloadModel : ChatControlCommand() {
        override val title: String get() = "Unload model"
    }

    /** Sets the context length in tokens. */
    data class SetContext(val tokens: Int) : ChatControlCommand() {
        override val title: String get() = "Context length"
    }

    /** Sets the sampling temperature. */
    data class SetTemperature(val value: Double) : ChatControlCommand() {
        override val title: String get() = "Temperature"
    }

    /** Sets the top-p sampling value. */
    data class SetTopP(val value: Double) : ChatControlCommand() {
        override val title: String get() = "Top P"
    }

    /** Sets the maximum number of tokens to generate. */
    data class SetMaxTokens(val tokens: Int) : ChatControlCommand() {
        override val title: String get() = "Max tokens"
    }

    /** Sets the number of CPU threads. */
    data class SetThreads(val threads: Int) : ChatControlCommand() {
        override val title: String get() = "CPU threads"
    }

    /** Turns GPU offload on or off. */
    data class SetGpuOffload(val enabled: Boolean) : ChatControlCommand() {
        override val title: String get() = "GPU offload"
    }

    /** Sets the system prompt. */
    data class SetSystemPrompt(val prompt: String) : ChatControlCommand() {
        override val title: String get() = "System prompt"
    }

    /** Sets the stop sequences. */
    data class SetStopSequences(val sequences: List<String>) : ChatControlCommand() {
        override val title: String get() = "Stop sequences"
    }

    /** Reports the local API server status. */
    data object ServerStatus : ChatControlCommand() {
        override val title: String get() = "Server status"
    }

    /** Starts the local API server. */
    data object StartServer : ChatControlCommand() {
        override val title: String get() = "Start server"
    }

    /** Stops the local API server. */
    data object StopServer : ChatControlCommand() {
        override val title: String get() = "Stop server"
    }

    /** Reports the cluster state. */
    data object ClusterStatus : ChatControlCommand() {
        override val title: String get() = "Cluster status"
    }

    /** Switches the inference backend between local and cloud. */
    data class SetBackend(val backend: String) : ChatControlCommand() {
        override val title: String get() = "Backend"
    }

    /** Lists the registered vLLM endpoints. */
    data object ListVllmEndpoints : ChatControlCommand() {
        override val title: String get() = "vLLM endpoints"
    }

    /** Adds a vLLM endpoint by URL. */
    data class AddVllmEndpoint(val url: String, val name: String = "") : ChatControlCommand() {
        override val title: String get() = "Add vLLM endpoint"
    }

    /** Removes a vLLM endpoint by id. */
    data class RemoveVllmEndpoint(val id: String) : ChatControlCommand() {
        override val title: String get() = "Remove vLLM endpoint"
    }

    /** Probes every vLLM endpoint and reports the health. */
    data object ProbeVllm : ChatControlCommand() {
        override val title: String get() = "Probe vLLM"
    }

    /** Lists the vLLM groups and the deployment topology. */
    data object VllmStatus : ChatControlCommand() {
        override val title: String get() = "vLLM status"
    }

    /** Selects the vLLM group the chat routes through. */
    data class SetVllmGroup(val groupId: String) : ChatControlCommand() {
        override val title: String get() = "vLLM group"
    }

    /** Selects the model the chat asks the vLLM group for. */
    data class SetVllmModel(val model: String) : ChatControlCommand() {
        override val title: String get() = "vLLM model"
    }

    /** Opens the combined dashboard. */
    data object OpenDashboard : ChatControlCommand() {
        override val title: String get() = "Dashboard"
    }

    /** Opens the terminal section. */
    data object OpenTerminal : ChatControlCommand() {
        override val title: String get() = "Terminal"
    }

    /** Sends a line to the terminal. */
    data class TerminalCommand(val line: String) : ChatControlCommand() {
        override val title: String get() = "Terminal command"
    }

    /** Reports the acceleration targets this device actually has. */
    data object ProbeAcceleration : ChatControlCommand() {
        override val title: String get() = "Acceleration probe"
    }

    /** Lists the tasks on the operator's own ARTEX instance. */
    data object ArtexTasks : ChatControlCommand() {
        override val title: String get() = "ARTEX tasks"
    }

    /** Sends a message to the active ARTEX task's agent. */
    data class ArtexCommand(val message: String) : ChatControlCommand() {
        override val title: String get() = "ARTEX command"
    }

    /** Pauses, resumes or resumes planning on one ARTEX task. */
    data class ArtexControl(val taskId: String, val action: String) : ChatControlCommand() {
        override val title: String get() = "ARTEX task control"
    }

    /** Shows the current settings. */
    data object ShowSettings : ChatControlCommand() {
        override val title: String get() = "Settings"
    }

    /** Shows the help for the control commands. */
    data object Help : ChatControlCommand() {
        override val title: String get() = "Help"
    }

    /** The action could not be understood. */
    data class Unknown(val input: String, val reason: String) : ChatControlCommand() {
        override val title: String get() = "Unrecognised command"
    }
}
