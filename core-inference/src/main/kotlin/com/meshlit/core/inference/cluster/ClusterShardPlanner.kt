package com.meshlit.core.inference.cluster

import com.meshlit.core.common.CapabilityTier
import com.meshlit.core.common.logger
import com.meshlit.core.inference.net.ShardSpec
import com.meshlit.core.inference.net.StageRole
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Pure (no I/O) shard planner.
 *
 * The planner is intentionally **deterministic** — given the same
 * inputs it always returns the same plan. This lets peers re-derive
 * the assignment table without a distributed consensus step; any
 * peer that has the manifest + the current peer roster can compute
 * the same plan.
 *
 * Policy (in order):
 *
 *  1. **Single-shard / whole-model plan** — if any peer (including
 *     `self`) has free disk ≥ model size, pick the peer with the
 *     most free disk and emit one assignment for all `totalLayers`.
 *     Cheapest, no reassembly cost.
 *
 *  2. **Multi-shard plan** — split the model into N shards of
 *     `shardSizeBytes` each (capped by `totalLayers`). Distribute
 *     shards to peers in descending free-disk order, preferring
 *     peers that already host the same shard (sticky).
 *
 *  3. **Fallback** — if `sum(peer.freeDiskMb * 1MiB) < modelSizeBytes`
 *     the cluster can't host the model. Caller should fall back to
 *     whole-model download via `ModelCatalog.downloadFromUrl`.
 *
 * The plan keeps shard ranges as `[layerStart, layerEnd)` so the
 * downstream `ShardAssembler` can map them to byte offsets in the
 * final GGUF.
 */
class ClusterShardPlanner(
    private val shardSizeBytes: Long = DEFAULT_SHARD_SIZE_BYTES,
) {

    private val log = logger("ClusterShardPlanner")

    /**
     * GPU bonus added to the planner's sort key. A Vulkan peer
     * (integrated or eGPU) wins over a CPU peer with the same free
     * disk because the GPU peer will run inference faster once the
     * shard is loaded. The bonus is intentionally small (256 MiB
     * equivalent) so it never overrides a ≥ 1 GiB free-disk gap;
     * otherwise we'd starve CPU-heavy clusters just for a few ms of
     * inference latency.
     */
    private fun gpuBonusMb(peer: PeerCapabilities): Long =
        if (peer.hasGpu) GPU_BONUS_MB else 0L

    /**
     * The speed weight used to distribute shards.
     *
     * Free disk decides *which* peers can host a shard; it says
     * nothing about how fast they will run it. Token generation is
     * bound by how fast weights stream out of RAM, so a peer that
     * reported its memory bandwidth is weighted by that measurement.
     *
     * A peer that never reported a bandwidth gets the slowest
     * weight, so it is only selected once every measured peer is
     * saturated. No value is invented for unmeasured peers.
     */
    private fun speedWeight(peer: PeerCapabilities): Double = peer.placementSpeed

    /**
     * Distributes shard counts across peers in proportion to their
     * measured speed, capped by each peer's own capacity.
     *
     * This is a water-filling allocation: every peer is first given
     * its speed share; whoever would exceed their capacity is pinned
     * at that capacity and the overflow is redistributed to the
     * peers that still have room. That keeps the fast phones loaded
     * with work while never over-committing a slow one.
     *
     * @param capacities Each peer's usable memory for shard weights.
     * @param speeds Each peer's relative speed weight.
     * @param totalBytes The bytes to distribute.
     */
    fun allocateBySpeed(
        capacities: List<Long>,
        speeds: List<Double>,
        totalBytes: Long,
        minimumBlocksPerPeer: Int = 1,
    ): List<Long> {
        require(capacities.size == speeds.size)
        require(capacities.all { it >= 0L })
        require(speeds.all { it > 0.0 && it.isFinite() })
        require(totalBytes >= 0L)

        val assigned = MutableList(capacities.size) { 0L }
        var open: MutableList<Int> = capacities.indices.toMutableList()
        var left = totalBytes

        while (open.isNotEmpty() && left > 0L) {
            val speedSum = open.sumOf { speeds[it] }
            if (speedSum <= 0.0) break

            // Peers whose speed share would exceed their capacity.
            val capped = open.filter { peer ->
                val share = left.toDouble() * speeds[peer] / speedSum
                assigned[peer] + share >= capacities[peer].toDouble()
            }

            if (capped.isEmpty()) {
                // Everyone fits: hand out the speed shares.
                open.forEach { peer ->
                    assigned[peer] += (left.toDouble() * speeds[peer] / speedSum).toLong()
                }
                left = 0L
            } else {
                // Pin the capped peers and redistribute their overflow.
                capped.forEach { peer ->
                    val room = (capacities[peer] - assigned[peer]).coerceAtLeast(0L)
                    assigned[peer] += room
                    left -= room
                }
                open = open.filterNot { it in capped }.toMutableList()
            }
        }

        // Any rounding remainder goes to the fastest peer, which is
        // the one best able to absorb it.
        if (left > 0L && open.isNotEmpty()) {
            val fastest = open.maxByOrNull { speeds[it] } ?: open.first()
            assigned[fastest] += left
        } else if (left > 0L && assigned.isNotEmpty()) {
            val fastest = assigned.indices.maxByOrNull { speeds[it] } ?: 0
            assigned[fastest] += left
        }

        return assigned
    }

    fun plan(
        modelId: String,
        modelSizeBytes: Long,
        totalLayers: Int,
        self: PeerCapabilities,
        peers: List<PeerCapabilities>,
    ): Plan {
        if (totalLayers <= 0) {
            return Plan.FallbackToWholeModel(
                reason = "model has 0 layers",
            )
        }
        val roster = (listOf(self) + peers).distinctBy { it.peerId }

        val eligibleByTier = roster.filter { it.freeDiskMb > 0 }
        if (eligibleByTier.isEmpty()) {
            return Plan.FallbackToWholeModel(reason = "no peers report free disk")
        }

        // 1. Single-shard / whole-model.
        val withEnough = eligibleByTier.filter {
            it.freeDiskMb * BYTES_PER_MB >= modelSizeBytes
        }
        if (withEnough.isNotEmpty()) {
            val host = withEnough.maxBy { it.freeDiskMb + gpuBonusMb(it) }
            val shardId = "whole-${modelId}"
            log.info(
                "shard.plan.single",
                "single-shard plan",
                mapOf(
                    "modelId" to modelId,
                    "host" to host.peerId,
                    "sizeBytes" to modelSizeBytes,
                ),
            )
            return Plan.SingleShard(
                assignments = listOf(
                    ShardAssignment(
                        shardId = shardId,
                        layerStart = 0,
                        layerEnd = totalLayers,
                        peerId = host.peerId,
                        byteOffset = 0L,
                        byteLength = modelSizeBytes,
                    ),
                ),
            )
        }

        // 2. Multi-shard.
        val shardsByCapacity = max(1L, ceil(modelSizeBytes.toDouble() / shardSizeBytes.toDouble()).toLong())
        val shardCount = min(shardsByCapacity.toInt(), totalLayers)
        val sorted = eligibleByTier.sortedWith(
            compareByDescending<PeerCapabilities> { speedWeight(it) }
                .thenByDescending { peer -> peer.freeDiskMb + gpuBonusMb(peer) }
                .thenBy { it.peerId }
        )

        val totalClusterFree = sorted.sumOf { it.freeDiskMb * BYTES_PER_MB }
        if (totalClusterFree < modelSizeBytes) {
            log.warn(
                "shard.plan.no_capacity",
                "cluster has insufficient free disk",
                mapOf(
                    "modelId" to modelId,
                    "required" to modelSizeBytes,
                    "available" to totalClusterFree,
                ),
            )
            return Plan.FallbackToWholeModel(
                reason = "cluster free disk $totalClusterFree < model size $modelSizeBytes",
            )
        }

        // Sticky assignment: any peer that already hosts a shard of
        // this model wins its previous slot. We rebuild the layer
        // order so the sticky shards keep their place.
        val shardsById = mutableMapOf<String, PeerCapabilities>()
        sorted.forEach { peer ->
            peer.hostedShardIds.forEach { key ->
                if (key.startsWith("$modelId/")) {
                    shardsById[key.removePrefix("$modelId/")] = peer
                }
            }
        }

        val bytesPerLayer = modelSizeBytes.toDouble() / totalLayers.toDouble()

        // Distribute the shards across peers in proportion to their
        // measured speed rather than round-robin. A round-robin split
        // gives a slow phone the same number of layers as a fast one,
        // and since the slowest stage gates the whole pipeline, that
        // makes the whole cluster run at the slowest phone's pace.
        //
        // Sticky assignments win first: a peer that already hosts a
        // shard keeps it, so a reload does not re-transfer everything.
        val peerShardCounts = IntArray(sorted.size)
        val stickyPeers = mutableSetOf<Int>()
        sorted.forEachIndexed { index, peer ->
            peer.hostedShardIds.forEach { key ->
                if (key.startsWith("$modelId/")) {
                    val shardId = key.removePrefix("$modelId/")
                    val ordinal = shardId.removePrefix("shard-").toIntOrNull()
                    if (ordinal != null && ordinal in 0 until shardCount) {
                        peerShardCounts[index]++
                        stickyPeers.add(index)
                    }
                }
            }
        }

        // Allocate the remaining shards by speed weight, honouring each
        // peer's disk capacity. Capacity is expressed in shards.
        val remainingShards = shardCount - peerShardCounts.sum()
        if (remainingShards > 0) {
            val capacities = sorted.indices.map { index ->
                val peer = sorted[index]
                val bytes = peer.freeDiskMb * BYTES_PER_MB
                val maxShards = if (bytes <= 0L) 0 else (bytes / bytesPerLayer).toInt().coerceAtMost(shardCount)
                (maxShards - peerShardCounts[index]).coerceAtLeast(0).toLong()
            }
            val speeds = sorted.map { speedWeight(it) }
            val bySpeed = allocateBySpeed(
                capacities = capacities,
                speeds = speeds,
                totalBytes = remainingShards.toLong(),
            )
            // Convert the byte-weighted allocation back into whole
            // shards, largest remainder first so the totals match.
            val exact = bySpeed.map { it.toDouble() / remainingShards }
            val floors = exact.map { kotlin.math.floor(it).toInt() }.toMutableList()
            val capacityShards = capacities.map { it.toInt() }
            var assigned = floors.sum()
            val order = exact.indices.sortedWith(
                compareByDescending<Int> { exact[it] - floors[it] }.thenBy { it }
            )
            var cursor = 0
            while (assigned < remainingShards && order.isNotEmpty()) {
                val index = order[cursor % order.size]
                if (floors[index] < capacityShards[index]) {
                    floors[index]++
                    assigned++
                }
                cursor++
                if (cursor > order.size * remainingShards) break
            }
            peerShardCounts.indices.forEach { index -> peerShardCounts[index] += floors[index] }
        }

        // Build the shard list: sticky shards first (in their original
        // order so layer ranges stay monotonic), then the rest.
        val assignments = ArrayList<ShardAssignment>(shardCount)
        // How many shards each peer still needs to be given.
        val remaining = peerShardCounts.toMutableList()
        var peerCursor = 0
        for (i in 0 until shardCount) {
            val layerStart = layerForShard(i, shardCount, totalLayers)
            val layerEnd = layerForShard(i + 1, shardCount, totalLayers)
            val byteOffset = (layerStart * bytesPerLayer).toLong()
            val byteLength = ((layerEnd - layerStart) * bytesPerLayer).toLong()
            val shardId = "shard-${i.toString().padStart(3, '0')}"

            // A sticky peer keeps its shard when it can.
            val stickyPeer = sorted.indices.firstOrNull { index ->
                index in stickyPeers && shardsById[shardId]?.peerId == sorted[index].peerId
            }
            val peerIndex = when {
                stickyPeer != null -> {
                    stickyPeers.remove(stickyPeer)
                    remaining[stickyPeer] = (remaining[stickyPeer] - 1).coerceAtLeast(0)
                    stickyPeer
                }
                else -> {
                    // Fill from the peers with the most shards still to
                    // give, breaking ties by measured speed.
                    val candidates = sorted.indices.filter { remaining[it] > 0 }
                    val chosen = if (candidates.isEmpty()) {
                        peerCursor++ % sorted.size
                    } else {
                        candidates.maxWithOrNull(
                            Comparator<Int> { a, b ->
                                val byCount = remaining[b].compareTo(remaining[a])
                                if (byCount != 0) byCount
                                else speedWeight(sorted[b]).compareTo(speedWeight(sorted[a]))
                            }
                        ) ?: candidates.first()
                    }
                    remaining[chosen] = (remaining[chosen] - 1).coerceAtLeast(0)
                    chosen
                }
            }
            assignments += ShardAssignment(
                shardId = shardId,
                layerStart = layerStart,
                layerEnd = layerEnd,
                peerId = sorted[peerIndex].peerId,
                byteOffset = byteOffset,
                byteLength = byteLength,
            )
        }
        // Role tagging — first shard runs FirstStage, last runs
        // LastStage, middle ones are MiddleStage(idx). Mirrors
        // `ShardSpec.stageRole`.
        val tagged = assignments.mapIndexed { idx, a ->
            val role = when {
                assignments.size == 1 -> StageRole.FirstStage
                idx == 0 -> StageRole.FirstStage
                idx == assignments.lastIndex -> StageRole.LastStage
                else -> StageRole.MiddleStage(idx - 1)
            }
            a.copy(stageRole = role)
        }
        log.info(
            "shard.plan.multi",
            "multi-shard plan",
            mapOf(
                "modelId" to modelId,
                "shards" to shardCount,
                "peers" to sorted.size,
            ),
        )
        return Plan.MultiShard(assignments = tagged)
    }

    /**
     * Distribute `totalLayers` across `shardCount` shards as evenly
     * as possible. The first shards absorb the remainder so we never
     * produce an empty range. Example: 7 layers / 3 shards →
     * [0,3), [3,5), [5,7) — i.e. 3 + 2 + 2.
     */
    private fun layerForShard(shardIndex: Int, shardCount: Int, totalLayers: Int): Int {
        val base = totalLayers / shardCount
        val remainder = totalLayers - base * shardCount
        return base * shardIndex + min(shardIndex, remainder)
    }

    /**
     * A single shard's assignment. `byteOffset` is the position
     * inside the final contiguous GGUF; `byteLength` is the byte
     * span to read from the peer (or local copy). The fields
     * mirror `ShardSpec` plus storage hints so the assembler can
     * plan its disk writes.
     */
    data class ShardAssignment(
        val shardId: String,
        val layerStart: Int,
        val layerEnd: Int,
        val peerId: String,
        val byteOffset: Long,
        val byteLength: Long,
        val stageRole: StageRole? = null,
    ) {
        /** Convert to the wire-format `ShardSpec` for the manifest. */
        fun toShardSpec(preferredTier: CapabilityTier, estimatedRamMb: Long): ShardSpec =
            ShardSpec(
                shardId = shardId,
                layerStart = layerStart,
                layerEnd = layerEnd,
                preferredCapabilityTier = preferredTier,
                estimatedRamMb = estimatedRamMb,
                stageRole = stageRole ?: StageRole.MiddleStage(0),
            )
    }

    /** Result of a planning run. */
    sealed class Plan {
        data class SingleShard(val assignments: List<ShardAssignment>) : Plan()
        data class MultiShard(val assignments: List<ShardAssignment>) : Plan()
        data class FallbackToWholeModel(val reason: String) : Plan()
    }

    companion object {
        /** 512 MiB default shard size — fits on phones with ≥ 4 GB free disk. */
        const val DEFAULT_SHARD_SIZE_BYTES: Long = 512L * 1024 * 1024
        private const val BYTES_PER_MB: Long = 1024L * 1024
        /** Planner tie-breaker for peers with a working GPU backend. */
        private const val GPU_BONUS_MB: Long = 256L
    }
}
