package com.meshlit.core.inference.models

import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * A vLLM server Meshlit can talk to.
 *
 * vLLM is a server-side inference stack: it loads a model into GPU
 * or accelerator memory and serves it over HTTP with an
 * OpenAI-compatible API. Meshlit does not run vLLM — a phone cannot
 * hold the weights — so a vLLM deployment is always *elsewhere*: a
 * workstation on the same LAN, a rack server, a cloud GPU, or a
 * cluster of those behind a router.
 *
 * This model is the description of such a place. It is deliberately
 * separate from [OnlineProfile], which models a *cloud provider* with
 * credentials, billing and a pricing catalog. A vLLM endpoint is a
 * thing the operator runs themselves, so it has no price, no
 * credential environment and no currency — only an address, the model
 * to serve, and how to reach it.
 *
 * ## Transport
 *
 * vLLM's default port is 8000 and its default bind address is
 * `0.0.0.0`, so a LAN deployment is plain HTTP. [allowInsecure]
 * records that this is a deliberate choice for a *private* address,
 * and the validation rules below keep a public host on HTTPS even
 * when the flag is set — an operator cannot accidentally expose an
 * inference endpoint to the internet over cleartext.
 */
@Serializable
data class VllmEndpoint(
    /** A stable id, used as the key in the endpoint registry. */
    val id: String,
    /** A human-readable name shown in the UI. */
    val name: String,
    /**
     * The base URL of the server, without a trailing `/v1` — the
     * client appends the API path itself, so both
     * `http://10.0.2.2:8000` and `http://10.0.2.2:8000/v1` work.
     */
    val endpoint: String,
    /**
     * The model id to request. vLLM can serve several models at once,
     * and advertises them on `/v1/models`; this is the one Meshlit
     * asks for. Blank means "whatever the server calls its default
     * model", which is the single-model deployment case.
     */
    val model: String = "",
    /**
     * The API key, when the server was started with `--api-key`.
     * It is never written into a URL — it travels as a bearer token.
     */
    val apiKey: String = "",
    /**
     * Whether cleartext HTTP is allowed for this endpoint.
     *
     * Only a private-network address may use it. A public host is
     * always required to use HTTPS, whatever this says.
     */
    val allowInsecure: Boolean = false,
    /**
     * Whether this endpoint is a member of the active group. An
     * endpoint that is not in the group is still reachable, it just
     * does not take part in routing.
     */
    val enabled: Boolean = true,
    /** The free-text note shown next to the endpoint in the UI. */
    val notes: String = "",
) {

    /** Whether the endpoint is reachable over plain HTTP. */
    val insecureTransport: Boolean get() = url.scheme == "http"

    /**
     * The parsed base URL, with any trailing slash removed.
     *
     * @throws IllegalArgumentException when the endpoint is not a
     *   valid URL. The property is `lazy` so that constructing an
     *   invalid endpoint does not throw before [validate] can report
     *   a helpful reason.
     */
    val url: okhttp3.HttpUrl by lazy {
        endpoint.trimEnd('/').toHttpUrl()
    }

    /**
     * The API base with the `/v1` prefix, which is where vLLM mounts
     * the OpenAI-compatible routes.
     */
    val apiBase: String get() = endpoint.trimEnd('/').let { if (it.endsWith("/v1")) it else "$it/v1" }

    /** The URL of the OpenAI-compatible models route. */
    val modelsUrl: String get() = "$apiBase/models"

    /** The URL of the chat-completions route. */
    val chatUrl: String get() = "$apiBase/chat/completions"

    /** The URL of the completions route. */
    val completionsUrl: String get() = "$apiBase/completions"

    /**
     * Validates the endpoint.
     *
     * The rules are the security boundary for a server the user runs
     * themselves:
     *
     *  - The URL must be a well-formed HTTP or HTTPS address with no
     *    embedded credentials, query string or fragment.
     *  - A public host must use HTTPS.
     *  - A private host may use HTTP, but only when [allowInsecure]
     *    says so.
     *  - An API key, when present, must look like a bearer token.
     */
    fun validate() {
        require(id.matches(Regex("[a-zA-Z0-9_-]{1,80}"))) { "Endpoint id must be 1–80 letters, digits, dashes or underscores" }
        require(name.length in 1..100) { "Endpoint name must be 1–100 characters" }
        val parsed = url
        require(parsed.host.isNotEmpty()) { "The endpoint needs a host" }
        require(parsed.username.isEmpty() && parsed.password.isEmpty()) { "Put the API key in the key field, not in the URL" }
        require(parsed.query == null && parsed.fragment == null) { "The endpoint URL must not carry a query string or fragment" }
        require(parsed.scheme == "http" || parsed.scheme == "https") { "The endpoint must be http or https" }
        if (parsed.scheme == "http") {
            require(allowInsecure) { "This endpoint uses plain HTTP. Turn on 'Allow plain HTTP' to confirm it is on a private network." }
            require(isPrivateHost(parsed.host)) { "A public host must use HTTPS. Use https:// for ${parsed.host}." }
        }
        require(model.length <= 200 && model.none { it.isWhitespace() || it == '?' || it == '#' || it == '\\' }) {
            "The model id cannot contain spaces or query characters"
        }
        require(apiKey.length <= 4096 && apiKey.none { it.isWhitespace() }) {
            "The API key cannot contain whitespace"
        }
    }

    /** The endpoint with the API key blank, safe to show in the UI. */
    fun redacted(): VllmEndpoint = if (apiKey.isEmpty()) this else copy(apiKey = "")

    companion object {
        /**
         * Whether a host is on a private network.
         *
         * The list covers the ranges a home, office or lab server
         * actually uses: RFC1918 IPv4, the IPv6 unique-local range,
         * and the loopback addresses — including `10.0.2.2`, the
         * address the Android emulator uses to reach the host
         * machine, which is the single most common way to try a local
         * vLLM during development.
         */
        fun isPrivateHost(host: String): Boolean {
            if (host.equals("localhost", ignoreCase = true)) return true
            // Strip the IPv6 bracket form OkHttp hands back.
            val address = host.removePrefix("[").removeSuffix("]")
            if (address == "::1") return true
            if (!address.contains(':')) {
                // IPv4.
                if (address.matches(Regex("127\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}"))) return true
                if (address.matches(Regex("10\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}"))) return true
                if (address.matches(Regex("192\\.168\\.\\d{1,3}\\.\\d{1,3}"))) return true
                if (address.matches(Regex("172\\.(1[6-9]|2\\d|3[01])\\.\\d{1,3}\\.\\d{1,3}"))) return true
                if (address.matches(Regex("169\\.254\\.\\d{1,3}\\.\\d{1,3}"))) return true
                return false
            }
            // IPv6 unique-local addresses: fc00::/7 covers fc.. and fd..
            return address.matches(Regex("f[cd][0-9a-f]{2}:.*", RegexOption.IGNORE_CASE))
        }
    }
}

/**
 * What a vLLM server reported about itself.
 *
 * The probe reads `/health` and `/v1/models`. Both are cheap, and
 * both are optional in vLLM's configuration — `/health` returns 200
 * while the engine is starting and 503 once it is not serving, so a
 * reachable-but-warming server is a distinct state from a dead one.
 */
@Serializable
data class VllmHealth(
    /** Whether the server answered at all. */
    val reachable: Boolean,
    /** Whether the engine is serving requests. */
    val serving: Boolean,
    /** The models the server advertises. */
    val models: List<String> = emptyList(),
    /** The server's version string, when it reported one. */
    val version: String? = null,
    /** Why the probe failed, when it did. */
    val error: String? = null,
    /** When the probe ran. */
    val observedAtMs: Long = System.currentTimeMillis(),
) {
    /** A one-line summary for the dashboard and the chat transcript. */
    fun summary(): String = when {
        !reachable -> "unreachable${error?.let { " — $it" } ?: ""}"
        !serving -> "reachable but not serving"
        else -> "serving${if (models.isNotEmpty()) " · ${models.joinToString(", ")}" else ""}"
    }
}

/**
 * A vLLM server as Meshlit sees it in the runtime.
 *
 * This is the app-facing view of an endpoint: the identity, the
 * reachability and the models. The registry that stores endpoints
 * lives in the app; the model itself is pure so it can be unit
 * tested and shared between the dashboard, the chat control surface
 * and the router.
 */
@Serializable
data class VllmPeer(
    /** The endpoint id. */
    val id: String,
    /** The endpoint name. */
    val name: String,
    /** The base URL of the server. */
    val endpoint: String,
    /** The model Meshlit requests from it. */
    val model: String,
    /** Whether the endpoint is a member of the active group. */
    val inGroup: Boolean,
    /** The last health reading. */
    val health: VllmHealth? = null,
    /**
     * The relative weight this peer carries in the group. A peer with
     * a higher weight receives more of the traffic.
     */
    val weight: Int = 1,
) {
    /** The peer as a chat-facing label. */
    fun label(): String = if (model.isBlank()) name else "$name · $model"
}
