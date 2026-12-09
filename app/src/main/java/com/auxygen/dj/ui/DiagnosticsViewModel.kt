package com.auxygen.dj.ui

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.auxygen.dj.BuildConfig
import com.auxygen.dj.DiagLog
import com.auxygen.dj.audio.AudioDeviceFinder
import com.auxygen.dj.audio.IndexMaskToneTest
import com.auxygen.dj.audio.OutputDevice
import com.auxygen.dj.audio.UsbPowerMonitor
import com.auxygen.dj.engine.EngineBridge
import com.auxygen.dj.engine.EngineBridge.ChannelRequest
import com.auxygen.dj.engine.StreamStats
import com.auxygen.dj.midi.ControlStat
import com.auxygen.dj.midi.ControllerManager
import com.auxygen.dj.midi.MidiEntry
import com.auxygen.dj.midi.MidiMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Which API opened the USB test stream. */
enum class StreamMode(val label: String) {
    OBOE_COUNT4("Oboe 4ch (count)"),
    OBOE_QUAD("Oboe 4ch (quad mask)"),
    TRACK_INDEX("AudioTrack index 0xF"),
    OBOE_STEREO("Oboe 2ch baseline"),
}

data class AudioUiState(
    val outputs: List<OutputDevice> = emptyList(),
    val selectedId: Int? = null,
    val mode: StreamMode = StreamMode.OBOE_COUNT4,
    val exclusive: Boolean = true,
    val streamOpen: Boolean = false,
    val openResult: String = "",
    val stats: StreamStats? = null,
    val toneMask: Int = 0,
    val level: Float = 0.1f,
    val phoneStreamOpen: Boolean = false,
    val phoneResult: String = "",
    val phoneTone: Boolean = false,
    val trackUnderruns: Int = 0,
)

data class MidiUiState(
    val devices: List<MidiEntry> = emptyList(),
    val openName: String? = null,
    val log: List<String> = emptyList(),
    val controls: List<ControlStat> = emptyList(),
    val received: Long = 0,
    val dropped: Long = 0,
    val paused: Boolean = false,
)

data class LedUiState(
    val channel: Int = 1,     // 1-based
    val note: Int = 0,
    val useCc: Boolean = false,
    val sweeping: Boolean = false,
    val sweepNote: Int? = null,
    val lastSent: String = "",
)

class DiagnosticsViewModel(app: Application) : AndroidViewModel(app) {
    private val audioFinder = AudioDeviceFinder(app)
    private val controller = ControllerManager(app)
    private val usbMonitor = UsbPowerMonitor(app)
    private val indexTest = IndexMaskToneTest()

    private val _audio = MutableStateFlow(AudioUiState())
    val audio: StateFlow<AudioUiState> = _audio
    private val _midi = MutableStateFlow(MidiUiState())
    val midi: StateFlow<MidiUiState> = _midi
    private val _led = MutableStateFlow(LedUiState())
    val led: StateFlow<LedUiState> = _led
    private val _power = MutableStateFlow<UsbPowerMonitor.Snapshot?>(null)
    val power: StateFlow<UsbPowerMonitor.Snapshot?> = _power
    val events = DiagLog.events

    private val controlStats = LinkedHashMap<String, ControlStat>()
    private val midiLog = ArrayDeque<String>()
    private var firstMidiTs = 0L
    private var sweepJob: Job? = null

    init {
        DiagLog.log("App start: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), app ${BuildConfig.VERSION_NAME}")
        refreshOutputs(autoSelect = true)
        refreshMidi(autoOpen = true)
        audioFinder.watch { refreshOutputs(autoSelect = true) }
        controller.watch(
            onAdded = { e -> refreshMidi(autoOpen = e.isInpulse) },
            onRemoved = { refreshMidi(autoOpen = false) },
        )
        usbMonitor.start()
        viewModelScope.launch { pollStats() }
        viewModelScope.launch { pollMidi() }
    }

    // ---------------------------------------------------------------- audio

    fun refreshOutputs(autoSelect: Boolean = false) {
        val outs = audioFinder.outputs()
        _audio.update { s ->
            val keep = s.selectedId?.takeIf { id -> outs.any { it.id == id } }
            val pick = keep ?: if (autoSelect) (outs.firstOrNull { it.isInpulse } ?: outs.firstOrNull { it.isUsb })?.id else null
            s.copy(outputs = outs, selectedId = pick)
        }
    }

    fun selectOutput(id: Int) = _audio.update { it.copy(selectedId = id) }
    fun setMode(m: StreamMode) = _audio.update { it.copy(mode = m) }
    fun setExclusive(e: Boolean) = _audio.update { it.copy(exclusive = e) }

    fun setLevel(l: Float) {
        _audio.update { it.copy(level = l) }
        EngineBridge.setLevel(EngineBridge.SLOT_USB, l)
        EngineBridge.setLevel(EngineBridge.SLOT_PHONE, l)
        indexTest.level = l
    }

    /** Opens the test stream at 48 kHz, falling back to 44.1 kHz. */
    fun openStream() {
        val s = _audio.value
        val dev = s.outputs.firstOrNull { it.id == s.selectedId } ?: run {
            _audio.update { it.copy(openResult = "Pick an output device first") }
            return
        }
        closeStream()
        viewModelScope.launch(Dispatchers.Default) {
            val result = StringBuilder()
            var ok = false
            for (rate in intArrayOf(48000, 44100)) {
                if (s.mode == StreamMode.TRACK_INDEX) {
                    val r = indexTest.start(dev.info, rate)
                    result.append("$rate Hz → $r\n")
                    if (indexTest.isRunning) { ok = true; break }
                } else {
                    val req = when (s.mode) {
                        StreamMode.OBOE_QUAD -> ChannelRequest.QUAD_MASK
                        StreamMode.OBOE_STEREO -> ChannelRequest.STEREO
                        else -> ChannelRequest.COUNT_4
                    }
                    val r = EngineBridge.openStream(EngineBridge.SLOT_USB, dev.id, req, rate, s.exclusive)
                    result.append("${req.label}, $rate Hz, ${if (s.exclusive) "Exclusive" else "Shared"} → ${StreamStats.resultName(r)}\n")
                    if (r == 0) { ok = true; break }
                }
            }
            EngineBridge.setLevel(EngineBridge.SLOT_USB, s.level)
            indexTest.level = s.level
            DiagLog.log("Stream open [${s.mode.label}] on #${dev.id} \"${dev.product}\": ${result.toString().trim().replace("\n", " | ")}")
            withContext(Dispatchers.Main) {
                _audio.update { it.copy(streamOpen = ok, openResult = result.toString().trim(), toneMask = 0) }
            }
        }
    }

    fun closeStream() {
        EngineBridge.setToneMask(EngineBridge.SLOT_USB, 0)
        EngineBridge.closeStream(EngineBridge.SLOT_USB)
        indexTest.stop()
        _audio.update { it.copy(streamOpen = false, toneMask = 0, stats = null) }
    }

    /** Toggle a set of output channels (bit n = channel n+1). Exclusive: only these channels sound. */
    fun toggleTone(mask: Int) {
        val now = if (_audio.value.toneMask == mask) 0 else mask
        _audio.update { it.copy(toneMask = now) }
        EngineBridge.setToneMask(EngineBridge.SLOT_USB, now)
        indexTest.toneMask = now
    }

    /** Fallback (b): can a second output (phone speaker) run alongside the USB stream? */
    fun togglePhoneStream() {
        if (_audio.value.phoneStreamOpen) {
            EngineBridge.setToneMask(EngineBridge.SLOT_PHONE, 0)
            EngineBridge.closeStream(EngineBridge.SLOT_PHONE)
            _audio.update { it.copy(phoneStreamOpen = false, phoneTone = false, phoneResult = "closed") }
            return
        }
        val speaker = _audio.value.outputs.firstOrNull { it.isBuiltinSpeaker }
        if (speaker == null) {
            _audio.update { it.copy(phoneResult = "No built-in speaker listed (Android may hide it while USB audio is active)") }
            DiagLog.log("Phone speaker stream: no BUILTIN_SPEAKER device listed")
            return
        }
        val r = EngineBridge.openStream(EngineBridge.SLOT_PHONE, speaker.id, ChannelRequest.STEREO, 48000, false)
        EngineBridge.setLevel(EngineBridge.SLOT_PHONE, _audio.value.level)
        val st = EngineBridge.streamStats(EngineBridge.SLOT_PHONE)
        val msg = "speaker #${speaker.id} → ${StreamStats.resultName(r)}" +
            if (r == 0) ", routed to device #${st.deviceId}" else ""
        DiagLog.log("Phone speaker stream: $msg")
        _audio.update { it.copy(phoneStreamOpen = r == 0, phoneResult = msg) }
    }

    fun togglePhoneTone() {
        val on = !_audio.value.phoneTone
        EngineBridge.setToneMask(EngineBridge.SLOT_PHONE, if (on) 0b11 else 0)
        _audio.update { it.copy(phoneTone = on) }
    }

    // ---------------------------------------------------------------- midi

    fun refreshMidi(autoOpen: Boolean = false) {
        val list = controller.list()
        _midi.update { it.copy(devices = list, openName = controller.openName) }
        if (autoOpen && controller.openName == null) {
            list.firstOrNull { it.isInpulse }?.let { openMidi(it) }
        }
    }

    fun openMidi(e: MidiEntry) = controller.open(e) { _midi.update { it.copy(openName = controller.openName) } }

    fun closeMidi() {
        controller.close()
        _midi.update { it.copy(openName = null) }
    }

    fun clearMidi() {
        controlStats.clear()
        midiLog.clear()
        firstMidiTs = 0
        _midi.update { it.copy(log = emptyList(), controls = emptyList()) }
    }

    fun setMidiPaused(p: Boolean) = _midi.update { it.copy(paused = p) }

    private suspend fun pollMidi() {
        while (viewModelScope.isActive) {
            val msgs = MidiMessage.unpack(EngineBridge.midiDrain(2048))
            val counters = EngineBridge.midiCounters()
            if (msgs.isNotEmpty()) {
                val paused = _midi.value.paused
                for (m in msgs) {
                    if (m.status == 0xF8 || m.status == 0xFE) continue  // clock / active sensing noise
                    if (firstMidiTs == 0L) firstMidiTs = m.timestampNanos
                    val key = m.controlKey
                    val prev = controlStats[key]
                    controlStats[key] = (prev ?: ControlStat(key, 0, m.value, m.value, m.value, firstSeenOrder = controlStats.size)).with(m.value)
                    if (!paused) {
                        val t = (m.timestampNanos - firstMidiTs) / 1_000_000.0
                        midiLog.addLast("%10.3f s  %-9s  %s".format(t / 1000.0, m.hex(), m.describe()))
                        while (midiLog.size > 400) midiLog.removeFirst()
                    }
                }
                _midi.update {
                    it.copy(
                        log = if (paused) it.log else midiLog.toList(),
                        controls = controlStats.values.sortedBy { c -> c.firstSeenOrder },
                    )
                }
            }
            _midi.update { it.copy(received = counters[1], dropped = counters[2]) }
            delay(40)
        }
    }

    // ---------------------------------------------------------------- leds

    fun setLedChannel(ch: Int) = _led.update { it.copy(channel = ch.coerceIn(1, 16)) }
    fun setLedNote(n: Int) = _led.update { it.copy(note = n.coerceIn(0, 127)) }
    fun setLedUseCc(cc: Boolean) = _led.update { it.copy(useCc = cc) }

    private fun sendLed(channel: Int, note: Int, value: Int, cc: Boolean): Int {
        val status = (if (cc) 0xB0 else 0x90) or ((channel - 1) and 0x0F)
        val r = EngineBridge.midiSend(status, note, value)
        _led.update { it.copy(lastSent = "%02X %02X %02X → %s".format(status, note, value, if (r >= 0) "sent" else "FAILED ($r)")) }
        return r
    }

    fun ledOn() = _led.value.let { sendLed(it.channel, it.note, 0x7F, it.useCc) }
    fun ledOff() = _led.value.let { sendLed(it.channel, it.note, 0x00, it.useCc) }

    fun ledAllOnChannel(on: Boolean) {
        val s = _led.value
        viewModelScope.launch(Dispatchers.Default) {
            for (n in 0..127) { sendLed(s.channel, n, if (on) 0x7F else 0, s.useCc); delay(2) }
        }
    }

    fun ledAllChannels(on: Boolean) {
        val cc = _led.value.useCc
        viewModelScope.launch(Dispatchers.Default) {
            for (ch in 1..16) for (n in 0..127) { sendLed(ch, n, if (on) 0x7F else 0, cc); delay(1) }
            DiagLog.log("LED: all notes ${if (on) "ON" else "OFF"} on all 16 channels (${if (cc) "CC" else "note"})")
        }
    }

    /** Light each note 0..127 on the chosen channel in turn so you can see which one is which. */
    fun toggleSweep() {
        if (sweepJob?.isActive == true) {
            sweepJob?.cancel()
            _led.update { it.copy(sweeping = false, sweepNote = null) }
            return
        }
        val s = _led.value
        sweepJob = viewModelScope.launch(Dispatchers.Default) {
            _led.update { it.copy(sweeping = true) }
            try {
                for (n in s.note..127) {
                    _led.update { it.copy(sweepNote = n) }
                    sendLed(s.channel, n, 0x7F, s.useCc)
                    delay(600)
                    sendLed(s.channel, n, 0x00, s.useCc)
                }
            } finally {
                _led.update { it.copy(sweeping = false) }
            }
        }
    }

    /** Stop the sweep and keep the current note selected, so you can note it down. */
    fun stopSweepHere() {
        val n = _led.value.sweepNote
        sweepJob?.cancel()
        _led.update { it.copy(sweeping = false, note = n ?: it.note) }
        if (n != null) DiagLog.log("LED sweep stopped at ch${_led.value.channel} note 0x%02X (%d)".format(n, n))
    }

    // ---------------------------------------------------------------- polling + report

    private suspend fun pollStats() {
        var tick = 0
        var lastDisconnects = 0
        while (viewModelScope.isActive) {
            val st = EngineBridge.streamStats(EngineBridge.SLOT_USB)
            if (st.disconnects != lastDisconnects) {
                DiagLog.log("Audio stream DISCONNECTED (${StreamStats.resultName(st.lastError)}). Re-open it after replugging.")
                lastDisconnects = st.disconnects
            }
            _audio.update {
                it.copy(
                    stats = if (it.mode == StreamMode.TRACK_INDEX) null else st,
                    streamOpen = if (it.mode == StreamMode.TRACK_INDEX) indexTest.isRunning else st.open,
                    trackUnderruns = indexTest.underruns(),
                )
            }
            if (tick++ % 2 == 0) _power.value = usbMonitor.snapshot()
            delay(500)
        }
    }

    /** Plain-text report to paste back into the chat. */
    fun buildReport(): String = buildString {
        appendLine("=== Auxygen Phase 0 report ===")
        appendLine("${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) | app ${BuildConfig.VERSION_NAME}")
        appendLine()
        appendLine("--- Audio outputs ---")
        _audio.value.outputs.forEach { appendLine(it.describe()) }
        appendLine()
        val a = _audio.value
        appendLine("--- Test stream (${a.mode.label}) ---")
        appendLine(a.openResult.ifEmpty { "(not opened)" })
        a.stats?.takeIf { it.open }?.let { s ->
            appendLine(
                "channels=${s.channelCount} hwChannels=${s.hwChannelCount} rate=${s.sampleRate} hwRate=${s.hwSampleRate} " +
                    "format=${s.formatName} sharing=${if (s.exclusive) "Exclusive" else "Shared"} perf=${s.perfModeName} api=${s.apiName} mmap=${s.mmap}"
            )
            appendLine(
                "burst=${s.framesPerBurst} buffer=${s.bufferSize}/${s.bufferCapacity} latency=${s.latencyMillis?.let { "%.1f ms".format(it) } ?: "?"} " +
                    "xruns=${s.xruns} callbacks=${s.callbacks} channelMask=0x${s.channelMask.toString(16)} device=#${s.deviceId}"
            )
        }
        if (a.mode == StreamMode.TRACK_INDEX) appendLine("AudioTrack underruns=${a.trackUnderruns}")
        appendLine("Phone speaker 2nd stream: ${a.phoneResult.ifEmpty { "(not tried)" }}")
        appendLine()
        val p = _power.value
        appendLine("--- USB / power ---")
        if (p != null) {
            appendLine("controller: ${p.description}")
            appendLine("maxPower=${p.maxPowerMa ?: "?"} mA, connected for ${p.connectedForMs / 1000} s, detaches=${p.detachCount}, re-attaches=${p.attachCount}")
            appendLine("battery ${p.batteryPct}% current=${p.batteryCurrentMa} mA charging=${p.charging}")
        }
        usbMonitor.allUsbDevices().forEach { appendLine("usb: $it") }
        appendLine()
        val m = _midi.value
        appendLine("--- MIDI ---")
        m.devices.forEach { appendLine(it.describe()) }
        appendLine("open=${m.openName ?: "none"} received=${m.received} dropped=${m.dropped}")
        appendLine("Distinct controls seen: ${m.controls.size}")
        m.controls.forEach { c ->
            appendLine("  %-26s n=%-5d last=%-5d min=%-5d max=%-5d distinct=%-3d %s".format(c.key, c.count, c.lastValue, c.minValue, c.maxValue, c.distinctValues, c.hint))
        }
        appendLine()
        appendLine("--- LED ---")
        appendLine("last sent: ${_led.value.lastSent}")
        appendLine()
        appendLine("--- Event log ---")
        DiagLog.events.value.forEach { appendLine(it) }
    }

    override fun onCleared() {
        sweepJob?.cancel()
        closeStream()
        EngineBridge.closeStream(EngineBridge.SLOT_PHONE)
        controller.close()
        controller.unwatch()
        audioFinder.unwatch()
        usbMonitor.stop()
    }
}
