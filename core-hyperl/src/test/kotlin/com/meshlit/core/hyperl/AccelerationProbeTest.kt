// SPDX-License-Identifier: LicenseRef-HyperL-Community-1.0
// Earlier Apache-2.0 rights remain; see core-hyperl/LICENSE and NOTICE.
package com.meshlit.core.hyperl

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class AccelerationProbeTest {
    /** A backend that records whether it was asked to run anything. */
    private class RecordingBackend(
        override val target: HyperLTarget,
        override val runtimeRevision: String = "test/1",
        private val fail: Boolean = false,
    ) : HyperLBackend {
        var ran = false
        override suspend fun execute(program: HyperLProgram, inputs: Map<String, FloatArray>): FloatArray {
            ran = true
            if (fail) error("the driver refused the kernel")
            val x = inputs.getValue("x")
            val y = inputs.getValue("y")
            return FloatArray(x.size) { x[it] + y[it] }
        }
    }

    @Test fun onlyRegisteredTargetsAreProbed() = runBlocking {
        val cpu = RecordingBackend(HyperLTarget.CPU_REFERENCE)
        val runtime = HyperLRuntime(listOf(cpu))
        val report = AccelerationProbe(runtime).probe()
        assertEquals(listOf(HyperLTarget.CPU_REFERENCE), report.presentTargets)
        assertFalse(report.presentTargets.contains(HyperLTarget.CUDA))
        assertFalse(report.presentTargets.contains(HyperLTarget.METAL))
    }
    @Test fun anUnregisteredTargetIsNeverClaimed() = runBlocking {
        val runtime = HyperLRuntime(listOf(RecordingBackend(HyperLTarget.CPU_REFERENCE)))
        val probe = AccelerationProbe(runtime).probeTarget(HyperLTarget.CUDA)
        assertFalse("an absent target must not be reported as present", probe.present)
        assertNotNull(probe.reason)
    }
    @Test fun aWorkingTargetIsReportedWithItsSpeed() = runBlocking {
        val backend = RecordingBackend(HyperLTarget.CPU_REFERENCE)
        val report = AccelerationProbe(HyperLRuntime(listOf(backend))).probe()
        val probe = report.targets.single()
        assertTrue(probe.present)
        assertTrue(backend.ran)
        assertNotNull(probe.elementsPerSecond)
        assertTrue(probe.elementsPerSecond!! > 0.0)
        assertEquals("test/1", probe.runtimeRevision)
    }
    @Test fun aFailingBackendIsPresentButUnusable() = runBlocking {
        val backend = RecordingBackend(HyperLTarget.CUDA, fail = true)
        val probe = AccelerationProbe(HyperLRuntime(listOf(backend))).probeTarget(HyperLTarget.CUDA)
        assertTrue("the driver exists even though the kernel failed", probe.present)
        assertNotNull(probe.reason)
        assertNull(probe.elementsPerSecond)
    }
    @Test fun aBackendThatReturnsTheWrongShapeIsRejected() = runBlocking {
        val backend = object : HyperLBackend {
            override val target = HyperLTarget.CPU_REFERENCE
            override val runtimeRevision = "test/1"
            override suspend fun execute(program: HyperLProgram, inputs: Map<String, FloatArray>) =
                FloatArray(1) { 0f }
        }
        val probe = AccelerationProbe(HyperLRuntime(listOf(backend))).probeTarget(HyperLTarget.CPU_REFERENCE)
        assertTrue(probe.present)
        assertNotNull(probe.reason)
        assertTrue(probe.reason!!.contains("incorrect"))
    }
    @Test fun theFastestWorkingTargetIsChosen() = runBlocking {
        val slow = RecordingBackend(HyperLTarget.CPU_REFERENCE)
        val fast = RecordingBackend(HyperLTarget.METAL)
        val report = AccelerationProbe(HyperLRuntime(listOf(slow, fast))).probe()
        assertNotNull(report.fastest)
        assertEquals(2, report.presentTargets.size)
    }
    @Test fun theReportNeverCarriesAnUnmeasuredVramFigure() = runBlocking {
        val report = AccelerationProbe(HyperLRuntime(listOf(RecordingBackend(HyperLTarget.CPU_REFERENCE)))).probe()
        report.targets.forEach { assertNull("an unmeasured VRAM figure must stay null", it.vramBytes) }
    }
    @Test fun anEmptyRuntimeReportsNothingPresent() = runBlocking {
        val report = AccelerationProbe(HyperLRuntime(listOf())).probe()
        assertTrue(report.presentTargets.isEmpty())
        assertNull(report.fastest)
        assertTrue(report.summary().contains("No acceleration target"))
    }
    @Test fun theSummaryNamesThePresentTargets() = runBlocking {
        val report = AccelerationProbe(HyperLRuntime(listOf(RecordingBackend(HyperLTarget.CPU_REFERENCE)))).probe()
        assertTrue(report.summary().contains("cpu reference"))
    }
}
