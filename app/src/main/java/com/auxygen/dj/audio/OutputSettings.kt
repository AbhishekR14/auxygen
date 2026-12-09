package com.auxygen.dj.audio

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Where the MASTER (speaker) mix goes. The headphone cue always stays on the controller's
 * channels 3–4. Device ids change on every reconnect, so the choice is stored by kind and
 * name and resolved against whatever is connected right now.
 */
class OutputSettings(context: Context) {
    enum class Kind { CONTROLLER, PHONE_SPEAKER, BLUETOOTH, OTHER }

    data class Choice(val kind: Kind, val name: String = "") {
        fun matches(d: OutputDevice): Boolean = when (kind) {
            Kind.CONTROLLER -> d.isInpulse
            Kind.PHONE_SPEAKER -> d.isBuiltinSpeaker
            Kind.BLUETOOTH -> d.isBluetooth && d.product == name
            Kind.OTHER -> d.product == name && d.isMasterCandidate
        }

        companion object {
            fun of(d: OutputDevice) = when {
                d.isInpulse -> Choice(Kind.CONTROLLER)
                d.isBuiltinSpeaker -> Choice(Kind.PHONE_SPEAKER)
                d.isBluetooth -> Choice(Kind.BLUETOOTH, d.product)
                else -> Choice(Kind.OTHER, d.product)
            }
        }
    }

    private val prefs = context.getSharedPreferences("output", Context.MODE_PRIVATE)
    private val _master = MutableStateFlow(
        Choice(
            runCatching { Kind.valueOf(prefs.getString("masterKind", Kind.CONTROLLER.name)!!) }.getOrDefault(Kind.CONTROLLER),
            prefs.getString("masterName", "") ?: "",
        )
    )
    val master: StateFlow<Choice> = _master

    fun setMaster(c: Choice) {
        _master.value = c
        prefs.edit().putString("masterKind", c.kind.name).putString("masterName", c.name).apply()
    }

    /** The connected device for the saved choice, or null if it isn't connected right now. */
    fun resolve(outputs: List<OutputDevice>): OutputDevice? = outputs.firstOrNull { master.value.matches(it) }
}
