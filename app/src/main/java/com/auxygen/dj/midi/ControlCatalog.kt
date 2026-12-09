package com.auxygen.dj.midi

/** How the user operates a control during MIDI learn. */
enum class Gesture { PRESS, TOUCH, MOVE, TURN }

data class ControlDef(
    val id: String,
    val name: String,
    val gesture: Gesture,
    val prompt: String,
    /** Id of the SHIFT button that must be held, or null. */
    val shiftOf: String? = null,
    /** Hardware-only control (volume knobs etc.): mapped for completeness, ignored by the engine. */
    val hardware: Boolean = false,
    /** Ask whether the button lights up when we send it its own message. */
    val hasLed: Boolean = false,
)

/**
 * Every labelled control of the DJControl Inpulse 200 MK2, in the order the learn screen
 * walks through them. Controls that aren't on the hardware are skipped by the user ("Not on
 * my controller"). Pads: only pad 1 and pad 8 of each mode are asked; pads 2–7 are inferred
 * when the numbering is linear, otherwise they're asked too.
 */
object ControlCatalog {
    const val PAD_MODES = 4

    fun build(): List<ControlDef> = deck("A") + deck("B") + mixer()

    private fun deck(d: String): List<ControlDef> {
        val p = "deck$d"
        val shift = "$p.shift"
        val n = "Deck $d"
        val out = mutableListOf<ControlDef>()
        fun press(id: String, label: String, prompt: String = "Press and release $label", led: Boolean = true) =
            out.add(ControlDef("$p.$id", "$n $label", Gesture.PRESS, prompt, hasLed = led))
        fun shiftPress(id: String, label: String) =
            out.add(ControlDef("$p.shift.$id", "$n SHIFT + $label", Gesture.PRESS, "Hold Deck $d SHIFT, then press and release $label", shiftOf = shift))
        fun move(id: String, label: String, prompt: String) = out.add(ControlDef("$p.$id", "$n $label", Gesture.MOVE, prompt))

        out.add(ControlDef(shift, "$n SHIFT", Gesture.PRESS, "Press and release Deck $d SHIFT"))
        press("play", "PLAY")
        press("cue", "CUE")
        press("sync", "SYNC")
        press("pfl", "headphone cue (PFL)", "Press and release Deck $d's headphone/cue button (in the mixer, above the channel fader)")
        press("load", "LOAD", "Press and release the LOAD button for Deck $d")
        press("vinyl", "VINYL")
        press("loopIn", "LOOP IN")
        press("loopOut", "LOOP OUT")
        for (m in 1..PAD_MODES) press("mode$m", "pad mode button $m", "Press and release pad mode button $m (counting left to right, as printed: HOT CUE, ROLL, FX, SAMPLER…)")
        for (m in 1..PAD_MODES) {
            out.add(ControlDef("$p.mode$m.pad1", "$n mode $m pad 1", Gesture.PRESS, "Select pad mode $m, then press pad 1 (top left)", hasLed = true))
            out.add(ControlDef("$p.mode$m.pad8", "$n mode $m pad 8", Gesture.PRESS, "Still in pad mode $m, press pad 8 (bottom right)", hasLed = true))
            out.add(ControlDef("$p.mode$m.shift.pad1", "$n mode $m SHIFT + pad 1", Gesture.PRESS, "Pad mode $m: hold SHIFT and press pad 1", shiftOf = shift))
            out.add(ControlDef("$p.mode$m.shift.pad8", "$n mode $m SHIFT + pad 8", Gesture.PRESS, "Pad mode $m: hold SHIFT and press pad 8", shiftOf = shift))
        }
        out.add(ControlDef("$p.jog.touch", "$n jog touch", Gesture.TOUCH, "Rest your hand on top of the Deck $d jog wheel, then lift it"))
        out.add(ControlDef("$p.jog.turnTop", "$n jog turn (top)", Gesture.TURN, "Touching the top, turn the Deck $d jog wheel back and forth"))
        out.add(ControlDef("$p.jog.turnSide", "$n jog turn (side)", Gesture.TURN, "Without touching the top, spin the Deck $d jog wheel by its outer edge both ways"))
        out.add(ControlDef("$p.shift.jog.turnTop", "$n SHIFT + jog turn", Gesture.TURN, "Hold SHIFT and turn the Deck $d jog wheel (top) both ways", shiftOf = shift))
        move("pitch", "pitch fader", "Move the Deck $d pitch (tempo) fader from one end to the other")
        move("volume", "channel fader", "Move the Deck $d channel volume fader from bottom to top")
        move("gain", "GAIN knob", "Turn the Deck $d GAIN knob fully left and fully right")
        move("eqHigh", "EQ HIGH / TREBLE", "Turn the Deck $d HIGH (treble) knob fully left and fully right")
        move("eqMid", "EQ MID", "Turn the Deck $d MID knob fully left and fully right")
        move("eqLow", "EQ LOW / BASS", "Turn the Deck $d LOW (bass) knob fully left and fully right")
        move("filter", "FILTER", "Turn the Deck $d FILTER knob fully left and fully right")
        shiftPress("play", "PLAY")
        shiftPress("cue", "CUE")
        shiftPress("sync", "SYNC")
        shiftPress("load", "LOAD")
        shiftPress("vinyl", "VINYL")
        shiftPress("loopIn", "LOOP IN")
        shiftPress("loopOut", "LOOP OUT")
        for (m in 1..PAD_MODES) shiftPress("mode$m", "pad mode button $m")
        return out
    }

    private fun mixer(): List<ControlDef> = listOf(
        ControlDef("mixer.crossfader", "Crossfader", Gesture.MOVE, "Move the crossfader from one end to the other"),
        ControlDef("mixer.browse.turn", "Browse knob turn", Gesture.TURN, "Turn the browse knob a few clicks each way"),
        ControlDef("mixer.browse.push", "Browse knob push", Gesture.PRESS, "Push the browse knob"),
        ControlDef("mixer.shift.browse.turn", "SHIFT + browse turn", Gesture.TURN, "Hold Deck A SHIFT and turn the browse knob each way", shiftOf = "deckA.shift"),
        ControlDef("mixer.shift.browse.push", "SHIFT + browse push", Gesture.PRESS, "Hold Deck A SHIFT and push the browse knob", shiftOf = "deckA.shift"),
        ControlDef("mixer.assistant", "ASSISTANT button", Gesture.PRESS, "Press and release the ASSISTANT button", hasLed = true),
        ControlDef("mixer.masterVolume", "MASTER volume (hardware)", Gesture.MOVE, "Turn the MASTER volume knob fully both ways (sound card only; the app will ignore it)", hardware = true),
        ControlDef("mixer.headphoneVolume", "HEADPHONE volume (hardware)", Gesture.MOVE, "Turn the HEADPHONE volume knob fully both ways (the app will ignore it)", hardware = true),
        ControlDef("mixer.headphoneMaster", "Headphone MASTER button (hardware)", Gesture.PRESS, "Press the headphone MASTER button (the app will ignore it)", hardware = true, hasLed = true),
    )

    /** For a "…padN" id, returns (prefix, N), e.g. ("deckA.mode2.shift.pad", 8). */
    fun padParts(id: String): Pair<String, Int>? {
        val m = Regex("""^(.*\.pad)(\d)$""").find(id) ?: return null
        return m.groupValues[1] to m.groupValues[2].toInt()
    }
}
