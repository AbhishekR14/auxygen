package com.auxygen.dj.spotify

/** What a controller move does in Spotify remote mode. */
sealed interface RemoteCommand {
    data object TogglePlay : RemoteCommand
    /** Back to the start of the track, or the previous track when already near the start. */
    data object PreviousOrRestart : RemoteCommand
    data object Restart : RemoteCommand
    data object Next : RemoteCommand
    data class Seek(val deltaMs: Long) : RemoteCommand
    data class Browse(val delta: Int) : RemoteCommand
    data object PlaySelected : RemoteCommand
    data object ToggleShuffle : RemoteCommand
    data object CycleRepeat : RemoteCommand
    data class Volume(val fraction: Float) : RemoteCommand
}

/**
 * The Inpulse 200 MK2 layout in remote mode. Both decks do the same thing, so either side works.
 * Ids are the mapping's control ids; values are what the native resolver reports
 * (buttons 0/127, 14-bit faders 0..16383, jogs and BROWSER signed ticks).
 */
object RemoteControls {
    /** One jog revolution (248 ticks) ≈ 20 s. */
    const val MS_PER_TICK = 80L
    /** SHIFT + jog: one revolution ≈ 2:40. */
    const val SEARCH_MS_PER_TICK = 640L
    const val PAD_SKIP_MS = 10_000L

    fun commandFor(id: String, value: Int, maxValue: Int): RemoteCommand? {
        val press = value > 0
        val local = when {
            id.startsWith("deckA.") || id.startsWith("deckB.") -> id.substring(6)
            else -> id
        }
        return when (local) {
            "play" -> if (press) RemoteCommand.TogglePlay else null
            "cue" -> if (press) RemoteCommand.PreviousOrRestart else null
            "shift.cue" -> if (press) RemoteCommand.Restart else null
            "sync" -> if (press) RemoteCommand.Next else null
            "shift.sync" -> if (press) RemoteCommand.PreviousOrRestart else null
            "jog.turnTop", "jog.turnSide" -> if (value != 0) RemoteCommand.Seek(value * MS_PER_TICK) else null
            "shift.jog.search" -> if (value != 0) RemoteCommand.Seek(value * SEARCH_MS_PER_TICK) else null
            "hotcue.pad1" -> if (press) RemoteCommand.ToggleShuffle else null
            "hotcue.pad2" -> if (press) RemoteCommand.CycleRepeat else null
            "hotcue.pad3" -> if (press) RemoteCommand.Seek(-PAD_SKIP_MS) else null
            "hotcue.pad4" -> if (press) RemoteCommand.Seek(PAD_SKIP_MS) else null
            "volume" -> if (maxValue > 0) RemoteCommand.Volume(value.toFloat() / maxValue) else null
            "load" -> if (press) RemoteCommand.PlaySelected else null
            "mixer.browse.turn" -> if (value != 0) RemoteCommand.Browse(value) else null
            "mixer.shift.browse.turn" -> if (value != 0) RemoteCommand.Browse(value * 10) else null
            "mixer.browse.push" -> if (press) RemoteCommand.PlaySelected else null
            else -> null  // crossfader, EQ, filter, gain, tempo, PFL: nothing to do in Spotify
        }
    }

    /** What lights up: the PLAY buttons follow playback, pad 1 = shuffle, pad 2 = repeat. */
    fun leds(playing: Boolean, shuffle: Boolean, repeat: String): Map<String, Boolean> = buildMap {
        for (d in listOf("deckA", "deckB")) {
            put("$d.play", playing)
            put("$d.cue", false)
            put("$d.sync", true)
            put("$d.pfl", false)
            put("$d.hotcue.pad1", shuffle)
            put("$d.hotcue.pad2", repeat != "off")
            put("$d.hotcue.pad3", true)
            put("$d.hotcue.pad4", true)
        }
    }

    /** Shown on the Spotify screen. */
    val LEGEND = listOf(
        "PLAY" to "Play / pause",
        "CUE" to "Restart track, press again for previous",
        "SYNC" to "Next track",
        "Jog wheel" to "Seek (SHIFT + jog: fast)",
        "BROWSER turn" to "Pick a playlist (SHIFT: jump 10)",
        "BROWSER push / LOAD" to "Play the picked playlist",
        "Pad 1 / 2" to "Shuffle / repeat",
        "Pad 3 / 4" to "Back / forward 10 s",
        "Channel fader" to "Spotify volume",
    )
}
