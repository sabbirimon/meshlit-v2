package com.meshlit.core.inference.models

/**
 * Filters a token stream against a set of stop sequences.
 *
 * The hard part is that a stop sequence can straddle a chunk
 * boundary — "END" might arrive as "E", "N", "D" across three tokens.
 * A naive filter that scans each chunk independently misses it.
 *
 * The solution is to hold back the tail of the text that could still
 * be the *start* of a stop sequence. If the longest stop sequence is
 * N characters, the last N-1 characters are always ambiguous, so they
 * are retained rather than emitted. They are released by [flush] when
 * the stream ends normally.
 */
class StopSequenceFilter(stopSequences: List<String>) {

    /**
     * Stop sequences with blank entries removed.
     *
     * The entries are trimmed first, so a sequence of only spaces is
     * treated as blank rather than as a real (and absurdly short)
     * stop sequence.
     */
    private val stops: List<String> = stopSequences
        .map { it.trim() }
        .filter { it.isNotEmpty() }

    /**
     * The length of the longest stop sequence, or zero when there are
     * none.
     */
    private val longest: Int = stops.maxOfOrNull { it.length } ?: 0

    /**
     * How many trailing characters must be held back so that a stop
     * sequence spanning a chunk boundary is still detected. Zero when
     * there are no stop sequences.
     */
    private val holdBack: Int = (longest - 1).coerceAtLeast(0)

    /** Everything seen so far, including the held-back tail. */
    private val buffer = StringBuilder()

    /** How many characters have already been emitted to the caller. */
    private var emitted: Int = 0

    /** The stop sequence that matched, or null while running. */
    var matchedStop: String? = null
        private set

    /** Whether a stop sequence has matched. */
    val stopped: Boolean get() = matchedStop != null

    /**
     * Feeds a chunk of generated text and returns the part that is
     * safe to emit.
     *
     * @return The text to emit, which may be empty when the whole
     *   chunk was held back as a potential stop-sequence prefix.
     */
    fun add(chunk: String): String {
        if (chunk.isEmpty()) return ""
        if (stopped) return ""

        buffer.append(chunk)

        // Look for the earliest match so the text before it is emitted.
        var earliestIndex = -1
        var earliestStop: String? = null
        for (stop in stops) {
            val index = buffer.indexOf(stop, emitted)
            if (index >= 0 && (earliestIndex < 0 || index < earliestIndex)) {
                earliestIndex = index
                earliestStop = stop
            }
        }

        if (earliestStop != null) {
            matchedStop = earliestStop
            // Everything before the stop sequence is safe to emit.
            return emitUpTo(earliestIndex)
        }

        // No match: hold back only the trailing characters that could
        // still be the start of a stop sequence.
        return emitUpTo(buffer.length - heldBackLength())
    }

    /**
     * How many trailing characters of the buffer could still be the
     * beginning of a stop sequence.
     *
     * A trailing run of text is ambiguous only when it is a proper
     * prefix of one of the stop sequences. Anything else — including
     * the common case of text that cannot possibly start a stop — is
     * released immediately rather than being held back.
     */
    private fun heldBackLength(): Int {
        if (holdBack == 0) return 0
        val window = (buffer.length - emitted).coerceAtMost(holdBack)
        if (window <= 0) return 0
        val tail = buffer.substring(buffer.length - window)
        var longest = 0
        for (stop in stops) {
            // Only a *proper* prefix is ambiguous — the full sequence
            // would have matched already.
            val limit = stop.length - 1
            for (size in minOf(limit, tail.length) downTo 1) {
                if (tail.regionMatches(tail.length - size, stop, 0, size)) {
                    longest = maxOf(longest, size)
                    break
                }
            }
        }
        return longest
    }

    /**
     * Releases the held-back tail at the end of a normal stream.
     *
     * @return The remaining text to emit.
     */
    fun flush(): String {
        if (stopped) return ""
        return emitUpTo(buffer.length)
    }

    /** The text emitted so far. */
    fun emittedText(): String = buffer.substring(0, emitted)

    /** Emits characters up to [end] and advances the emitted cursor. */
    private fun emitUpTo(end: Int): String {
        val target = end.coerceIn(emitted, buffer.length)
        if (target <= emitted) return ""
        val out = buffer.substring(emitted, target)
        emitted = target
        return out
    }

    companion object {
        /**
         * A filter with no stop sequences, which passes everything
         * through unchanged.
         */
        fun disabled(): StopSequenceFilter = StopSequenceFilter(emptyList())
    }
}
