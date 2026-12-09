package com.auxygen.dj.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.auxygen.dj.DiagLog
import com.auxygen.dj.app
import com.auxygen.dj.engine.EngineBridge
import com.auxygen.dj.midi.ControlCatalog
import com.auxygen.dj.midi.ControlDef
import com.auxygen.dj.midi.ControllerMapping
import com.auxygen.dj.midi.Detected
import com.auxygen.dj.midi.Gesture
import com.auxygen.dj.midi.LearnDetector
import com.auxygen.dj.midi.LedAddr
import com.auxygen.dj.midi.MappedControl
import com.auxygen.dj.midi.MidiEvent
import com.auxygen.dj.midi.MidiMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Walks through every control in [ControlCatalog], records what the hardware sends and
 * saves it to inpulse200mk2.json after each step (so nothing is lost if the app dies).
 */
class MidiLearnViewModel(app: Application) : AndroidViewModel(app) {
    enum class Phase { LISTEN, LED_CHECK, FINISHED }

    data class UiState(
        val steps: List<ControlDef> = emptyList(),
        val index: Int = 0,
        val phase: Phase = Phase.LISTEN,
        val detected: Detected? = null,
        val captured: List<String> = emptyList(),
        val conflictWith: String? = null,
        val mapping: ControllerMapping = ControllerMapping(),
        val ledCheck: Boolean = true,
        val controllerOpen: Boolean = false,
    ) {
        val current: ControlDef? get() = steps.getOrNull(index)
        fun isDone(id: String) = mapping.byId(id) != null
        fun isSkipped(id: String) = id in mapping.skipped
        val doneCount get() = steps.count { isDone(it.id) }
        val skippedCount get() = steps.count { isSkipped(it.id) }
    }

    private val store = app.app.mappings
    private val hub = app.app.midiHub
    private val controller = app.app.controller

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    private var active = false
    private val buffer = ArrayList<MidiMessage>()
    private var releaseJob: Job? = null
    private var autoSaveJob: Job? = null

    init {
        val mapping = store.mapping.value
        var steps = ControlCatalog.build()
        // Re-insert pad steps that a previous session had to ask for individually.
        steps = steps.flatMap { def ->
            val parts = ControlCatalog.padParts(def.id)
            if (parts != null && parts.second == 8) {
                val extras = (2..7).map { padStep(def, it) }.filter { mapping.byId(it.id) != null && mapping.byId(it.id)?.inferred == false }
                if (extras.isNotEmpty()) extras + def else listOf(def)
            } else listOf(def)
        }
        _state.value = UiState(steps = steps, mapping = mapping)
        _state.update { it.copy(index = firstPending(it, -1) ?: 0) }
        viewModelScope.launch { hub.events.collect { onEvents(it) } }
        viewModelScope.launch { controller.openFlow.collect { n -> _state.update { it.copy(controllerOpen = n != null) } } }
        viewModelScope.launch { store.mapping.collect { m -> _state.update { it.copy(mapping = m) } } }
    }

    fun setActive(a: Boolean) {
        active = a
        if (a) resetCapture()
    }

    fun setLedCheck(on: Boolean) = _state.update { it.copy(ledCheck = on) }

    // ------------------------------------------------------------------ input

    private fun shiftKeys(): Set<Triple<String, Int, Int>> =
        _state.value.mapping.controls.filter { it.id.endsWith(".shift") }.map { Triple(it.msg, it.channel, it.number) }.toSet()

    private fun onEvents(events: List<MidiEvent>) {
        if (!active) return
        val s = _state.value
        val def = s.current ?: return
        if (s.phase != Phase.LISTEN) return
        val ignore = if (def.id.endsWith(".shift")) emptySet() else shiftKeys()
        for (e in events) {
            val m = e.msg
            if (m.status >= 0xF0) continue
            val msgType = if (m.kind == 0x90 || m.kind == 0x80) "note" else if (m.kind == 0xB0) "cc" else "other"
            if (Triple(msgType, m.channel, m.data1) in ignore) continue  // SHIFT being held
            buffer += m
            when (def.gesture) {
                Gesture.PRESS, Gesture.TOUCH -> onPressMessage(def, m)
                Gesture.MOVE, Gesture.TURN -> onContinuousMessage(def)
            }
        }
        _state.update { it.copy(captured = buffer.takeLast(8).map { m -> "${m.hex()}   ${m.describe()}" }) }
    }

    private fun onPressMessage(def: ControlDef, m: MidiMessage) {
        val d = _state.value.detected
        if (d == null) {
            val press = LearnDetector.detectPress(m) ?: return
            setDetected(press)
            // Some buttons never send a release; carry on after a moment anyway.
            releaseJob = viewModelScope.launch { delay(1500); finishPress(def) }
        } else if (LearnDetector.isRelease(m, d)) {
            releaseJob?.cancel()
            finishPress(def)
        }
    }

    private fun onContinuousMessage(def: ControlDef) {
        val d = LearnDetector.detectContinuous(buffer, def.gesture) ?: return
        setDetected(d)
        autoSaveJob?.cancel()
        if (d.complete && _state.value.conflictWith == null) {
            autoSaveJob = viewModelScope.launch { delay(900); save() }
        }
    }

    private fun setDetected(d: Detected) {
        val cur = _state.value.current
        val clash = _state.value.mapping.controls.firstOrNull { it.id != cur?.id && d.sameAddress(it) }
        _state.update { it.copy(detected = d, conflictWith = clash?.name) }
    }

    private fun finishPress(def: ControlDef) {
        val s = _state.value
        val d = s.detected ?: return
        if (s.phase != Phase.LISTEN) return
        if (s.conflictWith != null) return  // let the user decide: save anyway or skip
        if (s.ledCheck && def.hasLed) {
            sendLed(d, true)
            _state.update { it.copy(phase = Phase.LED_CHECK) }
        } else {
            save()
        }
    }

    private fun sendLed(d: Detected, on: Boolean) {
        val status = (if (d.msg == "note") 0x90 else 0xB0) or (d.channel - 1)
        EngineBridge.midiSend(status, d.number, if (on) 0x7F else 0x00)
    }

    /** Answer to "did the button light up?" */
    fun ledAnswer(lit: Boolean) {
        val d = _state.value.detected ?: return
        sendLed(d, false)
        save(led = if (lit) LedAddr(d.msg, d.channel, d.number) else null)
    }

    // ------------------------------------------------------------------ navigation

    fun save(led: LedAddr? = null) {
        val s = _state.value
        val def = s.current ?: return
        val d = s.detected ?: return
        releaseJob?.cancel(); autoSaveJob?.cancel()
        val mapped = d.toMapped(def, led)
        var controls = s.mapping.controls.filterNot { it.id == def.id } + mapped
        var steps = s.steps

        // Pads: after pad 8, fill in pads 2-7 if numbering is linear, otherwise ask for each.
        val parts = ControlCatalog.padParts(def.id)
        if (parts != null && parts.second == 8) {
            val pad1 = controls.firstOrNull { it.id == "${parts.first}1" }
            val inferred = pad1?.let {
                LearnDetector.inferPads(it, mapped, { k -> def.name.replace("pad 8", "pad $k") }, { k -> "${parts.first}$k" })
            }
            if (inferred != null) {
                controls = controls.filterNot { c -> inferred.any { it.id == c.id } } + inferred
                DiagLog.log("Learn: pads 2–7 of ${parts.first.removeSuffix(".pad")} inferred (linear numbering)")
            } else if (pad1 != null) {
                val extras = (2..7).map { padStep(def, it) }.filter { e -> steps.none { it.id == e.id } }
                if (extras.isNotEmpty()) {
                    steps = steps.toMutableList().apply { addAll(s.index + 1, extras) }
                    DiagLog.log("Learn: pad numbering isn't linear, asking for pads 2–7")
                }
            }
        }
        val m = s.mapping.copy(controls = ordered(controls, steps), skipped = s.mapping.skipped - def.id)
        store.set(m)
        _state.update { it.copy(mapping = m, steps = steps) }
        advance()
    }

    fun skip() {
        val s = _state.value
        val def = s.current ?: return
        val m = s.mapping.copy(controls = s.mapping.controls.filterNot { it.id == def.id }, skipped = (s.mapping.skipped + def.id).distinct())
        store.set(m)
        _state.update { it.copy(mapping = m) }
        advance()
    }

    fun back() = goTo((_state.value.index - 1).coerceAtLeast(0))

    fun goTo(i: Int) {
        _state.update { it.copy(index = i.coerceIn(0, it.steps.lastIndex), phase = Phase.LISTEN) }
        resetCapture()
    }

    fun redo() {
        _state.value.detected?.let { if (_state.value.phase == Phase.LED_CHECK) sendLed(it, false) }
        _state.update { it.copy(phase = Phase.LISTEN) }
        resetCapture()
    }

    fun resetAll() {
        store.reset()
        store.set(ControllerMapping())
        _state.update { it.copy(index = 0, phase = Phase.LISTEN, steps = ControlCatalog.build()) }
        resetCapture()
    }

    fun exportJson(): String = store.mapping.value.toJson()

    private fun advance() {
        val s = _state.value
        val next = firstPending(s, s.index)
        if (next == null) {
            _state.update { it.copy(phase = Phase.FINISHED) }
            DiagLog.log("Learn: all ${s.steps.size} steps done (${s.skippedCount} skipped)")
        } else {
            _state.update { it.copy(index = next, phase = Phase.LISTEN) }
        }
        resetCapture()
    }

    private fun firstPending(s: UiState, after: Int): Int? {
        val n = s.steps.size
        for (k in 1..n) {
            val i = (after + k).mod(n)
            val id = s.steps[i].id
            if (!s.isDone(id) && !s.isSkipped(id)) return i
        }
        return null
    }

    private fun resetCapture() {
        releaseJob?.cancel(); autoSaveJob?.cancel()
        buffer.clear()
        _state.update { it.copy(detected = null, captured = emptyList(), conflictWith = null) }
    }

    /** Keep the JSON in walk-through order so it reads naturally. */
    private fun ordered(controls: List<MappedControl>, steps: List<ControlDef>): List<MappedControl> {
        val order = steps.mapIndexed { i, d -> d.id to i }.toMap()
        return controls.sortedBy { c ->
            order[c.id] ?: ControlCatalog.padParts(c.id)?.let { (p, _) -> order["${p}8"] }?.let { it - 1 } ?: Int.MAX_VALUE
        }
    }

    private fun padStep(pad8: ControlDef, k: Int): ControlDef {
        val (prefix, _) = ControlCatalog.padParts(pad8.id)!!
        return pad8.copy(
            id = "$prefix$k",
            name = pad8.name.replace("pad 8", "pad $k"),
            prompt = pad8.prompt.replace("pad 8 (bottom right)", "pad $k").replace("pad 8", "pad $k"),
        )
    }
}
