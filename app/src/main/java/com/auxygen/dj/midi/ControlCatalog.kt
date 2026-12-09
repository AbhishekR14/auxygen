package com.auxygen.dj.midi

/** How the user operates a control during MIDI learn. */
enum class Gesture {
    PRESS, TOUCH, MOVE, TURN,
    /** Output-only light (no button): the app sweeps LED addresses and the user says which one lit. */
    LED,
}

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
    /** Which part of the controller it's on (for the test screen layout): "deckA", "deckB" or "mixer". */
    val section: String = id.substringBefore('.'),
)

/**
 * Every control of the DJControl Inpulse 200 MK2, matched to the printed labels, in the order
 * the learn screen walks through them. Secondary labels (printed under/next to a button) are
 * the SHIFT functions: LOOP→VINYL, 1/2→IN, X2→OUT, HOT CUE→FX, STEMS→SAMPLER, jog→SEARCH.
 *
 * Layout per deck: ▶/II, CUE, SYNC, SHIFT · LOOP, 1/2, X2 · HOT CUE, STEMS (pad modes) ·
 * 4 pads (1 2 / 3 4) · jog wheel · TEMPO fader · beat-align arrows (FWD+ / REV−) and tempo
 * arrows under the fader (lights only). Mixer per channel: LOAD, GAIN, HIGH, LOW, FILTER,
 * headphone cue, channel fader. Centre: BROWSER (turn/push), ASSIST./PREP., MASTER and
 * HEADPHONES knobs, MASTER button, BEATMATCH GUIDE button, crossfader.
 *
 * Only pad 1 and pad 4 of each mode are asked; pads 2–3 are inferred when the numbering is
 * linear, otherwise they're asked too.
 */
object ControlCatalog {
    const val PADS = 4

    /** Pad modes: (id, label, how to select it). FX and SAMPLER are the SHIFT functions of the mode buttons. */
    private val padModes = listOf(
        Triple("hotcue", "HOT CUE", "Press HOT CUE"),
        Triple("fx", "FX", "Hold SHIFT and press HOT CUE (FX), then let go of SHIFT"),
        Triple("stems", "STEMS", "Press STEMS"),
        Triple("sampler", "SAMPLER", "Hold SHIFT and press STEMS (SAMPLER), then let go of SHIFT"),
    )

    fun build(): List<ControlDef> = deck("A", 1) + deck("B", 2) + mixer()

    fun deckName(id: String): String = when {
        id.startsWith("deckA") -> "Deck 1"
        id.startsWith("deckB") -> "Deck 2"
        else -> "Mixer"
    }

    private fun deck(d: String, num: Int): List<ControlDef> {
        val p = "deck$d"
        val shift = "$p.shift"
        val n = "Deck $num"
        val out = mutableListOf<ControlDef>()
        fun press(id: String, label: String, prompt: String = "Press and release $label on deck $num", led: Boolean = true) =
            out.add(ControlDef("$p.$id", "$n $label", Gesture.PRESS, prompt, hasLed = led))
        fun shiftPress(id: String, label: String, prompt: String, led: Boolean = false) =
            out.add(ControlDef("$p.shift.$id", "$n $label", Gesture.PRESS, "Hold SHIFT on deck $num, then $prompt", shiftOf = shift, hasLed = led))
        fun move(id: String, label: String, prompt: String) = out.add(ControlDef("$p.$id", "$n $label", Gesture.MOVE, prompt))
        fun led(id: String, label: String, where: String) =
            out.add(ControlDef("$p.led.$id", "$n $label light", Gesture.LED, "Watch $where on deck $num. Lights will blink one by one: tap \"That one!\" when this one lights."))

        // Transport row
        press("shift", "SHIFT", led = true)
        press("play", "▶/II (PLAY)")
        press("cue", "CUE")
        press("sync", "SYNC")
        shiftPress("play", "SHIFT + ▶/II", "press ▶/II")
        shiftPress("cue", "SHIFT + CUE", "press CUE")
        shiftPress("sync", "SHIFT + SYNC", "press SYNC")

        // Loop section: LOOP (VINYL), 1/2 (IN), X2 (OUT)
        press("loop", "LOOP", "Press and release the round LOOP button on deck $num")
        press("loopHalf", "1/2", "Press and release 1/2 (next to LOOP) on deck $num")
        press("loopDouble", "X2", "Press and release X2 on deck $num")
        shiftPress("vinyl", "VINYL (SHIFT + LOOP)", "press LOOP (VINYL)", led = true)
        shiftPress("loopIn", "loop IN (SHIFT + 1/2)", "press 1/2 (IN)")
        shiftPress("loopOut", "loop OUT (SHIFT + X2)", "press X2 (OUT)")

        // Pad modes and pads
        press("mode.hotcue", "HOT CUE", "Press and release HOT CUE on deck $num")
        press("mode.stems", "STEMS", "Press and release STEMS on deck $num")
        shiftPress("mode.fx", "FX (SHIFT + HOT CUE)", "press HOT CUE (FX)", led = true)
        shiftPress("mode.sampler", "SAMPLER (SHIFT + STEMS)", "press STEMS (SAMPLER)", led = true)
        for ((mode, label, select) in padModes) {
            out.add(ControlDef("$p.$mode.pad1", "$n $label pad 1", Gesture.PRESS, "$select. Then press pad 1 (top left).", hasLed = true))
            out.add(ControlDef("$p.$mode.pad$PADS", "$n $label pad $PADS", Gesture.PRESS, "Still in $label mode, press pad $PADS (bottom right)", hasLed = true))
            out.add(ControlDef("$p.$mode.shift.pad1", "$n $label SHIFT + pad 1", Gesture.PRESS, "$label mode: hold SHIFT and press pad 1", shiftOf = shift))
            out.add(ControlDef("$p.$mode.shift.pad$PADS", "$n $label SHIFT + pad $PADS", Gesture.PRESS, "$label mode: hold SHIFT and press pad $PADS", shiftOf = shift))
        }

        // Jog wheel and tempo
        out.add(ControlDef("$p.jog.touch", "$n jog touch", Gesture.TOUCH, "Rest your hand on top of the deck $num jog wheel, then lift it"))
        out.add(ControlDef("$p.jog.turnTop", "$n jog turn (top)", Gesture.TURN, "Touching the top, turn the deck $num jog wheel back and forth"))
        out.add(ControlDef("$p.jog.turnSide", "$n jog turn (side)", Gesture.TURN, "Without touching the top, spin the deck $num jog wheel by its outer edge both ways"))
        out.add(ControlDef("$p.shift.jog.search", "$n SEARCH (SHIFT + jog)", Gesture.TURN, "Hold SHIFT and turn the deck $num jog wheel both ways (SEARCH)", shiftOf = shift))
        move("tempo", "TEMPO fader", "Move the deck $num TEMPO fader from + to − end to end")

        // Mixer channel strip
        press("load", "LOAD", "Press and release LOAD for deck $num (top of the mixer)")
        shiftPress("load", "SHIFT + LOAD", "press LOAD")
        move("gain", "GAIN", "Turn the deck $num GAIN knob fully left and fully right")
        move("eqHigh", "HIGH", "Turn the deck $num HIGH knob fully left and fully right")
        move("eqLow", "LOW", "Turn the deck $num LOW knob fully left and fully right")
        move("filter", "FILTER", "Turn the deck $num FILTER knob fully left and fully right")
        press("pfl", "headphone cue 🎧", "Press and release the headphone 🎧 button for deck $num (next to FILTER)")
        move("volume", "channel fader", "Move the deck $num channel fader from bottom to top")

        // Lights without buttons
        led("beatAlignFwd", "beat align FWD+ arrow", "the FWD+ arrow beside the jog wheel")
        led("beatAlignRev", "beat align REV− arrow", "the REV− arrow beside the jog wheel")
        led("tempoUp", "tempo arrow (− side)", "the arrows under the TEMPO fader (the one pointing to −)")
        led("tempoDown", "tempo arrow (+ side)", "the arrows under the TEMPO fader (the one pointing to +)")
        return out.map { it.copy(section = p) }
    }

    private fun mixer(): List<ControlDef> = listOf(
        ControlDef("mixer.crossfader", "Crossfader", Gesture.MOVE, "Move the crossfader from one end to the other"),
        ControlDef("mixer.browse.turn", "BROWSER turn", Gesture.TURN, "Turn the BROWSER knob a few clicks each way"),
        ControlDef("mixer.browse.push", "BROWSER push", Gesture.PRESS, "Push the BROWSER knob"),
        ControlDef("mixer.shift.browse.turn", "SHIFT + BROWSER turn", Gesture.TURN, "Hold deck 1 SHIFT and turn the BROWSER knob each way", shiftOf = "deckA.shift"),
        ControlDef("mixer.shift.browse.push", "SHIFT + BROWSER push", Gesture.PRESS, "Hold deck 1 SHIFT and push the BROWSER knob", shiftOf = "deckA.shift"),
        ControlDef("mixer.assist", "ASSIST./PREP.", Gesture.PRESS, "Press and release the round ASSIST./PREP. button", hasLed = true),
        ControlDef("mixer.beatmatchGuide", "BEATMATCH GUIDE", Gesture.PRESS, "Press and release the BEATMATCH GUIDE (◀▶) button", hasLed = true),
        ControlDef("mixer.headphoneMaster", "MASTER button (headphones)", Gesture.PRESS, "Press the MASTER button next to the HEADPHONES knob (sound card only; the app will ignore it)", hardware = true, hasLed = true),
        ControlDef("mixer.masterVolume", "MASTER knob", Gesture.MOVE, "Turn the MASTER knob fully both ways (sound card only; the app will ignore it)", hardware = true),
        ControlDef("mixer.headphoneVolume", "HEADPHONES knob", Gesture.MOVE, "Turn the HEADPHONES knob fully both ways (sound card only; the app will ignore it)", hardware = true),
    )

    /** For a "…padN" id, returns (prefix, N), e.g. ("deckA.fx.shift.pad", 4). */
    fun padParts(id: String): Pair<String, Int>? {
        val m = Regex("""^(.*\.pad)(\d)$""").find(id) ?: return null
        return m.groupValues[1] to m.groupValues[2].toInt()
    }
}
