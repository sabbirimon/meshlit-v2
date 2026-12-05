package com.meshlit.core.inference.cluster

/**
 * Decides which tensors stay on the coordinator when a model is split
 * across phones.
 *
 * The obvious split is by transformer block: the coordinator takes
 * some layers and the workers take the rest. But llama.cpp's RPC
 * backend has a special case — the **output layer** (the matrix that
 * maps the final hidden state to a score for every token in the
 * vocabulary).
 *
 * That layer is not like the others:
 *
 *  - It is the single largest matmul in the whole token, because the
 *    vocabulary is far wider than the hidden dimension.
 *  - Its output is a score per vocabulary entry — hundreds of
 *    kilobytes for a typical model — and those scores are needed on
 *    the phone that samples the next token.
 *
 * So if the output layer lands on a remote worker, that score vector
 * crosses the Wi-Fi link *on every single token*. On a phone-to-phone
 * link that dominates the cost of the whole round trip.
 *
 * Keeping the output layer on the coordinator avoids that transfer
 * entirely: the weights are already resident on the coordinator's
 * memory for the tied-embedding case, and the per-token traffic
 * disappears.
 *
 * The cost of this choice is that the coordinator holds a little more
 * memory than an even split would give it. That is a far better
 * trade than a per-token network transfer.
 */
object OutputLayerPolicy {

    /**
     * Tensor name patterns that should be pinned to the coordinator.
     *
     * `output.weight` is the untied output projection.
     * `token_embd.weight` is the input embedding, which is tied to the
     * output projection in most models — keeping it local serves both.
     */
    private val LOCAL_PATTERNS = listOf(
        Regex("""^(output|token_embd)\.weight$"""),
        Regex("""^token_embd\.weight$"""),
        Regex("""^output\.weight$"""),
    )

    /**
     * The number of transformer blocks that should be hosted locally
     * when the model is split.
     *
     * The output layer is counted separately from the transformer
     * blocks, so the block count stays the same as an even split and
     * only the pinned tensors move.
     *
     * @param totalLayers Total transformer blocks in the model.
     * @param remoteLayers Blocks already assigned to workers.
     * @return The number of blocks the coordinator should host.
     */
    fun localBlockCount(totalLayers: Int, remoteLayers: Int): Int {
        if (totalLayers <= 0) return 0
        return (totalLayers - remoteLayers).coerceIn(0, totalLayers)
    }

    /**
     * Whether a tensor should be pinned to the coordinator rather than
     * sent to a worker.
     *
     * @param tensorName The tensor's name as reported by the loader.
     */
    fun pinToCoordinator(tensorName: String): Boolean =
        LOCAL_PATTERNS.any { it.matches(tensorName) }

    /**
     * The GPU layer count for a split model.
     *
     * llama.cpp offloads the *last* N blocks to the GPU, plus the
     * output layer when it is counted. When the output layer is
     * pinned locally, the GPU layer count must be reduced so the
     * output layer does not try to run on a GPU that lives on another
     * phone.
     *
     * @param totalLayers Total transformer blocks.
     * @param remoteLayers Blocks hosted by workers.
     */
    fun gpuLayersForSplit(totalLayers: Int, remoteLayers: Int): Int {
        if (totalLayers <= 0) return 0
        // The local range is the *first* blocks, so the GPU takes the
        // tail of the local range. The count is the local block
        // count; the output layer is pinned and stays on the CPU.
        return localBlockCount(totalLayers, remoteLayers)
    }

    /**
     * A human-readable explanation of the pinning decision, for the
     * cluster diagnostics panel.
     */
    fun explanation(): String =
        "The output layer stays on this phone. It produces a score for every token in " +
            "the vocabulary, so hosting it on a worker would send that score over Wi-Fi on " +
            "every single token."
}
