package com.meshlit.hyperl

import com.meshlit.core.hyperl.AccelerationProbe
import com.meshlit.core.hyperl.HyperLCpuBackend
import com.meshlit.core.hyperl.HyperLRuntime

/**
 * The acceleration probe the app runs.
 *
 * The probe answers the question a user sizing a vLLM deployment
 * actually has: *what can this machine accelerate?* vLLM runs on
 * CUDA, ROCm, Vulkan, Metal and SYCL, so those are the targets worth
 * probing — plus the CPU, as the baseline every other number is
 * measured against.
 *
 * Only the CPU reference backend is registered on Android. The
 * probe therefore reports CUDA, ROCm, Metal and the rest as
 * *absent* — which is the truth: no adapter is installed for them,
 * and naming a target never creates a driver. A user who reads
 * "CUDA: absent" learns the truth; a user who read a fabricated
 * VRAM figure would size a server wrongly.
 *
 * When a real accelerator adapter is added, it is registered here
 * and the probe picks it up with no other change.
 */
class AccelerationProbeHolder(
    budgetBytes: Long = com.meshlit.core.hyperl.HyperLAdmission.DEFAULT_BUDGET,
) {
    private val runtime = HyperLRuntime(
        backends = listOf(HyperLCpuBackend(budgetBytes)),
        maxConcurrentExecutions = 1,
    )

    /** The probe. */
    val probe = AccelerationProbe(runtime)

    /** The runtime, so a future adapter can be registered alongside the CPU one. */
    val hyperlRuntime: HyperLRuntime get() = runtime
}
