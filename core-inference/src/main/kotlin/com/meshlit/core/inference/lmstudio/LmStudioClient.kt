package com.meshlit.core.inference.lmstudio

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * A model as LM Studio reports it on its native API.
 *
 * LM Studio exposes two HTTP surfaces. The `/v1` one is the
 * OpenAI-compatible inference API, which is thin and does not document
 * a model-list schema. The `/api/v1` one is the native API and is
 * fully documented, with the rich metadata a model-management UI
 * needs. This class models the native shape.
 */
@Serializable
data class LmStudioModel(
    val type: String = "llm",
    val publisher: String? = null,
    val key: String? = null,
    val display_name: String? = null,
    val architecture: String? = null,
    val quantization: LmStudioQuantization? = null,
    val size_bytes: Long? = null,
    val params_string: String? = null,
    val max_context_length: Long? = null,
    val format: String? = null,
    val capabilities: LmStudioCapabilities? = null,
    val loaded_instances: List<LmStudioLoadedInstance> = emptyList(),
    val variants: List<String> = emptyList(),
    val selected_variant: String? = null,
) {
    /** The name to show the user. */
    val label: String get() = display_name ?: key ?: "Unnamed model"

    /** Whether a model instance is currently loaded on the server. */
    val isLoaded: Boolean get() = loaded_instances.isNotEmpty()

    /** The context length of the loaded instance, when there is one. */
    val loadedContextLength: Int? get() = loaded_instances.firstOrNull()?.config?.context_length

    /** Whether the model accepts images. */
    val supportsVision: Boolean get() = capabilities?.vision == true

    /** Whether the model was trained for tool use. */
    val supportsToolUse: Boolean get() = capabilities?.trained_for_tool_use == true

    /** Whether the model can produce reasoning output. */
    val supportsReasoning: Boolean get() = capabilities?.reasoning != null
}

/** The quantisation of a model. */
@Serializable
data class LmStudioQuantization(
    val name: String? = null,
    val bits_per_weight: Double? = null,
)

/** The capabilities LM Studio reports for a model. */
@Serializable
data class LmStudioCapabilities(
    val vision: Boolean? = null,
    val trained_for_tool_use: Boolean? = null,
    val reasoning: LmStudioReasoningCapability? = null,
)

/** The reasoning capability of a model. */
@Serializable
data class LmStudioReasoningCapability(
    val allowed_options: List<String> = emptyList(),
    val default: String? = null,
)

/** A loaded model instance on the server. */
@Serializable
data class LmStudioLoadedInstance(
    val id: String? = null,
    val config: LmStudioLoadConfig? = null,
)

/**
 * The load configuration of a running model instance.
 *
 * These are the values LM Studio actually applied. Reading them back
 * is how a client learns what the server decided, which may differ
 * from what was requested.
 */
@Serializable
data class LmStudioLoadConfig(
    val context_length: Int? = null,
    val eval_batch_size: Int? = null,
    val parallel: Int? = null,
    val flash_attention: Boolean? = null,
    val num_experts: Int? = null,
    val offload_kv_cache_to_gpu: Boolean? = null,
)

/** The response to a load request. */
@Serializable
data class LmStudioLoadResponse(
    val type: String? = null,
    val instance_id: String? = null,
    val load_time_seconds: Double? = null,
    val status: String? = null,
)

/** The response to an unload request. */
@Serializable
data class LmStudioUnloadResponse(
    val status: String? = null,
)

/** The status of the LM Studio server. */
@Serializable
data class LmStudioServerStatus(
    val running: Boolean = false,
    val port: Int? = null,
)

/**
 * A connection to an LM Studio server.
 *
 * The server is addressed by its base URL — `http://192.168.1.10:1234`
 * for a machine on the same network, or `http://127.0.0.1:1234` for
 * the same machine.
 *
 * Authentication is optional. LM Studio does not require a token by
 * default, but a token is used when one is supplied. The token is sent
 * as a bearer credential and never written into a URL, so it cannot
 * leak through logs or proxy caches.
 */
class LmStudioClient(
    private val baseUrl: String,
    private val apiToken: String? = null,
    private val client: OkHttpClient = defaultClient(),
) {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
        encodeDefaults = true
    }

    /** The base URL this client talks to, without a trailing slash. */
    val endpoint: String = baseUrl.trimEnd('/')

    /**
     * Builds a request.
     *
     * @param path The path below the base URL, starting with a slash.
     */
    private fun request(path: String): Request.Builder {
        val url = (endpoint + path).toHttpUrl()
        val builder = Request.Builder().url(url)
        if (!apiToken.isNullOrBlank()) {
            builder.header("Authorization", "Bearer $apiToken")
        }
        return builder
    }

    /** Lists the models the server knows about. */
    suspend fun listModels(): Result<List<LmStudioModel>> = call {
        val body = getJson("/api/v1/models")
        val array = body.jsonObject["models"]?.jsonArray ?: JsonArray(emptyList())
        array.map { json.decodeFromJsonElement(LmStudioModel.serializer(), it) }
    }

    /** Lists the model instances currently loaded on the server. */
    suspend fun listLoaded(): Result<List<LmStudioModel>> = call {
        val body = getJson("/api/v1/models")
        val array = body.jsonObject["models"]?.jsonArray ?: JsonArray(emptyList())
        array.map { json.decodeFromJsonElement(LmStudioModel.serializer(), it) }
            .filter { it.isLoaded }
    }

    /** Fetches one model by key. */
    suspend fun getModel(modelKey: String): Result<LmStudioModel> = call {
        val body = getJson("/api/v1/models/${modelKey.encodePathSegment()}")
        json.decodeFromJsonElement(LmStudioModel.serializer(), body)
    }

    /**
     * Loads a model on the server.
     *
     * @param modelKey The model to load, e.g. `qwen/qwen3-4b-2507`.
     * @param config The load configuration to apply. Null fields are
     *   left to the server's own defaults.
     */
    suspend fun load(
        modelKey: String,
        contextLength: Int? = null,
        evalBatchSize: Int? = null,
        flashAttention: Boolean? = null,
        offloadKvCacheToGpu: Boolean? = null,
        parallel: Int? = null,
        identifier: String? = null,
    ): Result<LmStudioLoadResponse> = call {
        val payload = buildJsonObject {
            put("model", modelKey)
            contextLength?.let { put("context_length", JsonPrimitive(it)) }
            evalBatchSize?.let { put("eval_batch_size", JsonPrimitive(it)) }
            flashAttention?.let { put("flash_attention", JsonPrimitive(it)) }
            offloadKvCacheToGpu?.let { put("offload_kv_cache_to_gpu", JsonPrimitive(it)) }
            parallel?.let { put("parallel", JsonPrimitive(it)) }
            identifier?.let { put("identifier", it) }
        }
        postJson("/api/v1/models/load", payload)
            .let { json.decodeFromJsonElement(LmStudioLoadResponse.serializer(), it) }
    }

    /** Unloads a model, freeing its memory. */
    suspend fun unload(modelKey: String): Result<LmStudioUnloadResponse> = call {
        val payload = buildJsonObject { put("model", modelKey) }
        postJson("/api/v1/models/unload", payload)
            .let { json.decodeFromJsonElement(LmStudioUnloadResponse.serializer(), it) }
    }

    /** The status of the local API server. */
    suspend fun serverStatus(): Result<LmStudioServerStatus> = call {
        val body = getJson("/api/v1/server/status")
        json.decodeFromJsonElement(LmStudioServerStatus.serializer(), body)
    }

    /** The models the server lists on its OpenAI-compatible endpoint. */
    suspend fun listOpenAiModels(): Result<List<String>> = call {
        val body = getJson("/v1/models")
        body.jsonObject["data"]?.jsonArray?.map {
            it.jsonObject["id"]?.jsonPrimitive?.contentOrNull.orEmpty()
        }.orEmpty()
    }

    /**
     * Sends a chat completion request.
     *
     * @param model The model identifier the server knows.
     * @param messages The conversation, as role/text pairs.
     * @param stream Whether to request a streamed response.
     * @param temperature Sampling temperature, or null for the server
     *   default.
     * @param maxTokens The response limit, or null for the server default.
     */
    suspend fun chatCompletion(
        model: String,
        messages: List<LmStudioMessage>,
        stream: Boolean = false,
        temperature: Double? = null,
        maxTokens: Int? = null,
        stop: List<String>? = null,
    ): Result<String> = call {
        val payload = buildJsonObject {
            put("model", model)
            put("messages", buildJsonArray {
                messages.forEach { message ->
                    add(buildJsonObject {
                        put("role", message.role)
                        put("content", message.text)
                    })
                }
            })
            put("stream", stream)
            temperature?.let { put("temperature", it) }
            maxTokens?.let { put("max_tokens", it) }
            stop?.takeIf { it.isNotEmpty() }?.let { list ->
                put("stop", buildJsonArray { list.forEach { add(it) } })
            }
        }
        postJson("/v1/chat/completions", payload)
            .let { it.jsonObject["choices"]?.jsonArray?.firstOrNull()
                ?.jsonObject?.get("message")?.jsonObject
                ?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty() }
    }

    /**
     * Sends a chat completion request and streams the reply.
     *
     * The stream is parsed as Server-Sent Events: each `data:` line
     * holds a JSON chunk, and the stream ends with `data: [DONE]`.
     */
    fun chatCompletionStream(
        model: String,
        messages: List<LmStudioMessage>,
        temperature: Double? = null,
        maxTokens: Int? = null,
    ): Flow<String> = flow {
        val payload = buildJsonObject {
            put("model", model)
            put("messages", buildJsonArray {
                messages.forEach { message ->
                    add(buildJsonObject {
                        put("role", message.role)
                        put("content", message.text)
                    })
                }
            })
            put("stream", true)
            temperature?.let { put("temperature", it) }
            maxTokens?.let { put("max_tokens", it) }
        }
        val request = request("/v1/chat/completions")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw LmStudioException(
                    "LM Studio returned HTTP ${response.code}",
                    statusCode = response.code,
                )
            }
            val source = response.body?.source() ?: return@use
            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                if (!line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data.isEmpty()) continue
                if (data == "[DONE]") break
                val delta = runCatching {
                    json.parseToJsonElement(data).jsonObject["choices"]?.jsonArray?.firstOrNull()
                        ?.jsonObject?.get("delta")?.jsonObject
                        ?.get("content")?.jsonPrimitive?.contentOrNull
                }.getOrNull()
                if (!delta.isNullOrEmpty()) emit(delta)
            }
        }
    }.flowOn(Dispatchers.IO)

    /** Performs a GET and parses the response as JSON. */
    private suspend fun getJson(path: String): JsonElement = withContext(Dispatchers.IO) {
        val call = client.newCall(request(path).get().build())
        val cancellation = launch(Dispatchers.IO) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            call.execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw LmStudioException(
                        "LM Studio returned HTTP ${response.code}",
                        statusCode = response.code,
                        body = body.take(500),
                    )
                }
                json.parseToJsonElement(body.ifBlank { "{}" })
            }
        } finally {
            cancellation.cancel()
        }
    }

    /** Performs a POST with a JSON body and parses the response as JSON. */
    private suspend fun postJson(path: String, payload: JsonObject): JsonElement = withContext(Dispatchers.IO) {
        val call = client.newCall(
            request(path).post(payload.toString().toRequestBody(JSON_MEDIA_TYPE)).build()
        )
        val cancellation = launch(Dispatchers.IO) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            call.execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw LmStudioException(
                        "LM Studio returned HTTP ${response.code}",
                        statusCode = response.code,
                        body = body.take(500),
                    )
                }
                json.parseToJsonElement(body.ifBlank { "{}" })
            }
        } finally {
            cancellation.cancel()
        }
    }

    /** Runs a request and wraps any failure in a [Result]. */
    private suspend fun <T> call(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Exception) {
        Result.failure(error)
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        /**
         * The client used when none is supplied.
         *
         * Redirects are not followed: a redirect could send the API
         * token to a different host, so the request is failed instead.
         * Retries are off for the same reason — a retried request
         * would bill twice.
         */
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .callTimeout(180, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        /** Encodes a path segment so a model key is safe in a URL. */
        internal fun String.encodePathSegment(): String =
            java.net.URLEncoder.encode(this, "UTF-8").replace("+", "%20")
    }
}

/** A message in an LM Studio conversation. */
@Serializable
data class LmStudioMessage(
    val role: String,
    val text: String,
) {
    companion object {
        /** A user message. */
        fun user(text: String) = LmStudioMessage("user", text)

        /** An assistant message. */
        fun assistant(text: String) = LmStudioMessage("assistant", text)

        /** A system message. */
        fun system(text: String) = LmStudioMessage("system", text)
    }
}

/** A failure from the LM Studio server. */
class LmStudioException(
    message: String,
    val statusCode: Int? = null,
    val body: String? = null,
) : Exception(message)
