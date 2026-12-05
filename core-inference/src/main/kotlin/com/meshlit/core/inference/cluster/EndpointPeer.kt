package com.meshlit.core.inference.cluster

import com.meshlit.core.inference.models.VllmEndpoint
import com.meshlit.core.inference.models.VllmGroup
import com.meshlit.core.inference.models.VllmHealth
import com.meshlit.core.inference.models.VllmMember
import com.meshlit.core.inference.models.VllmMetrics
import kotlinx.serialization.Serializable

/**
 * A peer that is not a Meshlit device.
 *
 * The mesh cluster is a *device* cluster: every member runs the
 * llama.cpp RPC worker, holds a slice of the model's layers and
 * speaks Meshlit's own protocol. Its negotiation is
 * [com.meshlit.core.inference.pipeline.ClusterNegotiation], which
 * splits a model into layers and hands each layer to a device that
 * has the memory for it.
 *
 * A vLLM server is none of those things. It is a complete inference
 * server: it holds the whole model, it does not accept a layer
 * assignment, and it speaks the OpenAI HTTP API rather than
 * Meshlit's RPC. Forcing it through the layer negotiation would
 * produce a plan that cannot execute.
 *
 * So it is a *different kind of peer*, and the two kinds coexist:
 * a Meshlit deployment can answer a message from the phone's own
 * GGUF, from a vLLM server, or from a cluster of phones, and the
 * group decides which.
 *
 * The distinction is recorded rather than assumed — a peer always
 * says what kind it is, and the planner refuses to mix the two.
 */
@Serializable
enum class PeerKind {
    /** A Meshlit device running the RPC worker. */
    DEVICE,
    /** A vLLM server running the OpenAI-compatible API. */
    ENDPOINT,
}

/**
 * A peer in the combined deployment.
 *
 * A device peer carries the memory and layer information the
 * negotiation needs; an endpoint peer carries the URL and the model
 * it serves. Both carry a health reading, so the dashboard can show
 * them together.
 */
@Serializable
data class EndpointPeer(
    /** What kind of peer this is. */
    val kind: PeerKind,
    /** The peer's id, unique within the deployment. */
    val id: String,
    /** The display name. */
    val name: String,
    /** The model this peer serves. */
    val model: String,
    /**
     * The server URL. Present for an endpoint peer, absent for a
     * device peer, which is reached over the mesh instead.
     */
    val endpoint: String? = null,
    /** The last health reading. */
    val health: VllmHealth? = null,
    /** The last metrics reading, for an endpoint peer. */
    val metrics: VllmMetrics? = null,
    /**
     * The share of the traffic this peer takes, relative to the
     * others. Only meaningful for endpoint peers and for the device
     * acting as a peer in a hybrid group.
     */
    val weight: Int = 1,
    /** The free memory, for a device peer. */
    val freeRamMb: Long = 0L,
    /** The free disk, for a device peer. */
    val freeDiskMb: Long = 0L,
) {
    /** Whether the peer can answer a request right now. */
    val available: Boolean get() = when (kind) {
        PeerKind.DEVICE -> true
        PeerKind.ENDPOINT -> health?.serving == true
    }

    /** The peer as a chat-facing label. */
    fun label(): String = if (model.isBlank()) name else "$name · $model"

    companion object {
        /** A peer for a vLLM endpoint. */
        fun endpoint(endpoint: VllmEndpoint, health: VllmHealth?, metrics: VllmMetrics?, weight: Int = 1): EndpointPeer =
            EndpointPeer(
                kind = PeerKind.ENDPOINT,
                id = endpoint.id,
                name = endpoint.name,
                model = endpoint.model,
                endpoint = endpoint.endpoint,
                health = health,
                metrics = metrics,
                weight = weight,
            )

        /** A peer for a Meshlit device. */
        fun device(
            peerId: String,
            name: String,
            model: String,
            freeRamMb: Long = 0L,
            freeDiskMb: Long = 0L,
            weight: Int = 1,
        ): EndpointPeer = EndpointPeer(
            kind = PeerKind.DEVICE,
            id = peerId,
            name = name,
            model = model,
            weight = weight,
            freeRamMb = freeRamMb,
            freeDiskMb = freeDiskMb,
        )
    }
}

/**
 * The combined deployment: Meshlit devices and vLLM servers that
 * answer as one.
 *
 * This is the "single group cluster and local or remote device a
 * combined power" shape the user asked for. The deployment holds
 * both kinds of peer and says which one answers a given model.
 *
 * The rules it enforces:
 *
 *  - A model is served by exactly one *kind* of peer. A device
 *    cluster and a vLLM server cannot both claim the same model,
 *    because the router would have no way to choose and the two
 *    paths have different cost and latency profiles.
 *  - A device peer cannot be mixed into a vLLM endpoint's group for
 *    the same model.
 */
@Serializable
data class Deployment(
    /** The deployment's id. */
    val id: String,
    /** The display name. */
    val name: String,
    /** The peers, of either kind. */
    val peers: List<EndpointPeer> = emptyList(),
    /** The model the deployment answers by default. */
    val defaultModel: String = "",
) {
    /** The device peers. */
    val devicePeers: List<EndpointPeer> get() = peers.filter { it.kind == PeerKind.DEVICE }

    /** The endpoint peers. */
    val endpointPeers: List<EndpointPeer> get() = peers.filter { it.kind == PeerKind.ENDPOINT }

    /** The peers that can answer right now. */
    val availablePeers: List<EndpointPeer> get() = peers.filter { it.available }

    /** The distinct models the deployment serves. */
    val models: List<String> get() = peers.map { it.model }.filter { it.isNotBlank() }.distinct()

    /** Whether the deployment can answer at all. */
    val ready: Boolean get() = availablePeers.isNotEmpty()

    /**
     * The peers that serve a model.
     *
     * When several peers serve the same model, the heaviest
     * available one wins, so a request to a model the user has given
     * more capacity actually lands there.
     */
    fun peersFor(model: String): List<EndpointPeer> {
        if (model.isBlank()) return availablePeers
        val exact = availablePeers.filter { it.model == model }
        if (exact.isNotEmpty()) return exact
        return availablePeers.filter { it.model.startsWith(model, ignoreCase = true) }
    }

    /** The peer that should serve a model. */
    fun route(model: String = defaultModel): EndpointPeer? =
        peersFor(model).sortedWith(compareByDescending<EndpointPeer> { it.weight }.thenBy { it.id }).firstOrNull()

    /**
     * Validates the deployment.
     *
     * The rule that matters: one model, one kind of peer. Two device
     * peers serving the same model is the *normal* case — that is
     * the layer mesh. But a device peer and an endpoint peer
     * claiming the same model would be an unresolvable ambiguity.
     */
    fun validate() {
        require(id.matches(Regex("[a-zA-Z0-9_-]{1,80}"))) { "Deployment id must be 1–80 letters, digits, dashes or underscores" }
        require(name.length in 1..100) { "Deployment name must be 1–100 characters" }
        require(peers.size <= 128) { "A deployment holds at most 128 peers" }
        require(peers.map { it.id }.distinct().size == peers.size) { "Duplicate peer ids" }
        require(peers.all { it.weight in 1..64 }) { "A peer weight must be between 1 and 64" }
        require(peers.all { it.kind != PeerKind.ENDPOINT || it.endpoint != null }) { "An endpoint peer needs a URL" }
        val modelsByKind = peers.groupBy { it.model }
        modelsByKind.forEach { (model, holders) ->
            val kinds = holders.map { it.kind }.distinct()
            require(kinds.size <= 1) {
                "The model \"$model\" is claimed by both a device and a vLLM server; a request cannot be routed to both"
            }
        }
    }
}

/**
 * Builds deployments out of the Meshlit mesh and the vLLM
 * registry.
 *
 * The builder is pure so the combination rules can be tested
 * without a network or a device.
 */
object DeploymentBuilder {

    /**
     * Combines device peers and vLLM endpoints into deployments.
     *
     * The vLLM endpoints are grouped by the model they serve, the
     * same way [com.meshlit.core.inference.models.VllmGroupBuilder]
     * groups them; the device peers are attached to the group that
     * serves the model they hold.
     */
    fun build(
        vllmGroups: List<VllmGroup>,
        devicePeers: List<EndpointPeer> = emptyList(),
        name: String = "Combined",
    ): List<Deployment> {
        val deployments = vllmGroups.map { group ->
            // A device peer joins a group only when it serves a model
            // the group's endpoints do not. A model claimed by both a
            // device and a vLLM server would be an unresolvable
            // routing ambiguity, and the deployment rejects it.
            val endpointModels = group.members.map { it.model }.toSet()
            Deployment(
                id = group.id,
                name = group.name,
                peers = group.members.map { member ->
                    EndpointPeer(
                        kind = PeerKind.ENDPOINT,
                        id = member.id,
                        name = member.name,
                        model = member.model,
                        endpoint = member.endpoint,
                        health = member.health,
                        weight = member.weight,
                    )
                } + devicePeers.filter { it.model !in endpointModels },
                defaultModel = group.defaultModel,
            )
        }
        // The devices alone, for a mesh-only deployment.
        if (devicePeers.isNotEmpty()) {
            return deployments + Deployment(
                id = "mesh",
                name = "Device mesh",
                peers = devicePeers,
                defaultModel = devicePeers.first().model,
            )
        }
        return deployments
    }
}
