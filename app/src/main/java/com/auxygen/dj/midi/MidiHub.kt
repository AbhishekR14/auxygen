package com.auxygen.dj.midi

import com.auxygen.dj.engine.EngineBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The single consumer of the native MIDI log queue. Screens subscribe to [events]
 * instead of draining native themselves. (The engine gets its MIDI natively, not from here.)
 */
class MidiHub(scope: CoroutineScope) {
    private val _events = MutableSharedFlow<List<MidiEvent>>(extraBufferCapacity = 64)
    val events: SharedFlow<List<MidiEvent>> = _events

    data class Counters(val open: Boolean = false, val received: Long = 0, val dropped: Long = 0)
    private val _counters = MutableStateFlow(Counters())
    val counters: StateFlow<Counters> = _counters

    init {
        scope.launch {
            var tick = 0
            while (isActive) {
                val batch = MidiEvent.unpack(EngineBridge.midiDrain(4096))
                    .filter { it.msg.status != 0xF8 && it.msg.status != 0xFE }  // clock / active sensing
                if (batch.isNotEmpty()) _events.tryEmit(batch)
                if (tick++ % 10 == 0) {
                    val c = EngineBridge.midiCounters()
                    _counters.value = Counters(c[0] != 0L, c[1], c[2])
                }
                delay(15)
            }
        }
    }
}
