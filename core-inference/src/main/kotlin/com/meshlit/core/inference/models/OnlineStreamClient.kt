package com.meshlit.core.inference.models

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * A streaming cloud request.
 *
 * [OnlineModelClient] only offers a buffered [OnlineModelClient.generate],
 * which cannot be cancelled once the provider starts writing the
 * response, and which shows nothing until the whole answer has
 * arrived. This client streams instead, so a long answer appears as
 * it is produced and a cancelled request stops costing money
 * immediately.
 */
data class OnlineStreamRequest(
    val messages: List<OnlineMessage>,
    val system: String = "",
    val maxTokens: Int = 1024,
    val temperature: Float = 0.7f,
    /** Stop sequences, applied to the decoded text of every protocol. */
    val stopSequences: List<String> = emptyList(),
)

/**
 * The result of a completed stream.
 *
 * [text] is the text after the stop sequences were applied, and
 * [stoppedEarly] says whether a stop sequence cut the answer short.
 */
data class OnlineStreamResult(
    val text: String,
    val inputTokens: Long?,
    val outputTokens: Long?,
    val stoppedEarly: Boolean,
    val matchedStop: String?,
)

/**
 * Streams a completion from a cloud provider.
 *
 * Each provider encodes its stream differently, so the deltas are
 * decoded per protocol here rather than leaking into the caller:
 *
 *  - **OpenAI and OpenAI-compatible** send `data: {...}` frames whose
 *    `choices[0].delta.content` holds the text.
 *  - **Anthropic** sends `content_block_delta` events whose
 *    `delta.text` holds the text.
 *  - **Gemini** sends `data: {...}` frames whose
 *    `candidates[0].content.parts[].text` holds the text.
 *
 * Stop sequences are applied by [StopSequenceFilter] on the decoded
 * text, which means they work identically on every protocol and catch
 * a sequence that straddles two deltas.
 */
class OnlineStreamClient(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .callTimeout(300, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .build(),
    /**
     * Replaces the host the request is sent to, keeping the path.
     *
     * This exists so the protocol handling can be exercised against a
     * local test server without weakening the HTTPS rule the profile
     * validation enforces. It is never set in production.
     */
    private val transportBaseUrl: String? = null,
) {

    /**
     * Streams a completion, invoking [onDelta] for each piece of
     * text that should be shown to the user.
     *
     * The stream is cancelled as soon as the collecting coroutine is
     * cancelled, which closes the HTTP connection.
     */
    suspend fun stream(
        profile: OnlineProfile,
        token: String,
        request: OnlineStreamRequest,
        onDelta: suspend (String) -> Unit,
    ): OnlineStreamResult = withContext(Dispatchers.IO) {
        profile.validate()
        require(profile.enabled) { "Enable the selected online profile first" }
        require(request.messages.isNotEmpty() && request.messages.size <= 41 && request.messages.all { it.role in setOf("user", "assistant") })
        require(request.messages.sumOf { it.text.length } + request.system.length <= 96000)
        require(request.maxTokens in 1..2048 && request.temperature.isFinite() && request.temperature in 0f..2f)

        val call = client.newCall(buildRequest(profile, token, request))
        val cancellation = launch(Dispatchers.IO) { try { awaitCancellation() } finally { call.cancel() } }
        try {
            call.execute().use { response ->
                check(response.isSuccessful) { "Provider HTTP ${response.code}; check API credentials, model availability, region, quota and billing" }
                val body = response.body ?: error("Empty provider response")
                val source = body.source()
                val filter = StopSequenceFilter(request.stopSequences)
                val collected = StringBuilder()
                var inputTokens: Long? = null
                var outputTokens: Long? = null

                while (!source.exhausted()) {
                    currentCoroutineContext().ensureActive()
                    val line = source.readUtf8LineStrict(64 * 1024) ?: break
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    // OpenAI-style streams end with an explicit sentinel.
                    // Anthropic and Gemini simply close the connection.
                    if (data == "[DONE]") break

                    val frame = runCatching { Json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue

                    // A provider-side error frame ends the stream.
                    frame["error"]?.let { error ->
                        val message = error.jsonObject["message"]?.jsonPrimitive?.contentOrNull ?: "Provider stream error"
                        error(message)
                    }

                    val delta = decodeDelta(profile, frame)
                    if (!delta.isNullOrEmpty()) {
                        collected.append(delta)
                        val emit = filter.add(delta)
                        if (emit.isNotEmpty()) onDelta(emit)
                        if (filter.stopped) break
                    }

                    readUsage(profile, frame)?.let { usage ->
                        // Anthropic splits the counters across two events,
                        // so a null never overwrites a value already seen.
                        if (usage.first != null) inputTokens = usage.first
                        if (usage.second != null) outputTokens = usage.second
                    }
                }

                if (!filter.stopped) {
                    val tail = filter.flush()
                    if (tail.isNotEmpty()) onDelta(tail)
                }

                if (collected.isEmpty() && !filter.stopped) {
                    error("Provider returned no text; check safety, token budget and model modality")
                }

                OnlineStreamResult(
                    text = filter.emittedText(),
                    inputTokens = inputTokens,
                    outputTokens = outputTokens,
                    stoppedEarly = filter.stopped,
                    matchedStop = filter.matchedStop,
                )
            }
        } finally {
            cancellation.cancel()
        }
    }

    /** Builds the provider-specific request. */
    private fun buildRequest(
        profile: OnlineProfile,
        token: String,
        request: OnlineStreamRequest,
    ): Request {
        require(!profile.requiresApiKey || token.isNotBlank() && token.length <= 4096 && token.none { it.isWhitespace() }) { "Save an API key first" }
        val payload = buildJsonObject {
            when (profile.protocol) {
                OnlineProtocol.GEMINI -> {
                    put(
                        "contents",
                        buildJsonArray {
                            messages(request).forEach { message ->
                                add(
                                    buildJsonObject {
                                        put("role", if (message.role == "assistant") "model" else "user")
                                        put("parts", buildJsonArray { add(buildJsonObject { put("text", message.text) }) })
                                    },
                                )
                            }
                        },
                    )
                    if (request.system.isNotBlank()) {
                        put("systemInstruction", buildJsonObject { put("parts", buildJsonArray { add(buildJsonObject { put("text", request.system) }) }) })
                    }
                    put(
                        "generationConfig",
                        buildJsonObject {
                            put("maxOutputTokens", request.maxTokens)
                            if (profile.sendTemperature) put("temperature", request.temperature)
                            if (request.stopSequences.isNotEmpty()) {
                                put("stopSequences", buildJsonArray { request.stopSequences.forEach { add(it) } })
                            }
                        },
                    )
                }
                else -> {
                    put("model", profile.model)
                    put(if (profile.protocol == OnlineProtocol.OPENAI) "max_completion_tokens" else "max_tokens", request.maxTokens)
                    if (profile.sendTemperature) put("temperature", request.temperature)
                    if (profile.protocol == OnlineProtocol.ANTHROPIC && request.system.isNotBlank()) put("system", request.system)
                    put(
                        "messages",
                        buildJsonArray {
                            if (request.system.isNotBlank() && profile.protocol != OnlineProtocol.ANTHROPIC) {
                                add(buildJsonObject { put("role", "system"); put("content", request.system) })
                            }
                            messages(request).forEach { message ->
                                add(buildJsonObject { put("role", message.role); put("content", message.text) })
                            }
                        },
                    )
                    if (request.stopSequences.isNotEmpty()) {
                        put("stop", buildJsonArray { request.stopSequences.forEach { add(it) } })
                    }
                    put("stream", true)
                }
            }
        }

        val path = when (profile.protocol) {
            OnlineProtocol.ANTHROPIC -> "messages"
            OnlineProtocol.GEMINI -> {
                require(profile.model.matches(Regex("[A-Za-z0-9_.-]+")))
                "models/${profile.model}:streamGenerateContent?alt=sse"
            }
            else -> "chat/completions"
        }

        val base = transportBaseUrl ?: profile.endpoint.trimEnd('/')
        val url = (base.trimEnd('/') + "/" + path).toHttpUrl()
        return Request.Builder().url(url).apply {
            if (profile.requiresApiKey) {
                when (profile.protocol) {
                    OnlineProtocol.ANTHROPIC -> { header("x-api-key", token); header("anthropic-version", "2023-06-01") }
                    OnlineProtocol.GEMINI -> header("x-goog-api-key", token)
                    else -> header("Authorization", "Bearer $token")
                }
            }
            header("Accept", "text/event-stream")
        }.post(payload.toString().toRequestBody("application/json".toMediaType())).build()
    }

    /** The messages, with the system prompt already folded in for Gemini. */
    private fun messages(request: OnlineStreamRequest): List<OnlineMessage> = request.messages

    /**
     * Decodes the text delta of one SSE frame.
     *
     * Returns null when the frame carries no text — for example an
     * Anthropic `message_start` or `content_block_stop` event, or an
     * OpenAI frame that only carries the finish reason.
     */
    private fun decodeDelta(profile: OnlineProfile, frame: JsonObject): String? =
        when (profile.protocol) {
            OnlineProtocol.ANTHROPIC -> frame["delta"]?.jsonObject?.get("text")?.jsonPrimitive?.contentOrNull
            OnlineProtocol.GEMINI -> frame["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("content")?.jsonObject?.get("parts")?.jsonArray
                ?.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }
                ?.joinToString("")
            else -> frame["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("delta")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
        }

    /**
     * Reads the usage counters from a frame, when the provider sends
     * them. Returns null when the frame carries no usage.
     *
     * Anthropic reports the prompt cost inside the `message` object of
     * its `message_start` event and the completion cost at the top
     * level of its `message_delta` event, so both are checked.
     */
    private fun readUsage(profile: OnlineProfile, frame: JsonObject): Pair<Long?, Long?>? {
        val usage = frame["usage"]?.jsonObject
            ?: frame["usageMetadata"]?.jsonObject
            ?: frame["message"]?.jsonObject?.get("usage")?.jsonObject
            ?: return null
        fun count(vararg keys: String): Long? =
            keys.firstNotNullOfOrNull { usage[it]?.jsonPrimitive?.longOrNull?.takeIf { it >= 0 } }
        return count("prompt_tokens", "input_tokens", "promptTokenCount") to
            count("completion_tokens", "output_tokens", "candidatesTokenCount")
    }
}
