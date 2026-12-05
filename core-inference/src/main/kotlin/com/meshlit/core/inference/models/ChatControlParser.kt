package com.meshlit.core.inference.models

/**
 * Turns text typed into the chat composer into a [ChatControlCommand].
 *
 * Two forms are recognised:
 *
 *  - **Slash commands** — `/context 8192`. These are exact and
 *    deterministic. They always win over natural language, because a
 *    user who typed a slash command meant it literally.
 *  - **Natural language** — "use 16k context", "make it faster",
 *    "turn on the server". These are matched against a set of
 *    patterns. They are deliberately conservative: a phrase is only
 *    treated as a control action when it matches clearly, because
 *    misreading a normal question as a command would be far worse
 *    than not offering the shortcut.
 *
 * The parser is pure. It never touches settings, storage or the UI —
 * it only reports what was asked for. The chat controller applies it
 * and reports the outcome.
 */
object ChatControlParser {

    /** The slash commands the composer offers, with their help text. */
    val COMMANDS: List<CommandHelp> = listOf(
        CommandHelp("/models", "List the models available on this device"),
        CommandHelp("/load", "Load a model — /load <model id>"),
        CommandHelp("/unload", "Unload the current model"),
        CommandHelp("/context", "Set the context length — /context 8192"),
        CommandHelp("/temp", "Set the temperature — /temp 0.7"),
        CommandHelp("/top-p", "Set the top-p sampling value — /top-p 0.9"),
        CommandHelp("/max-tokens", "Set the response length — /max-tokens 1000"),
        CommandHelp("/threads", "Set the CPU thread count — /threads 4"),
        CommandHelp("/gpu", "Turn GPU offload on or off — /gpu on"),
        CommandHelp("/system", "Set the system prompt — /system <text>"),
        CommandHelp("/stop-seq", "Set the stop sequences — /stop-seq END,STOP"),
        CommandHelp("/server", "Show the local API server status"),
        CommandHelp("/server-start", "Start the local API server"),
        CommandHelp("/server-stop", "Stop the local API server"),
        CommandHelp("/cluster", "Show the cluster state"),
        CommandHelp("/backend", "Switch backend — /backend local|cloud"),
        CommandHelp("/vllm", "Show the vLLM endpoints, groups and health"),
        CommandHelp("/vllm-endpoints", "List the registered vLLM endpoints"),
        CommandHelp("/vllm-add", "Add a vLLM endpoint — /vllm-add http://10.0.2.2:8000"),
        CommandHelp("/vllm-remove", "Remove a vLLM endpoint — /vllm-remove <id>"),
        CommandHelp("/vllm-probe", "Probe every vLLM endpoint and report the health"),
        CommandHelp("/vllm-group", "Choose the vLLM group — /vllm-group <group id>"),
        CommandHelp("/vllm-model", "Choose the model the vLLM group serves — /vllm-model <model>"),
        CommandHelp("/dashboard", "Open the combined dashboard"),
        CommandHelp("/terminal", "Open the terminal section"),
        CommandHelp("/run", "Send a line to the terminal — /run ls -la"),
        CommandHelp("/accelerate", "Probe the acceleration targets on this device"),
        CommandHelp("/artex", "Show the tasks on your ARTEX instance"),
        CommandHelp("/artex-send", "Send a message to the ARTEX agent — /artex-send <message>"),
        CommandHelp("/artex-pause", "Pause an ARTEX task — /artex-pause <task id>"),
        CommandHelp("/artex-resume", "Resume an ARTEX task — /artex-resume <task id>"),
        CommandHelp("/settings", "Show the current settings"),
        CommandHelp("/help", "List these commands"),
    )

    /** The help text for one slash command. */
    data class CommandHelp(val name: String, val description: String)

    /**
     * Parses composer input.
     *
     * @param input The raw text the user typed.
     * @param knownModelIds The model ids that exist, so a load
     *   command can be resolved without a round trip. When a name is
     *   not in the list the command is still produced, with the name
     *   as given, so the caller can report it as unknown.
     */
    fun parse(input: String, knownModelIds: List<String> = emptyList()): ChatControlCommand? {
        val text = input.trim()
        if (text.isEmpty()) return null

        if (text.startsWith("/")) return parseSlash(text)
        return parseNatural(text, knownModelIds)
    }

    /** Whether the input is a slash command the parser recognises. */
    fun isControlInput(input: String): Boolean {
        val text = input.trim()
        if (!text.startsWith("/")) return false
        val name = text.substring(1).substringBefore(' ').lowercase()
        return COMMANDS.any { it.name.removePrefix("/") == name } || name == "help"
    }

    /** Parses a slash command. */
    private fun parseSlash(text: String): ChatControlCommand {
        val body = text.removePrefix("/")
        val name = body.substringBefore(' ').trim().lowercase()
        val argument = body.substringAfter(' ', "").trim()

        return when (name) {
            "models", "model" -> ChatControlCommand.ListModels
            "load" -> {
                if (argument.isBlank()) {
                    ChatControlCommand.Unknown(text, "Give a model to load — for example /load qwen3-4b")
                } else {
                    ChatControlCommand.LoadModel(argument)
                }
            }
            "unload" -> ChatControlCommand.UnloadModel
            "context" -> parseContext(argument, text)
            "temp", "temperature" -> parseTemperature(argument, text)
            "top-p", "topp" -> parseTopP(argument, text)
            "max-tokens", "maxtokens" -> parseMaxTokens(argument, text)
            "threads", "thread" -> parseThreads(argument, text)
            "gpu" -> parseGpu(argument, text)
            "system" -> {
                if (argument.isBlank()) {
                    ChatControlCommand.Unknown(text, "Give the system prompt text")
                } else {
                    ChatControlCommand.SetSystemPrompt(argument)
                }
            }
            "stop-seq", "stopseq", "stop" -> ChatControlCommand.SetStopSequences(
                argument.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            )
            "server" -> ChatControlCommand.ServerStatus
            "server-start", "serverstart" -> ChatControlCommand.StartServer
            "server-stop", "serverstop" -> ChatControlCommand.StopServer
            "cluster" -> ChatControlCommand.ClusterStatus
            "backend" -> parseBackend(argument, text)
            "vllm" -> ChatControlCommand.VllmStatus
            "vllm-endpoints", "vllm-endpoint", "vllms" -> ChatControlCommand.ListVllmEndpoints
            "vllm-add" -> {
                if (argument.isBlank()) {
                    ChatControlCommand.Unknown(text, "Give the vLLM server address — for example /vllm-add http://10.0.2.2:8000")
                } else {
                    parseVllmAdd(argument, text)
                }
            }
            "vllm-remove" -> {
                if (argument.isBlank()) {
                    ChatControlCommand.Unknown(text, "Give the endpoint id to remove")
                } else {
                    ChatControlCommand.RemoveVllmEndpoint(argument)
                }
            }
            "vllm-probe" -> ChatControlCommand.ProbeVllm
            "vllm-group" -> {
                if (argument.isBlank()) {
                    ChatControlCommand.Unknown(text, "Give the group id — run /vllm to see the groups")
                } else {
                    ChatControlCommand.SetVllmGroup(argument)
                }
            }
            "vllm-model" -> {
                if (argument.isBlank()) {
                    ChatControlCommand.Unknown(text, "Give the model name — run /vllm to see the models")
                } else {
                    ChatControlCommand.SetVllmModel(argument)
                }
            }
            "dashboard", "dash" -> ChatControlCommand.OpenDashboard
            "terminal", "term" -> ChatControlCommand.OpenTerminal
            "run", "sh" -> {
                if (argument.isBlank()) {
                    ChatControlCommand.Unknown(text, "Give the command to run in the terminal")
                } else {
                    ChatControlCommand.TerminalCommand(argument)
                }
            }
            "accelerate", "accel", "probe-accel" -> ChatControlCommand.ProbeAcceleration
            "artex" -> ChatControlCommand.ArtexTasks
            "artex-send", "artex-cmd" -> {
                if (argument.isBlank()) {
                    ChatControlCommand.Unknown(text, "Give a message to send to the ARTEX agent")
                } else {
                    ChatControlCommand.ArtexCommand(argument)
                }
            }
            "artex-pause" -> parseArtexControl(argument, text, "pause")
            "artex-resume" -> parseArtexControl(argument, text, "resume")
            "artex-resume-planning" -> parseArtexControl(argument, text, "resume_planning")
            "settings", "config" -> ChatControlCommand.ShowSettings
            "help", "?" -> ChatControlCommand.Help
            else -> ChatControlCommand.Unknown(text, "Unknown command /$name")
        }
    }

    /**
     * Parses the argument of `/vllm-add`.
     *
     * The argument is a URL, optionally followed by a display name.
     * A URL never contains a space, so the first whitespace-separated
     * token is the address and whatever follows is the name.
     */
    private fun parseVllmAdd(argument: String, text: String): ChatControlCommand {
        val trimmed = argument.trim()
        val url = trimmed.substringBefore(' ').trim()
        val name = trimmed.substringAfter(' ', "").trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return ChatControlCommand.Unknown(
                text,
                "Give the vLLM server address — for example /vllm-add http://10.0.2.2:8000",
            )
        }
        return ChatControlCommand.AddVllmEndpoint(url, name)
    }

    /**
     * Parses the argument of an ARTEX task-control command.
     *
     * The argument is the task id, optionally followed by free text. A task
     * id never contains whitespace, so the first token is the id.
     */
    private fun parseArtexControl(argument: String, text: String, action: String): ChatControlCommand {
        val taskId = argument.trim().substringBefore(' ').trim()
        if (taskId.isBlank()) {
            return ChatControlCommand.Unknown(text, "Give the ARTEX task id — run /artex to see the tasks")
        }
        return ChatControlCommand.ArtexControl(taskId, action)
    }

    /**
     * Parses a context length, accepting `8192`, `8k`, `16K` and
     * `4096 tokens`.
     */
    private fun parseContext(argument: String, text: String): ChatControlCommand {
        val tokens = parseTokenCount(argument)
            ?: return ChatControlCommand.Unknown(text, "Give a context length — for example /context 8192")
        if (tokens !in GgufMemoryModel.MIN_CONTEXT..GgufMemoryModel.MAX_CONTEXT) {
            return ChatControlCommand.Unknown(
                text,
                "Context must be between ${GgufMemoryModel.MIN_CONTEXT} and ${GgufMemoryModel.MAX_CONTEXT} tokens",
            )
        }
        return ChatControlCommand.SetContext(tokens)
    }

    private fun parseTemperature(argument: String, text: String): ChatControlCommand {
        val value = argument.toDoubleOrNull()
            ?: return ChatControlCommand.Unknown(text, "Give a temperature — for example /temp 0.7")
        if (value !in 0.0..2.0) {
            return ChatControlCommand.Unknown(text, "Temperature must be between 0.0 and 2.0")
        }
        return ChatControlCommand.SetTemperature(value)
    }

    private fun parseTopP(argument: String, text: String): ChatControlCommand {
        val value = argument.toDoubleOrNull()
            ?: return ChatControlCommand.Unknown(text, "Give a top-p value — for example /top-p 0.9")
        if (value !in 0.0..1.0) {
            return ChatControlCommand.Unknown(text, "Top P must be between 0.0 and 1.0")
        }
        return ChatControlCommand.SetTopP(value)
    }

    private fun parseMaxTokens(argument: String, text: String): ChatControlCommand {
        val tokens = parseTokenCount(argument)
            ?: return ChatControlCommand.Unknown(text, "Give a token count — for example /max-tokens 1000")
        if (tokens !in 1..8192) {
            return ChatControlCommand.Unknown(text, "Max tokens must be between 1 and 8192")
        }
        return ChatControlCommand.SetMaxTokens(tokens)
    }

    private fun parseThreads(argument: String, text: String): ChatControlCommand {
        val threads = argument.toIntOrNull()
            ?: return ChatControlCommand.Unknown(text, "Give a thread count — for example /threads 4")
        if (threads !in 1..8) {
            return ChatControlCommand.Unknown(text, "Threads must be between 1 and 8")
        }
        return ChatControlCommand.SetThreads(threads)
    }

    private fun parseGpu(argument: String, text: String): ChatControlCommand {
        return when (argument.trim().lowercase()) {
            "on", "true", "yes", "enable", "enabled", "1" -> ChatControlCommand.SetGpuOffload(true)
            "off", "false", "no", "disable", "disabled", "0" -> ChatControlCommand.SetGpuOffload(false)
            else -> ChatControlCommand.Unknown(text, "Say on or off — for example /gpu on")
        }
    }

    private fun parseBackend(argument: String, text: String): ChatControlCommand {
        return when (argument.trim().lowercase()) {
            "local", "on-device", "device" -> ChatControlCommand.SetBackend("local")
            "cloud", "online", "remote" -> ChatControlCommand.SetBackend("cloud")
            "cluster" -> ChatControlCommand.SetBackend("cluster")
            else -> ChatControlCommand.Unknown(text, "Say local, cluster or cloud")
        }
    }

    /**
     * Parses a token count that may be written as a plain number, in
     * thousands (`8k`), or with a unit (`8192 tokens`).
     */
    fun parseTokenCount(argument: String): Int? {
        val text = argument.trim().lowercase()
        if (text.isEmpty()) return null
        val match = Regex("^([0-9]+)\\s*([kkm])?\\s*(tokens?)?$").find(text) ?: return null
        val number = match.groupValues[1].toLongOrNull() ?: return null
        val multiplier = when (match.groupValues[2]) {
            "k" -> 1_000L
            "m" -> 1_000_000L
            else -> 1L
        }
        val total = number * multiplier
        if (total <= 0L || total > Int.MAX_VALUE.toLong()) return null
        return total.toInt()
    }

    /**
     * Matches natural language against the control intents.
     *
     * The patterns are ordered from most specific to least, so
     * "start the server" is not swallowed by a broader "server"
     * pattern.
     */
    private fun parseNatural(text: String, knownModelIds: List<String>): ChatControlCommand? {
        val lower = text.lowercase().trim()

        // Help.
        if (lower in setOf("help", "what can you do", "list commands", "commands")) {
            return ChatControlCommand.Help
        }

        // Settings display.
        if (lower.matches(Regex("(show |display |what are |what's |current )?(my |the )?(settings|config|configuration)\\s*\\??"))) {
            return ChatControlCommand.ShowSettings
        }

        // Server control.
        if (Regex("\\b(start|begin|run|turn on)\\b.*\\b(server|api server|local server)\\b").containsMatchIn(lower)) {
            return ChatControlCommand.StartServer
        }
        if (Regex("\\b(stop|halt|kill|turn off|disable)\\b.*\\b(server|api server|local server)\\b").containsMatchIn(lower)) {
            return ChatControlCommand.StopServer
        }
        if (Regex("\\b(server|api server|local server)\\b.*\\b(status|state|running|info)\\b").containsMatchIn(lower) ||
            lower in setOf("server", "server status", "is the server running")
        ) {
            return ChatControlCommand.ServerStatus
        }

        // Cluster status.
        if (Regex("\\bcluster\\b.*\\b(status|state|info|peers|workers|members)\\b").containsMatchIn(lower) ||
            lower in setOf("cluster", "cluster status", "how are the phones")
        ) {
            return ChatControlCommand.ClusterStatus
        }

        // Model listing.
        if (Regex("\\b(list|show|what|which)\\b.*\\bmodels?\\b").containsMatchIn(lower) &&
            !Regex("\\b(load|unload|switch)\\b").containsMatchIn(lower)
        ) {
            return ChatControlCommand.ListModels
        }

        // Context length.
        Regex("\\b(context|context length|context window|window)\\b").containsMatchIn(lower).let { mentionsContext ->
            val number = Regex("\\b([0-9]+)\\s*([kKmM])?\\b").find(lower)
            if (mentionsContext && number != null) {
                val tokens = parseTokenCount(number.value)
                if (tokens != null) {
                    if (tokens in GgufMemoryModel.MIN_CONTEXT..GgufMemoryModel.MAX_CONTEXT) {
                        return ChatControlCommand.SetContext(tokens)
                    }
                    return ChatControlCommand.Unknown(
                        text,
                        "Context must be between ${GgufMemoryModel.MIN_CONTEXT} and ${GgufMemoryModel.MAX_CONTEXT} tokens",
                    )
                }
            }
            if (mentionsContext && Regex("\\b(show|display|what|how much|current)\\b").containsMatchIn(lower)) {
                return ChatControlCommand.ShowSettings
            }
        }

        // Temperature.
        if (Regex("\\btemperature\\b").containsMatchIn(lower)) {
            val value = Regex("\\b([0-9]*\\.?[0-9]+)\\b").find(lower)?.groupValues?.get(1)?.toDoubleOrNull()
            if (value != null && value in 0.0..2.0) return ChatControlCommand.SetTemperature(value)
            if (Regex("\\b(show|display|what|current)\\b").containsMatchIn(lower)) return ChatControlCommand.ShowSettings
        }

        // Top-p.
        if (Regex("\\btop[- ]?p\\b").containsMatchIn(lower)) {
            val value = Regex("\\b([0-9]*\\.?[0-9]+)\\b").find(lower)?.groupValues?.get(1)?.toDoubleOrNull()
            if (value != null && value in 0.0..1.0) return ChatControlCommand.SetTopP(value)
        }

        // Max tokens.
        if (Regex("\\b(max tokens|maximum tokens|response length|token limit)\\b").containsMatchIn(lower)) {
            val count = Regex("\\b([0-9]+)\\s*([kKmM])?\\b").find(lower)
            val tokens = count?.value?.let { parseTokenCount(it) }
            if (tokens != null && tokens in 1..8192) return ChatControlCommand.SetMaxTokens(tokens)
        }

        // Threads.
        if (Regex("\\bthreads?\\b").containsMatchIn(lower)) {
            val count = Regex("\\b([0-9]+)\\b").find(lower)?.groupValues?.get(1)?.toIntOrNull()
            if (count != null && count in 1..8) return ChatControlCommand.SetThreads(count)
        }

        // GPU offload.
        if (Regex("\\bgpu\\b|\\bhardware acceleration\\b").containsMatchIn(lower)) {
            if (Regex("\\b(off|disable|disable it|turn off|stop using|no)\\b").containsMatchIn(lower)) {
                return ChatControlCommand.SetGpuOffload(false)
            }
            if (Regex("\\b(on|enable|turn on|use it|yes|start using)\\b").containsMatchIn(lower)) {
                return ChatControlCommand.SetGpuOffload(true)
            }
            // A bare mention of the GPU — "tell me about gpu acceleration" —
            // is a question, not a request to change the setting.
        }

        // Backend switching.
        if (Regex("\\b(switch to|use|switch to the|run on)\\b.*\\b(cloud|online|remote)\\b").containsMatchIn(lower)) {
            return ChatControlCommand.SetBackend("cloud")
        }
        if (Regex("\\b(switch to|use|run on)\\b.*\\b(local|on-device|on device)\\b").containsMatchIn(lower)) {
            return ChatControlCommand.SetBackend("local")
        }

        // vLLM. These are checked before the generic model commands,
        // because "vllm" names the deployment and not a model.
        if (Regex("\\bvllm\\b").containsMatchIn(lower)) {
            if (Regex("\\b(probe|ping|check|health|reach)\\b").containsMatchIn(lower)) {
                return ChatControlCommand.ProbeVllm
            }
            if (Regex("\\b(add|register|connect)\\b").containsMatchIn(lower)) {
                val url = Regex("https?://[^\\s]+").find(lower)?.value
                if (url != null) return ChatControlCommand.AddVllmEndpoint(url)
                return ChatControlCommand.Unknown(text, "Give the vLLM server address — for example http://10.0.2.2:8000")
            }
            if (Regex("\\b(remove|delete|drop|forget)\\b").containsMatchIn(lower)) {
                val id = Regex("\\b([A-Za-z0-9_-]{1,80})\\b").find(lower.removePrefix("remove").removePrefix("delete"))?.groupValues?.get(1)
                if (id != null) return ChatControlCommand.RemoveVllmEndpoint(id)
                return ChatControlCommand.Unknown(text, "Give the endpoint id to remove")
            }
            if (Regex("\\b(endpoints?|servers?)\\b").containsMatchIn(lower)) {
                return ChatControlCommand.ListVllmEndpoints
            }
            return ChatControlCommand.VllmStatus
        }

        // The dashboard and the terminal.
        if (Regex("\\b(open|show|go to|bring up)\\b.*\\bdashboard\\b").containsMatchIn(lower) ||
            lower in setOf("dashboard", "open the dashboard", "show the dashboard")) {
            return ChatControlCommand.OpenDashboard
        }
        if (Regex("\\b(open|show|go to|bring up)\\b.*\\bterminal\\b").containsMatchIn(lower) ||
            lower in setOf("terminal", "open the terminal", "show the terminal")) {
            return ChatControlCommand.OpenTerminal
        }
        if (Regex("^\\s*(run|exec|execute)\\s+").containsMatchIn(lower)) {
            val line = lower.substringAfter("run").substringAfter("exec").substringAfter("execute").trim()
            if (line.isNotEmpty()) return ChatControlCommand.TerminalCommand(line)
        }

        // The acceleration probe.
        if (Regex("\\b(probe|check|detect)\\b.*\\b(gpu|accelerator|acceleration|cuda|rocm|metal)\\b").containsMatchIn(lower)) {
            return ChatControlCommand.ProbeAcceleration
        }

        // ARTEX. The commands are explicit, because an ARTEX command
        // reaches a real platform that may execute tools against a
        // target. A vague sentence must not be read as one.
        if (Regex("\\bartex\\b").containsMatchIn(lower)) {
            if (Regex("\\b(pause|stop the task|halt)\\b").containsMatchIn(lower)) {
                val id = Regex("\\b([A-Za-z0-9_-]{1,80})\\b").find(lower.substringAfter("pause"))?.groupValues?.get(1)
                return if (id != null) ChatControlCommand.ArtexControl(id, "pause")
                else ChatControlCommand.Unknown(text, "Give the ARTEX task id — run /artex to see the tasks")
            }
            if (Regex("\\b(resume|continue)\\b").containsMatchIn(lower)) {
                val id = Regex("\\b([A-Za-z0-9_-]{1,80})\\b").find(lower.substringAfter("resume"))?.groupValues?.get(1)
                return if (id != null) ChatControlCommand.ArtexControl(id, "resume")
                else ChatControlCommand.Unknown(text, "Give the ARTEX task id — run /artex to see the tasks")
            }
            if (Regex("\\b(send|tell|ask|instruct)\\b").containsMatchIn(lower)) {
                val message = text.trim().substringAfter("artex", "").trim().removePrefix("send").trim()
                    .removePrefix("tell").trim().removePrefix("ask").trim()
                return if (message.isNotBlank()) ChatControlCommand.ArtexCommand(message)
                else ChatControlCommand.Unknown(text, "Give a message to send to the ARTEX agent")
            }
            return ChatControlCommand.ArtexTasks
        }

        // Unload.
        if (Regex("\\bunload\\b|\\bfree the memory\\b|\\brelease the model\\b").containsMatchIn(lower)) {
            return ChatControlCommand.UnloadModel
        }

        // Load a model, by an exact id or by a name that matches one.
        if (Regex("\\b(load|use|switch to|activate|start)\\b.*\\bmodel\\b").containsMatchIn(lower)) {
            val named = knownModelIds.firstOrNull { id ->
                lower.contains(id, ignoreCase = true)
            }
            if (named != null) return ChatControlCommand.LoadModel(named)
            val quoted = Regex("[\"']([^\"']+)[\"']").find(lower)?.groupValues?.get(1)
            if (!quoted.isNullOrBlank()) return ChatControlCommand.LoadModel(quoted)
        }

        return null
    }
}
