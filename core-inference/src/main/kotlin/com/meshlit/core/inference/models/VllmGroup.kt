package com.meshlit.core.inference.models

import kotlinx.serialization.Serializable

/**
 * How a group of vLLM endpoints is used.
 *
 * vLLM deployments come in shapes, and Meshlit has to serve all of
 * them from one chat surface:
 *
 *  - **Single** — one server, one model. The simplest case, and the
 *    one most people mean by "a vLLM box".
 *  - **Group** — several servers of the same model, which vLLM calls
 *    a data-parallel deployment. Requests are spread across them.
 *  - **Cluster** — several servers, each with a *different* model.
 *    The router picks by model name, so a chat about code can go to
 *    the coding model and a chat about prose to the writing model.
 *  - **Hybrid** — some endpoints serve a model and the device also
 *    runs its own GGUF locally. The chat can pick either.
 *
 * The last three all reduce to the same thing at the routing layer:
 * a set of peers, a weight on each, and a rule for choosing one. The
 * distinction is in how the *dashboard* presents them and how the
 * peer weights are computed, not in the dispatch.
 */
@Serializable
enum class VllmGroupMode {
    /** One server. */
    SINGLE,
    /** Several servers serving the same model, spread by weight. */
    GROUP,
    /** Several servers each serving a different model, chosen by name. */
    CLUSTER,
    /** Remote endpoints plus a local on-device model. */
    HYBRID,
    ;

    /** The label shown in the UI. */
    val label: String
        get() = when (this) {
            SINGLE -> "Single node"
            GROUP -> "Group"
            CLUSTER -> "Cluster"
            HYBRID -> "Hybrid"
        }
}

/**
 * One member of a vLLM group.
 *
 * A member is either a remote server or the local device. The local
 * device appears as a member so that a hybrid deployment can be
 * routed to exactly like any other — the router does not need to
 * know which is which, only that both can answer.
 */
@Serializable
data class VllmMember(
    /** A stable id, unique within the group. */
    val id: String,
    /** The display name. */
    val name: String,
    /** The model this member serves. */
    val model: String,
    /** The endpoint id, or null for the local device. */
    val endpointId: String? = null,
    /** The endpoint URL, or null for the local device. */
    val endpoint: String? = null,
    /** Whether this member is the on-device runtime. */
    val local: Boolean = false,
    /**
     * The share of the traffic this member takes, relative to the
     * other members. A weight of 2 takes twice as much as a weight
     * of 1.
     */
    val weight: Int = 1,
    /** The last health reading, when one has been taken. */
    val health: VllmHealth? = null,
    /** The last metrics reading, when one has been taken. */
    val metrics: VllmMetrics? = null,
) {
    /** The member as a chat-facing label. */
    fun label(): String = buildString {
        append(name)
        if (model.isNotBlank()) append(" · $model")
        if (local) append(" (on device)")
    }

    /** Whether the member can answer right now. */
    val available: Boolean get() = local || health?.serving == true

    /** The URL a request goes to, or null for the local device. */
    val baseUrl: String? get() = endpoint
}

/**
 * A set of vLLM members that answers as one.
 *
 * The group is the unit the chat composer talks to: "which group am
 * I using" and "which members does it have" are the two questions a
 * user asks before sending a message.
 */
@Serializable
data class VllmGroup(
    /** The group's id. */
    val id: String,
    /** The display name. */
    val name: String,
    /** How the group is used. */
    val mode: VllmGroupMode,
    /** The members, in a stable order. */
    val members: List<VllmMember> = emptyList(),
    /**
     * The model a request goes to when no model is named. In a
     * cluster this decides which member is the default; in a group
     * it must be one of the members' models.
     */
    val defaultModel: String = "",
) {
    /** The members that can answer right now. */
    val availableMembers: List<VllmMember> get() = members.filter { it.available }

    /** The distinct models the group serves. */
    val models: List<String> get() = members.map { it.model }.filter { it.isNotBlank() }.distinct()

    /** Whether the group can answer at all. */
    val ready: Boolean get() = availableMembers.isNotEmpty()

    /** The member that serves the default model, if any. */
    val defaultMember: VllmMember?
        get() = members.firstOrNull { it.model == defaultModel && it.available }
            ?: availableMembers.firstOrNull { it.model == defaultModel }
            ?: availableMembers.firstOrNull()

    /**
     * The members that serve a given model.
     *
     * A cluster routes by model name; a group has one model and
     * spreads across whoever serves it.
     */
    fun membersFor(model: String): List<VllmMember> {
        if (model.isBlank()) return availableMembers
        val exact = availableMembers.filter { it.model == model }
        if (exact.isNotEmpty()) return exact
        // Fall back to a prefix match, so "llama" reaches
        // "meta-llama/Llama-3.1-8B-Instruct" — the same courtesy the
        // vLLM router itself offers.
        return availableMembers.filter { it.model.startsWith(model, ignoreCase = true) }
    }

    /**
     * Chooses the member that should serve a model.
     *
     * The choice is deterministic: the members are ordered by their
     * weight, then by their id, and the first available one wins.
     * A router that picked randomly would be impossible to reason
     * about from a dashboard, and a user who has moved traffic to a
     * bigger GPU wants to see that the requests actually go there.
     */
    fun route(model: String = defaultModel): VllmMember? {
        val candidates = membersFor(model)
        if (candidates.isEmpty()) return null
        return candidates.sortedWith(compareByDescending<VllmMember> { it.weight }.thenBy { it.id }).first()
    }

    /** The total weight of the available members. */
    val totalWeight: Int get() = availableMembers.sumOf { it.weight }

    /** A one-line summary for the chat transcript. */
    fun summary(): String = buildString {
        append("${mode.label} · ${members.size} member")
        if (members.size != 1) append("s")
        if (members.isEmpty()) {
            append(" — no members yet")
        } else {
            append(" · ${availableMembers.size} available")
            if (models.size == 1) append(" · ${models.first()}")
            else if (models.isNotEmpty()) append(" · ${models.size} models")
        }
    }

    /** Validates the group. */
    fun validate() {
        require(id.matches(Regex("[a-zA-Z0-9_-]{1,80}"))) { "Group id must be 1–80 letters, digits, dashes or underscores" }
        require(name.length in 1..100) { "Group name must be 1–100 characters" }
        require(members.size <= 64) { "A group holds at most 64 members" }
        require(members.map { it.id }.distinct().size == members.size) { "Duplicate member ids" }
        require(members.all { it.weight in 1..64 }) { "A member weight must be between 1 and 64" }
        require(members.all { it.local || it.endpointId != null }) { "A remote member needs an endpoint" }
        require(members.count { it.local } <= 1) { "A group holds at most one on-device member" }
    }
}

/**
 * Builds the groups Meshlit offers out of the registered endpoints.
 *
 * The builder is pure — it turns a list of endpoints into a set of
 * groups without touching the network or the UI — so the grouping
 * rules can be unit tested and so the same rules apply whether the
 * user is on a phone or on the desktop build.
 */
object VllmGroupBuilder {

    /**
     * Groups the endpoints the way a deployment usually is.
     *
     * The endpoints are grouped by the model they serve. Endpoints
     * serving the same model form a data-parallel *group*; endpoints
     * serving different models form a *cluster*. That is exactly how
     * vLLM itself is deployed, and it means the user does not have to
     * describe the topology — the topology follows from the
     * configuration.
     */
    fun build(
        endpoints: List<VllmEndpoint>,
        health: Map<String, VllmHealth> = emptyMap(),
        localModel: String = "",
        localModelName: String = "On-device model",
    ): List<VllmGroup> {
        val groups = mutableListOf<VllmGroup>()
        val byModel = endpoints.filter { it.enabled }.groupBy { it.model.ifBlank { DEFAULT_MODEL_NAME } }

        byModel.forEach { (model, members) ->
            val ids = members.map { it.id }.sorted()
            val name = if (model == DEFAULT_MODEL_NAME) "vLLM group" else "vLLM · $model"
            groups += VllmGroup(
                id = "vllm-${ids.joinToString("-")}",
                name = name,
                mode = if (members.size == 1) VllmGroupMode.SINGLE else VllmGroupMode.GROUP,
                members = members.sortedBy { it.id }.map { endpoint ->
                    VllmMember(
                        id = endpoint.id,
                        name = endpoint.name,
                        model = endpoint.model,
                        endpointId = endpoint.id,
                        endpoint = endpoint.endpoint,
                        weight = 1,
                        health = health[endpoint.id],
                    )
                },
                defaultModel = model,
            )
        }

        // A cluster across several models, when there is more than one.
        if (byModel.size > 1) {
            val members = groups.flatMap { it.members }.sortedBy { it.id }
            groups += VllmGroup(
                id = "vllm-cluster",
                name = "vLLM cluster",
                mode = VllmGroupMode.CLUSTER,
                members = members,
                defaultModel = members.firstOrNull()?.model.orEmpty(),
            )
        }

        // A hybrid group: the remote endpoints plus the device.
        if (localModel.isNotBlank() && byModel.isNotEmpty()) {
            val remote = groups.firstOrNull { it.mode != VllmGroupMode.CLUSTER }?.members.orEmpty()
            groups += VllmGroup(
                id = "vllm-hybrid",
                name = "Hybrid",
                mode = VllmGroupMode.HYBRID,
                members = listOf(
                    VllmMember(
                        id = "local",
                        name = localModelName,
                        model = localModel,
                        local = true,
                        weight = 1,
                    ),
                ) + remote,
                defaultModel = localModel,
            )
        }

        return groups
    }

    /** The placeholder model name for an endpoint that serves the server's default. */
    const val DEFAULT_MODEL_NAME = "default"
}
