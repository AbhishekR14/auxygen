package com.auxygen.dj.midi

import org.json.JSONArray
import org.json.JSONObject

data class LedAddr(val msg: String, val channel: Int, val number: Int, val on: Int = 127, val off: Int = 0)

/**
 * One physical control. [channel] is 1-based as printed in manuals.
 * behaviour: button | absolute7 | absolute14 | relative2c | relative64 | led (output only, see [led])
 * msg: note | cc | pitchbend
 */
data class MappedControl(
    val id: String,
    val name: String,
    val msg: String,
    val channel: Int,
    val number: Int,
    val behaviour: String,
    val lsb: Int? = null,
    val lsbFirst: Boolean = false,
    val hardware: Boolean = false,
    val led: LedAddr? = null,
    val inferred: Boolean = false,
) {
    val isLedOnly: Boolean get() = behaviour == "led"

    fun address(): String = when {
        isLedOnly -> led?.let { "LED ${if (it.msg == "note") "Note" else "CC"} ch${it.channel} #0x%02X".format(it.number) } ?: "LED"
        else -> addressIn()
    }

    private fun addressIn(): String = when (msg) {
        "pitchbend" -> "PitchBend ch$channel"
        else -> "${if (msg == "note") "Note" else "CC"} ch$channel #0x%02X".format(number) +
            (lsb?.let { " + #0x%02X".format(it) } ?: "")
    }

    /** Range of decoded values, used to draw bars in the test screen. */
    val maxValue: Int get() = when (behaviour) {
        "absolute14" -> 16383
        "relative2c", "relative64" -> 0
        else -> if (msg == "pitchbend") 16383 else 127
    }
}

data class ControllerMapping(
    val device: String = "DJControl Inpulse 200 Mk2",
    val controls: List<MappedControl> = emptyList(),
    val skipped: List<String> = emptyList(),
    val schema: Int = SCHEMA,
) {
    fun byId(id: String) = controls.firstOrNull { it.id == id }

    /** Flatten for EngineBridge.mappingLoad: [index, status, data1, role, flags] per entry. */
    fun toFlat(): IntArray {
        val out = ArrayList<Int>()
        controls.forEachIndexed { i, c ->
            val ch = (c.channel - 1) and 0x0F
            when {
                c.isLedOnly -> Unit  // output only, nothing to resolve
                c.msg == "pitchbend" -> out += listOf(i, 0xE0 or ch, 0, ROLE_PITCHBEND, 1)
                c.behaviour == "button" -> out += listOf(i, (if (c.msg == "note") 0x90 else 0xB0) or ch, c.number, ROLE_BUTTON, 1)
                c.behaviour == "absolute14" && c.lsb != null -> {
                    // flags bit0 = emit on this half, bit1 = this is the MSB
                    out += listOf(i, 0xB0 or ch, c.number, ROLE_CC14, 2 or (if (c.lsbFirst) 1 else 0))
                    out += listOf(i, 0xB0 or ch, c.lsb, ROLE_CC14, if (c.lsbFirst) 0 else 1)
                }
                c.behaviour == "relative2c" -> out += listOf(i, 0xB0 or ch, c.number, ROLE_REL2C, 1)
                c.behaviour == "relative64" -> out += listOf(i, 0xB0 or ch, c.number, ROLE_REL64, 1)
                else -> out += listOf(i, 0xB0 or ch, c.number, ROLE_CC7, 1)
            }
        }
        return out.toIntArray()
    }

    fun toJson(): String {
        val root = JSONObject()
        root.put("device", device)
        root.put("schema", SCHEMA)
        root.put("controls", JSONArray().apply {
            controls.forEach { c ->
                put(JSONObject().apply {
                    put("id", c.id)
                    put("name", c.name)
                    put("msg", c.msg)
                    put("channel", c.channel)
                    put("number", c.number)
                    c.lsb?.let { put("lsb", it); put("lsbFirst", c.lsbFirst) }
                    put("behaviour", c.behaviour)
                    if (c.hardware) put("hardware", true)
                    if (c.inferred) put("inferred", true)
                    c.led?.let { l ->
                        put("led", JSONObject().apply {
                            put("msg", l.msg); put("channel", l.channel); put("number", l.number)
                            put("on", l.on); put("off", l.off)
                        })
                    }
                })
            }
        })
        root.put("skipped", JSONArray(skipped))
        return root.toString(2)
    }

    companion object {
        /** 2 = matched to the real MK2 layout (4 pads, 2 pad-mode buttons, 2-band EQ). */
        const val SCHEMA = 2
        const val ROLE_BUTTON = 0
        const val ROLE_CC7 = 1
        const val ROLE_CC14 = 2
        const val ROLE_REL2C = 4
        const val ROLE_PITCHBEND = 5
        const val ROLE_REL64 = 6

        fun fromJson(text: String): ControllerMapping {
            val root = JSONObject(text)
            val arr = root.optJSONArray("controls") ?: JSONArray()
            val controls = (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                MappedControl(
                    id = o.getString("id"),
                    name = o.optString("name", o.getString("id")),
                    msg = o.getString("msg"),
                    channel = o.getInt("channel"),
                    number = o.optInt("number", 0),
                    behaviour = o.getString("behaviour"),
                    lsb = if (o.has("lsb")) o.getInt("lsb") else null,
                    lsbFirst = o.optBoolean("lsbFirst", false),
                    hardware = o.optBoolean("hardware", false),
                    inferred = o.optBoolean("inferred", false),
                    led = o.optJSONObject("led")?.let { l ->
                        LedAddr(l.getString("msg"), l.getInt("channel"), l.getInt("number"), l.optInt("on", 127), l.optInt("off", 0))
                    },
                )
            }
            val sk = root.optJSONArray("skipped") ?: JSONArray()
            return ControllerMapping(
                device = root.optString("device", "DJControl Inpulse 200 Mk2"),
                controls = controls,
                skipped = (0 until sk.length()).map { sk.getString(it) },
                schema = root.optInt("schema", 1),
            )
        }
    }
}
