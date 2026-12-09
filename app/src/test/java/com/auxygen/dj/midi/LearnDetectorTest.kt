package com.auxygen.dj.midi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnDetectorTest {
    private fun cc(ch: Int, n: Int, v: Int) = MidiMessage(0, 0xB0 or (ch - 1), n, v, 3)
    private fun note(ch: Int, n: Int, v: Int) = MidiMessage(0, 0x90 or (ch - 1), n, v, 3)

    @Test fun buttonPressAndRelease() {
        val d = LearnDetector.detectPress(note(2, 7, 127))!!
        assertEquals("note", d.msg); assertEquals(2, d.channel); assertEquals(7, d.number)
        assertTrue(LearnDetector.isRelease(note(2, 7, 0), d))
        assertTrue(LearnDetector.isRelease(MidiMessage(0, 0x81, 7, 64, 3), d))
        assertFalse(LearnDetector.isRelease(note(2, 8, 0), d))
        assertNull(LearnDetector.detectPress(note(2, 7, 0)))
    }

    @Test fun fourteenBitFaderLikeThePhase0Report() {
        // Report: CC ch1 #0x04 / #0x24 always arrive together, MSB first.
        val msgs = (0..127 step 3).flatMap { v -> listOf(cc(1, 0x04, v), cc(1, 0x24, (v * 7) and 0x7F)) } +
            listOf(cc(1, 0x04, 127), cc(1, 0x24, 127))
        val d = LearnDetector.detectContinuous(msgs, Gesture.MOVE)!!
        assertEquals("absolute14", d.behaviour)
        assertEquals(0x04, d.number); assertEquals(0x24, d.lsb)
        assertFalse(d.lsbFirst)
        assertTrue(d.complete)
    }

    @Test fun partialSweepIsNotComplete() {
        val msgs = (40..80).flatMap { v -> listOf(cc(2, 0x08, v), cc(2, 0x28, 0)) }
        val d = LearnDetector.detectContinuous(msgs, Gesture.MOVE)!!
        assertEquals("absolute14", d.behaviour)
        assertFalse(d.complete)
    }

    @Test fun relativeEncoderLikeTheBrowseKnob() {
        // Report: CC ch1 #0x01 only ever sent 1 and 127.
        val msgs = listOf(1, 1, 1, 127, 127, 127, 1).map { cc(1, 0x01, it) }
        val d = LearnDetector.detectContinuous(msgs, Gesture.TURN)!!
        assertEquals("relative2c", d.behaviour)
        assertTrue(d.complete)
    }

    @Test fun offset64Encoder() {
        val msgs = listOf(65, 65, 66, 63, 62, 63).map { cc(3, 0x0A, it) }
        val d = LearnDetector.detectContinuous(msgs, Gesture.TURN)!!
        assertEquals("relative64", d.behaviour)
        assertTrue(d.complete)
    }

    @Test fun plain7bitKnob() {
        val msgs = (0..127).map { cc(2, 0x10, it) }
        val d = LearnDetector.detectContinuous(msgs, Gesture.MOVE)!!
        assertEquals("absolute7", d.behaviour)
        assertTrue(d.complete)
    }

    @Test fun padInference() {
        val p1 = MappedControl("deckA.mode1.pad1", "pad 1", "note", 6, 0x00, "button", led = LedAddr("note", 6, 0x00))
        val p8 = p1.copy(id = "deckA.mode1.pad8", number = 0x07)
        val inferred = LearnDetector.inferPads(p1, p8, { "pad $it" }, { "deckA.mode1.pad$it" })
        assertNotNull(inferred)
        assertEquals(6, inferred!!.size)
        assertEquals(0x01, inferred.first().number)
        assertEquals(0x06, inferred.last().led!!.number)
        assertNull(LearnDetector.inferPads(p1, p8.copy(number = 0x10), { "" }, { "" }))
    }

    @Test fun flatTableHas14BitFlags() {
        val m = ControllerMapping(controls = listOf(
            MappedControl("x", "x", "cc", 1, 0x04, "absolute14", lsb = 0x24),
        ))
        val f = m.toFlat().toList()
        assertEquals(listOf(0, 0xB0, 0x04, 2, 2, 0, 0xB0, 0x24, 2, 1), f)
    }
}
