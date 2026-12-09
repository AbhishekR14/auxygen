package com.auxygen.dj.midi

/** What the learn screen thinks a control is, from the messages captured for one step. */
data class Detected(
    val msg: String,          // note | cc | pitchbend
    val channel: Int,         // 1-based
    val number: Int,
    val behaviour: String,    // button | absolute7 | absolute14 | relative2c | relative64
    val lsb: Int? = null,
    val lsbFirst: Boolean = false,
    /** True once the gesture has been fully demonstrated (full sweep, both directions...). */
    val complete: Boolean = false,
    val summary: String = "",
) {
    fun sameAddress(c: MappedControl): Boolean =
        c.msg == msg && c.channel == channel && (msg == "pitchbend" || c.number == number)

    fun toMapped(def: ControlDef, led: LedAddr?) = MappedControl(
        id = def.id, name = def.name, msg = msg, channel = channel, number = number,
        behaviour = behaviour, lsb = lsb, lsbFirst = lsbFirst, hardware = def.hardware, led = led,
    )
}

/** Pure functions so they can be unit-tested on the JVM. */
object LearnDetector {

    /** First press of a button/pad/touch sensor: note-on (or CC) with a non-zero value. */
    fun detectPress(m: MidiMessage): Detected? = when {
        m.kind == 0x90 && m.data2 > 0 ->
            Detected("note", m.channel, m.data1, "button", complete = true,
                summary = "Note ch${m.channel} #0x%02X (button)".format(m.data1))
        m.kind == 0xB0 && m.data2 > 0 ->
            Detected("cc", m.channel, m.data1, "button", complete = true,
                summary = "CC ch${m.channel} #0x%02X (button)".format(m.data1))
        else -> null
    }

    fun isRelease(m: MidiMessage, d: Detected): Boolean {
        val sameNote = (m.kind == 0x90 || m.kind == 0x80) && d.msg == "note"
        val sameCc = m.kind == 0xB0 && d.msg == "cc"
        return (sameNote || sameCc) && m.channel == d.channel && m.data1 == d.number &&
            (m.kind == 0x80 || m.data2 == 0)
    }

    /** Faders, knobs, jog wheels and encoders. */
    fun detectContinuous(msgs: List<MidiMessage>, gesture: Gesture): Detected? {
        val pb = msgs.filter { it.kind == 0xE0 }
        val cc = msgs.filter { it.kind == 0xB0 }
        if (pb.size > cc.size && pb.isNotEmpty()) {
            val ch = pb.groupBy { it.channel }.maxBy { it.value.size }.key
            val v = pb.filter { it.channel == ch }.map { it.value }
            val complete = v.min() <= 1000 && v.max() >= 15383
            return Detected("pitchbend", ch, 0, "absolute14", complete = complete,
                summary = "PitchBend ch$ch, 14-bit, seen ${v.min()}..${v.max()}")
        }
        if (cc.isEmpty()) return null
        val groups = cc.groupBy { it.channel to it.data1 }
        val (ch, num) = groups.maxBy { it.value.size }.key
        val main = groups.getValue(ch to num)
        val partnerNum = when (num) { in 0..31 -> num + 32; in 32..63 -> num - 32; else -> -1 }
        val partner = groups[ch to partnerNum]
        val values = main.map { it.data2 }

        // 14-bit pair: CC n carries the MSB, n+32 the LSB.
        if (partner != null && partner.size * 3 >= main.size) {
            val msb = minOf(num, partnerNum)
            val lsb = maxOf(num, partnerNum)
            val firstMsb = cc.indexOfFirst { it.channel == ch && it.data1 == msb }
            val firstLsb = cc.indexOfFirst { it.channel == ch && it.data1 == lsb }
            val msbVals = groups.getValue(ch to msb).map { it.data2 }
            val complete = msbVals.min() <= 8 && msbVals.max() >= 119
            return Detected("cc", ch, msb, "absolute14", lsb = lsb, lsbFirst = firstLsb in 0 until firstMsb,
                complete = complete,
                summary = "CC ch$ch #0x%02X + #0x%02X, 14-bit, MSB seen %d..%d".format(msb, lsb, msbVals.min(), msbVals.max()))
        }

        val pos = values.count { it in 1..63 }
        val neg = values.count { it in 65..127 }
        val small2c = values.all { it in 1..15 || it in 113..127 }
        val around64 = values.all { it in 48..80 && it != 64 }
        if (values.size >= 3 && small2c && !(gesture == Gesture.MOVE && values.size < 8)) {
            return Detected("cc", ch, num, "relative2c", complete = pos > 0 && neg > 0 && values.size >= 6,
                summary = "CC ch$ch #0x%02X, relative (two's complement), +%d / -%d ticks".format(num, pos, neg))
        }
        if (gesture == Gesture.TURN && values.size >= 3 && around64) {
            val up = values.count { it > 64 }
            val down = values.count { it < 64 }
            return Detected("cc", ch, num, "relative64", complete = up > 0 && down > 0 && values.size >= 6,
                summary = "CC ch$ch #0x%02X, relative (offset 64), +%d / -%d ticks".format(num, up, down))
        }
        val complete = if (gesture == Gesture.TURN) values.size >= 10 else values.min() <= 8 && values.max() >= 119
        return Detected("cc", ch, num, "absolute7", complete = complete,
            summary = "CC ch$ch #0x%02X, absolute 0–127, seen %d..%d".format(num, values.min(), values.max()))
    }

    /**
     * After pad 1 and the last pad of a group are known: if the numbering is linear, returns the
     * pads in between. Returns null when it isn't (then the user is asked for each pad).
     */
    fun inferPads(
        pad1: MappedControl,
        padLast: MappedControl,
        lastIndex: Int,
        nameFor: (Int) -> String,
        idFor: (Int) -> String,
    ): List<MappedControl>? {
        if (pad1.msg != padLast.msg || pad1.channel != padLast.channel || padLast.number - pad1.number != lastIndex - 1) return null
        return (2 until lastIndex).map { k ->
            pad1.copy(
                id = idFor(k),
                name = nameFor(k),
                number = pad1.number + k - 1,
                led = pad1.led?.let { it.copy(number = it.number + k - 1) },
                inferred = true,
            )
        }
    }
}
