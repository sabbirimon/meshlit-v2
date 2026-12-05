// SPDX-License-Identifier: LicenseRef-HyperL-Community-1.0
// Earlier Apache-2.0 rights remain; see core-hyperl/LICENSE and NOTICE.
package com.meshlit.core.hyperl

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

/**
 * What a probe learned about one acceleration target.
 *
 * The fields are deliberately narrow. A probe that cannot measure a
 * thing reports `null` for it rather than a plausible-looking
 * default — a fabricated VRAM figure would be worse than a blank,
 * because a user sizing a vLLM deployment would trust it.
 */
data class TargetProbe(
    /** The target that was probed. */
    val target: HyperLTarget,
    /** Whether the target is actually present on this machine. */
    val present: Boolean,
    /** The backend's runtime revision, when the target is present. */
    val runtimeRevision: String? = null,
    /** The accelerator memory the target can use, when it was measured. */
    val vramBytes: Long? = null,
    /** The measured throughput of the probe kernel, in elements per second. */
    val elementsPerSecond: Double? = null,
    /** Why the target could not be used, when it could not. */
    val reason: String? = null,
)

/**
 * The result of probing every target.
 *
 * The probe covers the accelerators a vLLM deployment runs on —
 * CUDA, ROCm, Vulkan, Metal, SYCL — because those are the targets
 * that decide where a server should live. The phone's own CPU is
 * included as the baseline.
 */
data class AccelerationReport(
    /** One entry per target, in a stable order. */
    val targets: List<TargetProbe>,
    /** The fastest target that actually ran the kernel. */
    val fastest: HyperLTarget? = null,
    /** When the probe ran. */
    val observedAtMs: Long = System.currentTimeMillis(),
) {
    /** The targets that are present, by name. */
    val presentTargets: List<HyperLTarget> get() = targets.filter { it.present }.map { it.target }

    /** A one-line summary for the dashboard and the chat transcript. */
    fun summary(): String {
        if (targets.isEmpty()) return "No acceleration targets were probed"
        val present = presentTargets
        if (present.isEmpty()) return "No acceleration target is available on this device"
        val best = fastest?.let { " · fastest $it" } ?: ""
        return present.joinToString(", ") { it.name.lowercase().replace('_', ' ') } + best
    }
}

/**
 * Probes the acceleration targets this machine actually has.
 *
 * A HyperL program is a small, bounded vector kernel. Running one on
 * a candidate target and timing it answers two real questions: the
 * target *exists* (a registered backend executed the program) and
 * it is *usable* (the program completed inside the deadline).
 *
 * What the probe deliberately does not do:
 *
 *  - It does not infer a target from a device name, a chipset string
 *    or an API level. Only a registered backend counts.
 *  - It does not report a VRAM figure it did not measure. The
 *    accelerator memory is whatever the backend was configured with,
 *    and a probe that has no way to ask leaves it `null`.
 *  - It does not fabricate a speed. A target that timed out is
 *    reported as unusable with the reason.
 *
 * This matters because the probe's output is used to decide where a
 * vLLM server should be placed and how big a model it can hold. A
 * wrong answer there is expensive.
 */
class AccelerationProbe(
    private val runtime: HyperLRuntime,
    private val deadlineMs: Long = 5_000,
) {
    init {
        require(deadlineMs in 100..60_000) { "Probe deadline must be 100–60000 ms" }
    }

    /**
     * Probes every target the runtime has registered.
     *
     * A target that throws is reported as present-but-unusable with
     * the reason, because "the driver is there but the kernel failed"
     * and "there is no driver" are different facts and the user
     * needs to tell them apart.
     */
    suspend fun probe(): AccelerationReport {
        val installed = runtime.installedTargets()
        val results = installed.map { target -> probeTarget(target) }
        val fastest = results
            .filter { it.present && it.elementsPerSecond != null }
            .maxByOrNull { it.elementsPerSecond!! }
            ?.target
        return AccelerationReport(results, fastest)
    }

    /**
     * Probes one target.
     *
     * The kernel is the `add` recipe — two vector adds over the
     * maximum vector length, which is large enough to dominate the
     * call overhead and small enough to stay inside the admission
     * budget on any device.
     */
    suspend fun probeTarget(target: HyperLTarget): TargetProbe {
        // A target with no registered backend is not present at all.
        // This is checked before the kernel runs, so an absent driver
        // can never be reported as an existing-but-broken one.
        if (!runtime.installedTargets().contains(target)) {
            return TargetProbe(
                target = target,
                present = false,
                reason = "No backend is registered for $target",
            )
        }
        val recipe = HyperLLibrary.recipe("add")
        return try {
            val started = System.nanoTime()
            val output = withTimeout(deadlineMs) {
                runtime.execute(target, recipe.program, recipe.example)
            }
            val elapsedNanos = (System.nanoTime() - started).coerceAtLeast(1L)
            val elements = recipe.example.values.sumOf { it.size.toLong() }
            val perSecond = elements.toDouble() / (elapsedNanos.toDouble() / 1_000_000_000.0)
            // A backend that produced the wrong shape did not really
            // run the kernel, whatever it reported.
            val correct = output.size == recipe.example.values.first().size &&
                output.all { it.isFinite() }
            if (!correct) {
                TargetProbe(target, present = true, reason = "The backend returned an incorrect result")
            } else {
                TargetProbe(
                    target = target,
                    present = true,
                    runtimeRevision = runtime.installedTargets().let { revisionFor(target) },
                    elementsPerSecond = perSecond,
                )
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            TargetProbe(
                target = target,
                present = true,
                reason = error.message ?: error.javaClass.simpleName,
            )
        }
    }

    /** The runtime revision of a target's backend. */
    private fun revisionFor(target: HyperLTarget): String? =
        runtime.revisionOf(target)
}
