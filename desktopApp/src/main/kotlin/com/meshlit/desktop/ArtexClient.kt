package com.meshlit.desktop

import kotlinx.serialization.json.*
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * A client for an ARTEX instance the operator runs themselves.
 *
 * ARTEX (https://github.com/BaaRai/ARTEX) is an AGPL-3.0 autonomous
 * penetration-testing platform. Meshlit does not vendor its code, its
 * dashboard or its assets: it talks to the operator's own ARTEX server over
 * ARTEX's documented HTTP API. That keeps Meshlit's Apache-2.0 tree free of
 * AGPL-derived source, and it keeps ARTEX responsible for its own sandbox,
 * approval gates and tool execution.
 *
 * The operator still has to run ARTEX and complete its own one-time setup.
 * Meshlit never creates an ARTEX account, never stores the ARTEX admin
 * password, and never bypasses ARTEX's setup token.
 */
internal class ArtexClient private constructor(
    private val base: URI,
    private val token: String
) : AutoCloseable {
    /**
     * ARTEX serves its API over plain HTTP on loopback by default. A remote
     * ARTEX must be reached over HTTPS, exactly like every other remote host
     * Meshlit talks to.
     */
    val loopback: Boolean get() = base.host in setOf("127.0.0.1", "localhost", "::1", "[::1]")

    private val http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()

    private fun request(path: String): HttpRequest.Builder =
        HttpRequest.newBuilder(base.resolve(path))
            .timeout(Duration.ofSeconds(30))
            .header("Accept", "application/json")
            .header("Authorization", "Bearer $token")

    private fun send(builder: HttpRequest.Builder): JsonObject {
        val response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
        val body = response.body()
        if (response.statusCode() == 401 || response.statusCode() == 403)
            throw ArtexFailure("unauthorised", "ARTEX rejected the session token. Sign in again.")
        if (response.statusCode() !in 200..299)
            throw ArtexFailure("http", "ARTEX returned HTTP ${response.statusCode()}.")
        require(body.length <= 1048576) { "ARTEX response exceeds 1 MiB." }
        return if (body.isBlank()) JsonObject(emptyMap()) else boundedJson(body)
    }

    private fun sendText(builder: HttpRequest.Builder): String {
        val response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
        val body = response.body()
        if (response.statusCode() == 401 || response.statusCode() == 403)
            throw ArtexFailure("unauthorised", "ARTEX rejected the session token. Sign in again.")
        if (response.statusCode() !in 200..299)
            throw ArtexFailure("http", "ARTEX returned HTTP ${response.statusCode()}: ${body.take(200)}")
        return body.take(262144)
    }

    /** The public health probe. It succeeds whether or not ARTEX is set up. */
    fun health(): JsonObject = send(request("/api/health").GET())

    /** Whether ARTEX has an admin password set. `false` means /setup is still pending. */
    fun authStatus(): Boolean =
        send(request("/api/auth/status").GET())["initialized"]?.jsonPrimitive?.booleanOrNull ?: false

    /**
     * Signs in with the ARTEX admin account and returns the session token.
     *
     * ARTEX's admin username is the fixed string "ARTEX". The password is the
     * one the operator chose during ARTEX's own setup. Meshlit passes it once,
     * for this call, and does not keep it.
     */
    fun login(password: String): String {
        require(password.isNotEmpty() && password.length <= 512) { "Enter the ARTEX admin password." }
        val payload = buildJsonObject {
            put("username", "ARTEX")
            put("password", password)
        }.toString()
        val body = sendText(request("/api/auth/login")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload)))
        val token = boundedJson(body)["token"]?.jsonPrimitive?.contentOrNull
        require(!token.isNullOrBlank()) { "ARTEX did not return a session token." }
        return token
    }

    /** The task list plus the id of the active task. */
    fun tasks(): ArtexTasks {
        val root = send(request("/api/tasks").GET())
        val tasks = root["tasks"]?.jsonArray ?: JsonArray(emptyList())
        val parsed = tasks.map { entry -> entry.jsonObject.let { task ->
            ArtexTask(
                id = task["id"]?.jsonPrimitive?.content ?: "",
                name = task["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                description = task["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                goal = task["goal"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                status = task["status"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                findings = task["findings"]?.jsonObject?.entries
                    ?.joinToString(", ") { (severity, count) -> "$severity $count" }?.takeIf { it.isNotBlank() }.orEmpty(),
                inputTokens = task["tokens"]?.jsonObject?.get("input_tokens")?.jsonPrimitive?.longOrNull ?: 0L,
                outputTokens = task["tokens"]?.jsonObject?.get("output_tokens")?.jsonPrimitive?.longOrNull ?: 0L
            )
        } }
        return ArtexTasks(parsed, root["active"]?.jsonPrimitive?.contentOrNull.orEmpty())
    }

    /**
     * Sends a message to the active task's main agent.
     *
     * ARTEX answers either immediately with a rule reply (HTTP 200) or by
     * accepting the turn for the agent to work on (HTTP 202). Meshlit reports
     * which happened rather than pretending a full answer arrived.
     */
    fun chat(message: String, taskId: String? = null): ArtexChatResult {
        require(message.isNotBlank() && message.length <= 65536) { "The message is empty or too long." }
        val payload = buildJsonObject { put("message", message.trim()) }.toString()
        val path = if (taskId.isNullOrBlank()) "/api/chat" else "/api/chat?task=${UriBuilder.encode(taskId)}"
        val body = sendText(request(path)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload)))
        val root = boundedJson(body)
        return ArtexChatResult(
            reply = root["reply"]?.jsonPrimitive?.contentOrNull,
            mode = root["mode"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            status = root["status"]?.jsonPrimitive?.contentOrNull.orEmpty()
        )
    }

    /** Pauses, resumes or resumes planning on one task. */
    fun control(taskId: String, action: ArtexControl): JsonObject {
        require(taskId.isNotBlank() && taskId.length <= 256) { "Invalid task id." }
        val payload = buildJsonObject { put("action", action.wire) }.toString()
        return send(request("/api/tasks/${UriBuilder.encode(taskId)}/control")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload)))
    }

    /**
     * Creates a task.
     *
     * ARTEX runs its own target gate and sandbox. Meshlit passes the goal the
     * operator typed and nothing else: it does not widen ARTEX's scope, add
     * intercept rules or supply credentials.
     */
    fun createTask(name: String, description: String, goal: String): JsonObject {
        require(name.length <= 200 && description.length <= 8192 && goal.length <= 8192)
        require(goal.isNotBlank()) { "A goal is required." }
        val payload = buildJsonObject {
            put("name", name.trim()); put("description", description.trim()); put("goal", goal.trim())
        }.toString()
        return send(request("/api/tasks")
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload)))
    }

    /** The finding list, as ARTEX recorded it. */
    fun findings(): String = sendText(request("/api/exploration/findings").GET())

    override fun close() { http.shutdownNow() }

    companion object {
        /**
         * Parses an ARTEX base address.
         *
         * Loopback may use plain HTTP, matching ARTEX's own default. Anything
         * else must be HTTPS, because the session token and every message
         * would otherwise cross the network in clear text.
         */
        fun parse(text: String): ArtexBase {
            require(text.length in 1..2048 && text.none { it.isWhitespace() || it.isISOControl() }) {
                "Enter an ARTEX address, for example http://127.0.0.1:8787."
            }
            val uri = URI(text.trim())
            require(uri.host != null && uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null) {
                "The ARTEX address must be a plain http or https URL."
            }
            require(uri.port == -1 || uri.port in 1..65535)
            val loopback = uri.host in setOf("127.0.0.1", "localhost", "::1", "[::1]")
            require(uri.scheme == "https" || (uri.scheme == "http" && loopback)) {
                "A remote ARTEX must use HTTPS. Only a loopback ARTEX may use plain HTTP."
            }
            val path = uri.rawPath.orEmpty().trimEnd('/')
            require(path.isEmpty() || path == "/api" || path == "/api/") { "Use the ARTEX base address, without /api." }
            val normalised = URI(uri.scheme, null, uri.host, uri.port, "", null, null)
            return ArtexBase(normalised, loopback)
        }

        fun open(base: ArtexBase, token: String): ArtexClient {
            require(token.isNotBlank() && token.length <= 8192 && token.none { it.isISOControl() })
            return ArtexClient(base.uri, token)
        }
    }
}

internal data class ArtexBase(val uri: URI, val loopback: Boolean)

/** One ARTEX task, as reported by its own API. */
internal data class ArtexTask(
    val id: String,
    val name: String,
    val description: String,
    val goal: String,
    val status: String,
    val findings: String,
    val inputTokens: Long,
    val outputTokens: Long
)

internal data class ArtexTasks(val tasks: List<ArtexTask>, val activeTaskId: String)

/**
 * The outcome of a chat turn.
 *
 * ARTEX either replies inline (`mode` = "rule") or accepts the turn for its
 * agent to work on (`mode` = "llm", HTTP 202). Meshlit reports the accepted
 * case as accepted, not as an answer.
 */
internal data class ArtexChatResult(
    val reply: String?,
    val mode: String,
    val status: String
) {
    val answered: Boolean get() = !reply.isNullOrBlank()
}

/** The task controls ARTEX accepts. */
internal enum class ArtexControl(val wire: String, val label: String) {
    PAUSE("pause", "Pause"),
    RESUME("resume", "Resume"),
    RESUME_PLANNING("resume_planning", "Resume planning")
}

/** An ARTEX request that did not succeed. The message says what happened. */
internal class ArtexFailure(val code: String, message: String) : Exception(message)

/** Percent-encodes a value for use in a query string or path segment. */
internal object UriBuilder {
    fun encode(value: String): String = java.net.URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")
}
