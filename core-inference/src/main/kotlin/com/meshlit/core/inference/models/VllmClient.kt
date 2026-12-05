package com.meshlit.core.inference.models

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Talks to a vLLM server.
 *
 * vLLM exposes an OpenAI-compatible API, so the request shapes here
 * are the same ones an OpenAI provider would receive. The differences
 * from [OnlineModelClient] are the ones a self-hosted server
 * requires:
 *
 *  - **Plain HTTP on a private network.** A vLLM server on the LAN
 *    is normally reached over cleartext. The endpoint model decides
 *    whether that is allowed, and [OnlineModelClient]'s HTTPS rule
 *    does not apply here.
 *  - **No credentials by default.** A local server usually runs
 *    without `--api-key`, so a missing key is not an error.
 *  - **A health route.** `/health` distinguishes a server that is
 *    warming up from one that is down.
 *  - **Prometheus metrics.** `/metrics` exposes the queue depth,
 *    running and waiting request counts, and the token throughput —
 *    the numbers that matter when sizing a deployment.
 *
 * Every request is explicit: no redirect following, no retries, no
 * credential forwarding to another host. A user who points Meshlit
 * at a server should see exactly what happens.
 */
class VllmClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    /** A response that carries a body, plus the status code. */
    private data class Raw(val code: Int, val body: String)

    private fun builder(endpoint: VllmEndpoint, path: String): Request.Builder {
        endpoint.validate()
        val url = path.takeIf { it.startsWith("http") } ?: endpoint.endpoint.trimEnd('/') + path
        val request = Request.Builder().url(url)
        if (endpoint.apiKey.isNotBlank()) {
            request.header("Authorization", "Bearer ${endpoint.apiKey}")
        }
        return request
    }

    private suspend fun call(request: Request): Raw = withContext(Dispatchers.IO) { coroutineScope {
        val call = client.newCall(request)
        val cancellation = launch(Dispatchers.IO) { try { awaitCancellation() } finally { call.cancel() } }
        try {
            call.execute().use { response ->
                val source = response.body.source()
                source.request(MAX_BODY_BYTES + 1)
                require(source.buffer.size <= MAX_BODY_BYTES) { "The server response is too large to read" }
                Raw(response.code, source.readUtf8())
            }
        } finally { cancellation.cancel() }
    } }

    /**
     * Probes the server.
     *
     * A failure is reported, never thrown: the dashboard shows many
     * endpoints at once and one dead server must not blank the rest.
     */
    suspend fun probe(endpoint: VllmEndpoint): VllmHealth {
        return try {
            endpoint.validate()
            val health = call(builder(endpoint, "/health").get().build())
            // vLLM answers 200 once the engine is serving and 503
            // while it is still warming up.
            val serving = health.code == 200
            val models = runCatching { listModels(endpoint) }.getOrDefault(emptyList())
            VllmHealth(
                reachable = true,
                serving = serving,
                models = models,
                error = if (serving) null else "The server answered HTTP ${health.code}; the engine is not serving yet",
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            VllmHealth(
                reachable = false,
                serving = false,
                error = error.message ?: "The server could not be reached",
            )
        }
    }

    /** The models the server advertises. */
    suspend fun listModels(endpoint: VllmEndpoint): List<String> {
        val response = call(builder(endpoint, endpoint.modelsUrl).get().build())
        require(response.code == 200) { "The server answered HTTP ${response.code} for the model list" }
        val data = Json.parseToJsonElement(response.body).jsonObject
        return data["data"]?.jsonArray.orEmpty().mapNotNull { entry ->
            entry.jsonObject["id"]?.jsonPrimitive?.contentOrNull
        }.distinct()
    }

    /**
     * Runs a chat completion.
     *
     * The request is the OpenAI shape, with the extras vLLM
     * understands: `top_p`, `stop`, and the `stream` flag left off so
     * the answer arrives whole.
     */
    suspend fun chat(
        endpoint: VllmEndpoint,
        messages: List<OnlineMessage>,
        system: String = "",
        maxTokens: Int = 1024,
        temperature: Float = 0.7f,
        topP: Float = 0.95f,
        stopSequences: List<String> = emptyList(),
    ): OnlineReply {
        endpoint.validate()
        require(messages.isNotEmpty() && messages.size <= 256) { "A completion needs between 1 and 256 messages" }
        require(messages.all { it.role in setOf("user", "assistant") }) { "Only user and assistant messages are accepted" }
        require(maxTokens in 1..32768) { "Max tokens must be between 1 and 32768" }
        require(temperature.isFinite() && temperature in 0f..2f) { "Temperature must be between 0 and 2" }
        require(topP.isFinite() && topP in 0f..1f) { "Top P must be between 0 and 1" }

        val payload = buildJsonObject {
            put("model", endpoint.model.ifBlank { "default" })
            put("messages", buildJsonArray {
                if (system.isNotBlank()) add(buildJsonObject { put("role", "system"); put("content", system) })
                messages.forEach { message ->
                    add(buildJsonObject { put("role", message.role); put("content", message.text) })
                }
            })
            put("max_tokens", maxTokens)
            put("temperature", temperature)
            put("top_p", topP)
            if (stopSequences.isNotEmpty()) put("stop", buildJsonArray { stopSequences.forEach { add(it) } })
            put("stream", false)
        }
        val response = call(
            builder(endpoint, endpoint.chatUrl)
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build(),
        )
        require(response.code == 200) { "The server answered HTTP ${response.code}: ${response.body.take(300)}" }
        val data = Json.parseToJsonElement(response.body).jsonObject
        val text = data["choices"]?.jsonArray?.firstOrNull()?.jsonObject?.get("message")?.jsonObject
            ?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty()
        require(text.isNotBlank()) { "The server returned no text" }
        val usage = data["usage"] as? JsonObject
        val inputTokens = usage?.get("prompt_tokens")?.jsonPrimitive?.longOrNull
        val outputTokens = usage?.get("completion_tokens")?.jsonPrimitive?.longOrNull
        return OnlineReply(text, inputTokens, outputTokens)
    }

    /**
     * Reads the server's Prometheus metrics.
     *
     * Only the gauges Meshlit's dashboard shows are kept; the raw
     * scrape is megabytes of Python exporter output and is not worth
     * carrying around.
     */
    suspend fun metrics(endpoint: VllmEndpoint): VllmMetrics {
        val response = call(builder(endpoint, "/metrics").get().build())
        require(response.code == 200) { "The server answered HTTP ${response.code} for the metrics" }
        return VllmMetrics.parse(response.body)
    }

    companion object {
        private const val MAX_BODY_BYTES = 4L * 1024 * 1024
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
    }
}

/**
 * The numbers worth showing about a vLLM deployment.
 *
 * These come from the server's Prometheus exporter. A field that the
 * server does not export is `null` — it is never guessed, because a
 * fabricated queue depth is worse than a blank one.
 */
@kotlinx.serialization.Serializable
data class VllmMetrics(
    /** Requests currently being generated. */
    val runningRequests: Int? = null,
    /** Requests queued behind the running ones. */
    val waitingRequests: Int? = null,
    /** Requests processed since the server started. */
    val totalRequests: Long? = null,
    /** Tokens generated per second, averaged over the server's window. */
    val generationTokensPerSecond: Double? = null,
    /** The GPU or accelerator memory the engine has claimed. */
    val gpuCacheUsageBytes: Long? = null,
    /** The fraction of the KV cache in use, 0 to 1. */
    val gpuCacheUsageRatio: Double? = null,
    /** The engine's configured prefix-cache hit rate, when reported. */
    val prefixCacheHitRate: Double? = null,
) {
    /** A one-line summary for the dashboard. */
    fun summary(): String = buildString {
        append("running ${runningRequests ?: "?"}")
        append(" · waiting ${waitingRequests ?: "?"}")
        generationTokensPerSecond?.let { append(" · ${"%.1f".format(it)} tok/s") }
        gpuCacheUsageRatio?.let { append(" · KV ${"%.0f".format(it * 100)}%") }
    }

    companion object {
        /**
         * Parses a Prometheus exposition scrape.
         *
         * The exporter writes one sample per line as
         * `name{labels} value timestamp`, optionally with a `# HELP`
         * or `# TYPE` comment above it. Only the metric names
         * vLLM actually publishes are read; anything else is ignored.
         */
        fun parse(scrape: String): VllmMetrics {
            fun sample(name: String): Double? = scrape.lineSequence()
                .filter { it.isNotBlank() && !it.startsWith("#") }
                .mapNotNull { line ->
                    // A sample is `name{labels} value`. The metric name
                    // ends at the first brace or the first space, so
                    // the name is the first token of the line.
                    val fields = line.trim().split(Regex("\\s+"))
                    val head = fields.firstOrNull() ?: return@mapNotNull null
                    val metric = head.substringBefore('{')
                    if (metric != name) return@mapNotNull null
                    // A labelled series carries its value in the token
                    // after the closing brace, not the second token.
                    val value = if (head.contains('{')) {
                        line.trim().split(Regex("\\s+")).lastOrNull { it.toDoubleOrNull() != null }?.toDoubleOrNull()
                    } else {
                        fields.getOrNull(1)?.toDoubleOrNull()
                    } ?: return@mapNotNull null
                    // Only the aggregate series, not the per-model ones.
                    val label = line.substringAfter('{', "").substringBefore('}')
                    if (label.contains("model_name=")) return@mapNotNull null
                    value
                }.firstOrNull()

            return VllmMetrics(
                runningRequests = sample("vllm:num_requests_running")?.toInt(),
                waitingRequests = sample("vllm:num_requests_waiting")?.toInt(),
                totalRequests = sample("vllm:request_success_total")?.toLong(),
                generationTokensPerSecond = sample("vllm:generation_tokens_total")
                    ?: sample("vllm:avg_generation_throughput_toks_per_s"),
                gpuCacheUsageBytes = sample("vllm:gpu_cache_usage_bytes")?.toLong(),
                gpuCacheUsageRatio = sample("vllm:gpu_cache_usage_perc")?.div(100.0),
                prefixCacheHitRate = sample("vllm:gpu_prefix_cache_hit_rate"),
            )
        }
    }
}
