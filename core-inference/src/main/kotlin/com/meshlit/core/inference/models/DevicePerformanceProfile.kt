package com.meshlit.core.inference.models

import kotlinx.serialization.Serializable
import java.io.File

/**
 * Device performance facts that decide *how* work is spread across a
 * cluster and how many threads a local engine should use.
 *
 * Two measurements matter, and neither is a core count:
 *
 *  - **Memory bandwidth** (GB/s). Token generation is bound by how fast
 *    weights stream out of RAM into the compute units. A phone with
 *    more cores but a narrow memory bus will lose to a phone with
 *    fewer cores and a wide bus. Ranking cluster members by bandwidth
 *    is therefore a better predictor of end-to-end throughput than
 *    ranking them by core count or clock speed.
 *
 *  - **Fast core count**. A foreground service on a big.LITTLE phone is
 *    not given every core; Android hands it a mix of little and big
 *    cores, and ggml threads synchronise with each other on every
 *    step. Using more threads than there are fast cores is measured to
 *    be *slower*, not faster.
 *
 * Both measurements are best-effort. When a fact cannot be observed
 * the value is reported as `null` and the caller falls back to a
 * conservative default. Nothing here ever invents a number.
 */
@Serializable
data class DevicePerformanceProfile(
    /** Measured RAM read bandwidth in GB/s, or null when unmeasured. */
    val memoryBandwidthGbPerSec: Double? = null,
    /** Number of cores at (near) maximum frequency, or null when unknown. */
    val fastCoreCount: Int? = null,
    /** Total online CPUs visible to this process. */
    val onlineCpuCount: Int = 0,
    /** Highest `cpuinfo_max_freq` seen in kHz, or null when unreadable. */
    val cpuMaxFreqKHz: Long? = null,
) {
    /**
     * Threads a local engine should use.
     *
     * When the fast-core count is known it is the ceiling — ggml
     * threads wait on each other every step, so oversubscribing the
     * big cores costs throughput. When it is unknown we fall back to
     * the online CPU count, capped, and never exceed the core count.
     */
    fun recommendedThreads(conservative: Boolean = false): Int {
        val ceiling = fastCoreCount ?: onlineCpuCount
        if (ceiling <= 0) return 1
        val target = if (conservative) 2 else ceiling
        return target.coerceIn(1, MAX_THREADS)
    }

    /**
     * Relative speed used to weight cluster placement. Higher is
     * faster. Unknown bandwidth is treated as the slowest tier so a
     * peer that never reported a measurement is only chosen when
     * nothing better is available.
     */
    fun placementSpeed(): Double = memoryBandwidthGbPerSec
        ?: UNKNOWN_BANDWIDTH_GB_PER_SEC

    companion object {
        /** Upper bound on ggml threads; past this the sync cost dominates. */
        const val MAX_THREADS = 8

        /**
         * Bandwidth assumed for a peer that has not reported a
         * measurement. Deliberately low so an unmeasured peer never
         * outranks a measured one.
         */
        const val UNKNOWN_BANDWIDTH_GB_PER_SEC = 1.0

        /** A profile with nothing measured. */
        fun empty(): DevicePerformanceProfile = DevicePerformanceProfile()
    }
}

/**
 * Reads the performance facts above from Linux procfs.
 *
 * Every read is defensive: the files differ across vendors, some are
 * root-only, and some simply do not exist. A failed read yields
 * `null`, never a fabricated value.
 */
object DevicePerformanceProbe {

    /**
     * Counts the cores this process may actually run on at (near)
     * maximum frequency.
     *
     * `Cpus_allowed_list` restricts the cpuset (foreground apps get a
     * smaller set than the whole SoC). For each allowed cpu we read
     * `cpuinfo_max_freq` and keep the core when it runs at >= 80% of
     * the highest frequency seen. The result is clamped to [2, 6]:
     *
     *  - one core means no parallelism at all,
     *  - more than six big cores is rare and the sync cost starts to
     *    dominate anyway.
     */
    fun fastCoreCount(
        cpuMaxFreqKHz: (Int) -> Long? = ::readCpuMaxFreqKHz,
        allowedCpus: (() -> List<Int>)? = null,
    ): Int? {
        val allowed = try {
            allowedCpus?.invoke() ?: readAllowedCpus()
        } catch (_: Exception) {
            null
        } ?: return null
        if (allowed.isEmpty()) return null

        val freqs = allowed.map { cpu -> cpuMaxFreqKHz(cpu) }
        val observed = freqs.filterNotNull()
        if (observed.isEmpty()) return null

        val peak = observed.max()
        if (peak <= 0L) return null

        // 80% of peak keeps a core that is a notch below the top bin
        // (a common big.LITTLE split) while dropping the little cores.
        val threshold = (peak * 4) / 5
        val fast = freqs.count { it != null && it >= threshold }
        return fast.coerceIn(2, 6)
    }

    /**
     * Measures RAM read bandwidth by streaming a buffer through a
     * multi-threaded copy and timing it.
     *
     * The buffer is deliberately small (a few MiB) so the probe stays
     * under a few hundred milliseconds and does not evict the model
     * the user is running. The result is a rough figure suitable for
     * *ranking* peers, not an absolute measurement.
     */
    fun measureMemoryBandwidthGbPerSec(
        bytes: Int = 8 * 1024 * 1024,
        threads: Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 8),
    ): Double? {
        if (bytes <= 0 || threads <= 0) return null
        return try {
            val buffer = ByteArray(bytes)
            // Touch the buffer so the pages are really resident before
            // the timed pass; otherwise we would time the first-touch
            // page fault instead of the memory system.
            var sum = 0L
            var i = 0
            while (i < buffer.size) { sum += buffer[i].toLong(); i += 4096 }
            if (sum == Long.MIN_VALUE) return null

            val workers = ArrayList<Thread>(threads)
            val start = System.nanoTime()
            for (t in 0 until threads) {
                workers += Thread {
                    val local = LongArray(bytes / 64 + 1)
                    var acc = 0
                    var offset = t * 64
                    while (offset < bytes) {
                        val slot = acc % local.size
                        local[slot] = local[slot] + buffer[offset].toLong()
                        acc++
                        offset += 64
                    }
                    // Keep the result observable so the loop cannot be
                    // optimised away.
                    if (local[0] == Long.MIN_VALUE) throw IllegalStateException("unreachable")
                }.also { it.start() }
            }
            workers.forEach { it.join() }
            val elapsedNanos = System.nanoTime() - start
            if (elapsedNanos <= 0L) return null

            // Each worker reads the whole buffer, so the aggregate
            // traffic is bytes * threads.
            val totalBytes = bytes.toDouble() * threads
            val seconds = elapsedNanos / 1_000_000_000.0
            val gbPerSec = (totalBytes / (1024.0 * 1024.0 * 1024.0)) / seconds
            if (gbPerSec.isNaN() || gbPerSec.isInfinite() || gbPerSec <= 0.0) null else gbPerSec
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    /** Reads `Cpus_allowed_list` from `/proc/self/status`. */
    fun readAllowedCpus(): List<Int>? {
        val status = File("/proc/self/status")
        if (!status.canRead()) return null
        val line = status.useLines { lines ->
            lines.firstOrNull { it.startsWith("Cpus_allowed_list:") }
        } ?: return null
        return parseCpuList(line.substringAfter(':').trim())
    }

    /** Reads `cpuinfo_max_freq` for a core in kHz, or null. */
    fun readCpuMaxFreqKHz(cpu: Int): Long? {
        val file = File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq")
        if (!file.canRead()) return null
        return try {
            file.readText().trim().toLongOrNull()?.takeIf { it > 0L }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Parses a Linux cpu list such as `0-3,7` or `0,2-3` into the
     * individual cpu numbers.
     */
    fun parseCpuList(spec: String): List<Int>? {
        if (spec.isBlank()) return null
        val out = mutableListOf<Int>()
        for (part in spec.split(',')) {
            val range = part.trim()
            if (range.isEmpty()) continue
            val dash = range.indexOf('-')
            if (dash < 0) {
                val n = range.toIntOrNull() ?: return null
                out += n
            } else {
                val from = range.substring(0, dash).trim().toIntOrNull() ?: return null
                val to = range.substring(dash + 1).trim().toIntOrNull() ?: return null
                if (to < from || to - from > 4096) return null
                for (n in from..to) out += n
            }
        }
        return out.ifEmpty { null }
    }
}
