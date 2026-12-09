package com.auxygen.dj.midi

/** One parsed MIDI message as delivered by native (see nativeMidiDrain packing). */
data class MidiMessage(val timestampNanos: Long, val status: Int, val data1: Int, val data2: Int, val length: Int) {
    val kind: Int get() = if (status >= 0xF0) status else status and 0xF0
    val channel: Int get() = (status and 0x0F) + 1  // 1-based, as printed on gear
    val isSysex get() = length == 0xFF

    val kindName: String get() = when {
        isSysex -> "SysEx"
        kind == 0x80 -> "NoteOff"
        kind == 0x90 -> "NoteOn"
        kind == 0xA0 -> "PolyAT"
        kind == 0xB0 -> "CC"
        kind == 0xC0 -> "ProgCh"
        kind == 0xD0 -> "ChanAT"
        kind == 0xE0 -> "PitchBend"
        kind == 0xF8 -> "Clock"
        kind == 0xFA -> "Start"
        kind == 0xFC -> "Stop"
        kind == 0xFE -> "ActiveSense"
        else -> "0x%02X".format(status)
    }

    /** Key that identifies the physical control: kind + channel + number. */
    val controlKey: String get() = when {
        isSysex || status >= 0xF0 -> kindName
        kind == 0xE0 || kind == 0xC0 || kind == 0xD0 -> "$kindName ch$channel"
        else -> "$kindName ch$channel #0x%02X".format(data1)
    }

    val value: Int get() = when (kind) {
        0xE0 -> (data2 shl 7) or data1  // 14-bit
        0xC0, 0xD0 -> data1
        else -> data2
    }

    fun hex(): String = when {
        isSysex -> "F0 … F7 (${data1 or (data2 shl 7)} bytes)"
        length == 1 -> "%02X".format(status)
        length == 2 -> "%02X %02X".format(status, data1)
        else -> "%02X %02X %02X".format(status, data1, data2)
    }

    fun describe(): String = when {
        isSysex -> "SysEx ${data1 or (data2 shl 7)} bytes"
        status >= 0xF0 -> kindName
        kind == 0xE0 -> "PitchBend ch$channel value=$value"
        kind == 0xC0 || kind == 0xD0 -> "$kindName ch$channel $data1"
        else -> "$kindName ch$channel #0x%02X (%d) val=%d".format(data1, data1, data2)
    }

    companion object {
        fun fromPacked(ts: Long, p: Long) = MidiMessage(
            timestampNanos = ts,
            status = ((p shr 16) and 0xFF).toInt(),
            data1 = ((p shr 8) and 0xFF).toInt(),
            data2 = (p and 0xFF).toInt(),
            length = ((p shr 24) and 0xFF).toInt(),
        )
    }
}

/** A message plus what the loaded mapping resolved it to (control = -1 if unmapped). */
data class MidiEvent(val msg: MidiMessage, val control: Int, val value: Int) {
    companion object {
        /** Unpacks the triples returned by EngineBridge.midiDrain. */
        fun unpack(drained: LongArray): List<MidiEvent> {
            val out = ArrayList<MidiEvent>(drained.size / 3)
            var i = 0
            while (i + 2 < drained.size) {
                val r = drained[i + 2]
                out += MidiEvent(
                    msg = MidiMessage.fromPacked(drained[i], drained[i + 1]),
                    control = ((r ushr 32) - 1).toInt(),
                    value = r.toInt(),
                )
                i += 3
            }
            return out
        }
    }
}

/** Per-control summary so you can tick off "every control sends MIDI". */
data class ControlStat(
    val key: String,
    val count: Int,
    val lastValue: Int,
    val minValue: Int,
    val maxValue: Int,
    val seenLo: Long = 0,   // bit v set => 7-bit value v (0..63) was seen
    val seenHi: Long = 0,   // bit v-64 set => value v (64..127) was seen
    val firstSeenOrder: Int,
) {
    val distinctValues: Int get() = java.lang.Long.bitCount(seenLo) + java.lang.Long.bitCount(seenHi)

    private fun seen(v: Int) = if (v < 64) (seenLo shr v) and 1L == 1L else (seenHi shr (v - 64)) and 1L == 1L

    /** Heuristic hint for Phase 1 mapping (the MIDI-learn screen records the real behaviour). */
    val hint: String get() = when {
        key.startsWith("NoteOn") || key.startsWith("NoteOff") -> if (distinctValues <= 2) "button" else "velocity pad?"
        key.startsWith("PitchBend") -> "14-bit"
        key.startsWith("CC") -> {
            val values = (0..127).filter { seen(it) }
            val relative = count >= 3 && values.isNotEmpty() && values.all { it in 1..15 || it in 113..127 }
            when {
                relative -> "relative (jog/encoder?)"
                values.size <= 2 && values.containsAll(listOf(0, 127)) -> "CC button"
                else -> "absolute"
            }
        }
        else -> ""
    }

    fun with(v: Int): ControlStat {
        val vv = v and 0x7F
        return copy(
            count = count + 1,
            lastValue = v,
            minValue = minOf(minValue, v),
            maxValue = maxOf(maxValue, v),
            seenLo = if (vv < 64) seenLo or (1L shl vv) else seenLo,
            seenHi = if (vv >= 64) seenHi or (1L shl (vv - 64)) else seenHi,
        )
    }
}
