package com.auxygen.dj.engine

import com.auxygen.dj.midi.ControllerMapping

/**
 * What each mapped control does in the engine, by control id. The engine runs these on the
 * MIDI thread without touching the JVM. Library controls (BROWSER, LOAD) are handled in
 * Kotlin by [DeckEngine] instead. Numbers must match aux::Action in EngineCore.h.
 */
object EngineActions {
    const val NONE = 0
    const val PLAY = 1
    const val CUE = 2
    const val TO_START = 3
    const val JOG_TOUCH = 4
    const val JOG_TOP = 5
    const val JOG_SIDE = 6
    const val JOG_SEARCH = 7
    const val VINYL_TOGGLE = 8
    const val TEMPO = 9
    const val GAIN = 10
    const val EQ_HIGH = 11
    const val EQ_LOW = 12
    const val FILTER = 13
    const val VOLUME = 14
    const val PFL = 15
    const val CROSSFADER = 16
    const val SHIFT = 17
    const val KEY_LOCK_TOGGLE = 18

    private val perDeck = mapOf(
        "play" to PLAY,
        "cue" to CUE,
        "shift.cue" to TO_START,
        "shift" to SHIFT,
        "shift.vinyl" to VINYL_TOGGLE,
        "jog.touch" to JOG_TOUCH,
        "jog.turnTop" to JOG_TOP,
        "jog.turnSide" to JOG_SIDE,
        "shift.jog.search" to JOG_SEARCH,
        "tempo" to TEMPO,
        "gain" to GAIN,
        "eqHigh" to EQ_HIGH,
        "eqLow" to EQ_LOW,
        "filter" to FILTER,
        "volume" to VOLUME,
        "pfl" to PFL,
    )

    /** (action, deck) for a control id, or null if the engine doesn't handle it. */
    fun actionFor(id: String): Pair<Int, Int>? {
        if (id == "mixer.crossfader") return CROSSFADER to 0
        val deck = when {
            id.startsWith("deckA.") -> 0
            id.startsWith("deckB.") -> 1
            else -> return null
        }
        val action = perDeck[id.substringAfter('.')] ?: return null
        return action to deck
    }

    /** [controlIndex, action, deck, maxValue] for every engine control in the mapping. */
    fun table(m: ControllerMapping): IntArray {
        val out = ArrayList<Int>()
        m.controls.forEachIndexed { i, c ->
            if (c.hardware || c.isLedOnly) return@forEachIndexed
            val (action, deck) = actionFor(c.id) ?: return@forEachIndexed
            out += listOf(i, action, deck, c.maxValue)
        }
        return out.toIntArray()
    }
}
