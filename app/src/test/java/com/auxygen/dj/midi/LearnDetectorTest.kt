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

    @Test fun padInferenceFourPads() {
        val p1 = MappedControl("deckA.hotcue.pad1", "pad 1", "note", 6, 0x00, "button", led = LedAddr("note", 6, 0x00))
        val p4 = p1.copy(id = "deckA.hotcue.pad4", number = 0x03)
        val inferred = LearnDetector.inferPads(p1, p4, 4, { "pad $it" }, { "deckA.hotcue.pad$it" })
        assertNotNull(inferred)
        assertEquals(listOf("deckA.hotcue.pad2", "deckA.hotcue.pad3"), inferred!!.map { it.id })
        assertEquals(0x01, inferred.first().number)
        assertEquals(0x02, inferred.last().led!!.number)
        assertTrue(inferred.all { it.inferred })
        assertNull(LearnDetector.inferPads(p1, p4.copy(number = 0x10), 4, { "" }, { "" }))
        assertNull(LearnDetector.inferPads(p1, p4.copy(channel = 7), 4, { "" }, { "" }))
    }

    @Test fun catalogMatchesTheMk2Layout() {
        val ids = ControlCatalog.build().map { it.id }
        assertEquals("ids must be unique", ids.size, ids.toSet().size)
        // Secondary labels are SHIFT functions.
        listOf("deckA.shift.vinyl", "deckA.shift.loopIn", "deckA.shift.loopOut", "deckA.shift.mode.fx",
            "deckA.shift.mode.sampler", "deckA.shift.jog.search", "deckB.shift.vinyl").forEach { assertTrue(it, it in ids) }
        // 4 pads, 2-band EQ, no mid.
        assertTrue("deckA.hotcue.pad4" in ids)
        assertFalse(ids.any { it.endsWith(".pad8") || it.endsWith("eqMid") })
        // SHIFT must be learned before anything that needs it held.
        val defs = ControlCatalog.build()
        defs.forEachIndexed { i, d ->
            d.shiftOf?.let { s -> assertTrue("${d.id} before $s", defs.indexOfFirst { it.id == s } < i) }
        }
    }

    @Test fun ledOnlyEntriesAreNotInTheInputTable() {
        val m = ControllerMapping(controls = listOf(
            MappedControl("deckA.play", "play", "note", 2, 0x07, "button"),
            MappedControl("deckA.led.beatAlignFwd", "fwd", "note", 2, 0x1E, "led", led = LedAddr("note", 2, 0x1E)),
        ))
        assertEquals(listOf(0, 0x91, 0x07, 0, 1), m.toFlat().toList())
        val back = ControllerMapping.fromJson(m.toJson())
        assertEquals(m.controls, back.controls)
        assertEquals(ControllerMapping.SCHEMA, back.schema)
    }

    @Test fun flatTableHas14BitFlags() {
        val m = ControllerMapping(controls = listOf(
            MappedControl("x", "x", "cc", 1, 0x04, "absolute14", lsb = 0x24),
        ))
        val f = m.toFlat().toList()
        assertEquals(listOf(0, 0xB0, 0x04, 2, 2, 0, 0xB0, 0x24, 2, 1), f)
    }
}
