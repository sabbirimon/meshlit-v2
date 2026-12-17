package com.meshlit.core.inference.models

import org.junit.Assert.*
import org.junit.Test

class StopSequenceFilterTest {
    @Test fun textWithoutStopSequencesPassesThroughUnchanged(){
        val filter=StopSequenceFilter(emptyList())
        assertEquals("hello ",filter.add("hello "))
        assertEquals("world",filter.add("world"))
        assertEquals("",filter.flush())
    }
    @Test fun aStopSequenceInsideOneChunkIsCut(){
        val filter=StopSequenceFilter(listOf("END"))
        assertEquals("before ",filter.add("before END after"))
        assertTrue(filter.stopped)
        assertEquals("END",filter.matchedStop)
    }
    @Test fun aStopSequenceSplitAcrossChunksIsStillCaught(){
        val filter=StopSequenceFilter(listOf("END"))
        // "E" then "N" then "D" — the sequence spans three chunks.
        assertEquals("",filter.add("E"))
        assertEquals("",filter.add("N"))
        assertEquals("",filter.add("D"))
        assertTrue("the split sequence must be detected",filter.stopped)
        assertEquals("END",filter.matchedStop)
    }
    @Test fun theHeldBackTailIsReleasedOnFlush(){
        // "ST" is a proper prefix of "STOP", so it is held back until
        // the rest of the text shows it cannot be a stop sequence.
        val filter=StopSequenceFilter(listOf("STOP"))
        assertEquals("hello ",filter.add("hello ST"))
        assertEquals("ST",filter.flush())
        assertEquals("hello ST",filter.emittedText())
    }
    @Test fun textThatCannotStartAStopIsReleasedImmediately(){
        // Nothing in "hello" can begin "STOP", so nothing is withheld.
        val filter=StopSequenceFilter(listOf("STOP"))
        assertEquals("hello",filter.add("hello"))
        assertEquals("",filter.flush())
        assertEquals("hello",filter.emittedText())
    }
    @Test fun theEarliestStopSequenceWins(){
        val filter=StopSequenceFilter(listOf("BBB","AAA"))
        val out=filter.add("xAAAyBBBz")
        assertEquals("x",out)
        assertEquals("AAA",filter.matchedStop)
    }
    @Test fun emittedTextIsTheFullPrefixBeforeTheStop(){
        val filter=StopSequenceFilter(listOf("END"))
        filter.add("the answer")
        filter.add("END")
        assertEquals("the answer",filter.emittedText())
    }
    @Test fun blankStopSequencesAreIgnored(){
        val filter=StopSequenceFilter(listOf("","   ","OK"))
        assertEquals("fine ",filter.add("fine "))
        assertFalse(filter.stopped)
        filter.add("OK")
        assertTrue(filter.stopped)
        assertEquals("OK",filter.matchedStop)
    }
    @Test fun aDisabledFilterEmitsEverything(){
        val filter=StopSequenceFilter.disabled()
        assertEquals("anything",filter.add("anything"))
        assertFalse(filter.stopped)
    }
    @Test fun stopSequencesLongerThanTheTextDoNotTrigger(){
        val filter=StopSequenceFilter(listOf("LONGSTOP"))
        assertEquals("short",filter.add("short"))
        assertFalse(filter.stopped)
    }
}
