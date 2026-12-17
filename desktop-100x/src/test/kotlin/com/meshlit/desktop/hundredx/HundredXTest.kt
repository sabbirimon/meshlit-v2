package com.meshlit.desktop.hundredx

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The engine's answers, checked from the Kotlin side.
 *
 * These tests need the native library, so they are skipped when it
 * is not built. `scripts/build-desktop-100x.py` builds it, and
 * `scripts/check-100x-parity.sh` runs this suite when it is there.
 */
class HundredXTest {

    private fun engineOrSkip(): Unit {
        if (!HundredX.available) {
            val reason = HundredX.unavailableReason
            // The library is built by the build script, so a missing
            // one is a skipped test rather than a failure.
            org.junit.Assume.assumeTrue("The 100x engine is not built: $reason", false)
        }
    }

    @Test
    fun `the engine reports its version`() {
        engineOrSkip()
        assertEquals(HundredX.EXPECTED_RUNTIME, HundredX.runVersion())
    }

    @Test
    fun `the final message carries the verdict`() {
        engineOrSkip()
        val entry = """{"title":"Glow","verdict":"ship","verdictWhy":"because it works"}"""
        val message = HundredX.finalMessage(entry)
        assertNotNull(message)
        assertTrue(message!!.startsWith("Glow: ready to ship"))
    }

    @Test
    fun `a run with no pitch is refused`() {
        engineOrSkip()
        val entry = """{"title":"Glow","verdict":"ship"}"""
        val verdict = HundredX.verify(entry)
        assertNotNull(verdict)
        assertFalse(verdict!!.mayFinish)
        assertTrue(verdict.errors.any { it.contains("pitch") })
    }

    @Test
    fun `the look-first alerts name their kind`() {
        engineOrSkip()
        val entry = """{"title":"Glow","verdict":"ship"}"""
        val alerts = HundredX.lookFirst(entry)
        assertTrue(alerts.isNotEmpty())
        assertTrue(alerts.all { it.kind.isNotBlank() && it.text.isNotBlank() })
    }

    @Test
    fun `the evidence rule accepts a file and refuses spaces`() {
        engineOrSkip()
        assertTrue(HundredX.evidencePointsAtSomething("shots/final"))
        assertTrue(HundredX.evidencePointsAtSomething("`npm test`"))
        assertTrue(HundredX.evidencePointsAtSomething("0 broken"))
        assertFalse(HundredX.evidencePointsAtSomething("   "))
        assertFalse(HundredX.evidencePointsAtSomething(""))
    }

    @Test
    fun `a bad entry is refused rather than answered`() {
        engineOrSkip()
        assertNull(HundredX.finalMessage("this is not JSON"))
    }
}
