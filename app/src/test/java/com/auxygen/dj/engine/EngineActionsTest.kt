package com.auxygen.dj.engine

import com.auxygen.dj.midi.ControlCatalog
import com.auxygen.dj.midi.ControllerMapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EngineActionsTest {
    private val starter = ControllerMapping.fromJson(File("src/main/assets/mappings/inpulse200mk2.json").readText())

    @Test fun starterMappingParsesAtTheCurrentSchema() {
        assertEquals(ControllerMapping.SCHEMA, starter.schema)
        assertTrue(starter.controls.isNotEmpty())
        // Every id is one the learn screen knows, so learning replaces it cleanly.
        val known = ControlCatalog.build().map { it.id }.toSet() +
            (1..4).flatMap { p -> listOf("deckA", "deckB").flatMap { d -> listOf("$d.hotcue.pad$p", "$d.hotcue.shift.pad$p") } }
        starter.controls.forEach { assertTrue("unknown id ${it.id}", it.id in known) }
        // No two controls share an input address.
        val addrs = starter.controls.map { Triple(it.msg, it.channel, it.number) }
        assertEquals(addrs.size, addrs.toSet().size)
    }

    @Test fun starterMappingDrivesEveryPhase2Control() {
        val table = EngineActions.table(starter).toList().chunked(4)
        val byAction = table.groupBy({ it[1] to it[2] }, { starter.controls[it[0]].id })
        for (deck in 0..1) {
            for (a in listOf(EngineActions.PLAY, EngineActions.CUE, EngineActions.TO_START, EngineActions.JOG_TOUCH,
                EngineActions.JOG_TOP, EngineActions.JOG_SIDE, EngineActions.JOG_SEARCH, EngineActions.TEMPO,
                EngineActions.GAIN, EngineActions.EQ_HIGH, EngineActions.EQ_LOW, EngineActions.FILTER,
                EngineActions.VOLUME, EngineActions.PFL)) {
                assertTrue("deck $deck action $a missing", byAction.containsKey(a to deck))
            }
        }
        assertTrue(byAction.containsKey(EngineActions.CROSSFADER to 0))
        // 14-bit faders get the 14-bit range, buttons 127, encoders 0 (raw deltas).
        val tempo = table.first { starter.controls[it[0]].id == "deckA.tempo" }
        assertEquals(16383, tempo[3])
        assertEquals(127, table.first { starter.controls[it[0]].id == "deckB.play" }[3])
        assertEquals(0, table.first { starter.controls[it[0]].id == "deckA.jog.turnTop" }[3])
    }

    @Test fun libraryAndUnknownControlsAreLeftToKotlin() {
        assertNull(EngineActions.actionFor("mixer.browse.turn"))
        assertNull(EngineActions.actionFor("deckA.load"))
        assertNull(EngineActions.actionFor("deckA.hotcue.pad1"))  // Phase 3
        assertEquals(EngineActions.TO_START to 1, EngineActions.actionFor("deckB.shift.cue"))
        assertEquals(EngineActions.JOG_SEARCH to 0, EngineActions.actionFor("deckA.shift.jog.search"))
    }
}
