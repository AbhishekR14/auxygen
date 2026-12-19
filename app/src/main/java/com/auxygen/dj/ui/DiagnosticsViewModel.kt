package com.auxygen.dj.ui

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.auxygen.dj.BuildConfig
import com.auxygen.dj.DiagLog
import com.auxygen.dj.app
import com.auxygen.dj.audio.AudioDeviceFinder
import com.auxygen.dj.audio.IndexMaskToneTest
import com.auxygen.dj.audio.OutputDevice
import com.auxygen.dj.audio.UsbPowerMonitor
import com.auxygen.dj.engine.EngineBridge
import com.auxygen.dj.engine.EngineBridge.ChannelRequest
import com.auxygen.dj.engine.StreamStats
import com.auxygen.dj.midi.ControlStat
import com.auxygen.dj.midi.MidiEntry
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
    /** Device for the second concurrent stream (phone speaker, Bluetooth, ...). */
    val secondDeviceId: Int? = null,
    val secondStats: StreamStats? = null,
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
    private val audioFinder: AudioDeviceFinder = app.app.audioDevices
    private val controller = app.app.controller
    private val usbMonitor: UsbPowerMonitor = app.app.usbPower
    private val midiHub = app.app.midiHub
    private val mappings = app.app.mappings
    private val indexTest = IndexMaskToneTest()
    private val controllerListener: () -> Unit = { refreshMidi() }
    private val devicesListener: () -> Unit = { refreshOutputs(autoSelect = true) }

    private val _audio = MutableStateFlow(AudioUiState())
    val audio: StateFlow<AudioUiState> = _audio
    private val _midi = MutableStateFlow(MidiUiState())
    val midi: StateFlow<MidiUiState> = _midi
    private val _led = MutableStateFlow(LedUiState())
    val led: StateFlow<LedUiState> = _led
    val power: StateFlow<UsbPowerMonitor.Snapshot?> = usbMonitor.state
    val events = DiagLog.events

    private val controlStats = LinkedHashMap<String, ControlStat>()
    private val midiLog = ArrayDeque<String>()
    private var firstMidiTs = 0L
    private var sweepJob: Job? = null

    init {
        DiagLog.log("App start: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), app ${BuildConfig.VERSION_NAME}")
        refreshOutputs(autoSelect = true)
        refreshMidi()
        audioFinder.watch(devicesListener)
        controller.addListener(controllerListener)
        viewModelScope.launch { pollStats() }
        viewModelScope.launch { midiHub.events.collect { onMidi(it) } }
        viewModelScope.launch { midiHub.counters.collect { c -> _midi.update { it.copy(received = c.received, dropped = c.dropped) } } }
    }

    // ---------------------------------------------------------------- audio

    fun refreshOutputs(autoSelect: Boolean = false) {
        val outs = audioFinder.outputs()
        _audio.update { s ->
            val keep = s.selectedId?.takeIf { id -> outs.any { it.id == id } }
            val pick = keep ?: if (autoSelect) (outs.firstOrNull { it.isInpulse } ?: outs.firstOrNull { it.isUsb })?.id else null
            val second = s.secondDeviceId?.takeIf { id -> outs.any { it.id == id } }
                ?: outs.firstOrNull { it.isBluetooth }?.id ?: outs.firstOrNull { it.isBuiltinSpeaker }?.id
            s.copy(outputs = outs, selectedId = pick, secondDeviceId = second)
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

    /**
     * Opens the test stream at the device's own rate first. Phase 0 showed the Inpulse only
     * runs at 44.1 kHz; asking for 48 kHz made Android resample and drop to the slow shared path.
     */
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
            val rates = (dev.sampleRates + listOf(44100, 48000)).distinct()
            for (rate in rates) {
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
                    if (r == 0) {
                        ok = true
                        val st = EngineBridge.streamStats(EngineBridge.SLOT_USB)
                        if (st.perfMode != 12 || !st.exclusive || st.sampleRate != st.hwSampleRate) {
                            result.append("⚠ Not on the fast path: perf=${st.perfModeName}, ${if (st.exclusive) "Exclusive" else "Shared"}, rate ${st.sampleRate} vs hw ${st.hwSampleRate}\n")
                        }
                        break
                    }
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

    fun selectSecondDevice(id: Int) = _audio.update { it.copy(secondDeviceId = id) }

    /**
     * Second concurrent stream on another output (phone speaker or a Bluetooth speaker).
     * Tests fallback (b) and the "master on phone/Bluetooth, cue on the controller" routing.
     */
    fun togglePhoneStream() {
        if (_audio.value.phoneStreamOpen) {
            EngineBridge.setToneMask(EngineBridge.SLOT_PHONE, 0)
            EngineBridge.closeStream(EngineBridge.SLOT_PHONE)
            _audio.update { it.copy(phoneStreamOpen = false, phoneTone = false, phoneResult = "closed", secondStats = null) }
            return
        }
        val target = _audio.value.outputs.firstOrNull { it.id == _audio.value.secondDeviceId }
        if (target == null) {
            _audio.update { it.copy(phoneResult = "Pick a device for the second stream") }
            return
        }
        // Rate 0 = let the device choose (Bluetooth codecs pick their own).
        val r = EngineBridge.openStream(EngineBridge.SLOT_PHONE, target.id, ChannelRequest.STEREO, 0, false)
        EngineBridge.setLevel(EngineBridge.SLOT_PHONE, _audio.value.level)
        val st = EngineBridge.streamStats(EngineBridge.SLOT_PHONE)
        val msg = "${target.typeName} \"${target.product}\" #${target.id} → ${StreamStats.resultName(r)}" +
            if (r == 0) ", routed to #${st.deviceId}${if (st.deviceId != target.id) " (NOT the requested device)" else ""}" else ""
        DiagLog.log("Second stream: $msg")
        _audio.update { it.copy(phoneStreamOpen = r == 0, phoneResult = msg) }
    }

    fun togglePhoneTone() {
        val on = !_audio.value.phoneTone
        EngineBridge.setToneMask(EngineBridge.SLOT_PHONE, if (on) 0b11 else 0)
        _audio.update { it.copy(phoneTone = on) }
    }

    // ---------------------------------------------------------------- midi

    fun refreshMidi() {
        _midi.update { it.copy(devices = controller.list(), openName = controller.openName) }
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

    private fun onMidi(events: List<com.auxygen.dj.midi.MidiEvent>) {
        val paused = _midi.value.paused
        val names = mappings.mapping.value.controls
        for (e in events) {
            val m = e.msg
            if (firstMidiTs == 0L) firstMidiTs = m.timestampNanos
            val key = m.controlKey
            val prev = controlStats[key]
            controlStats[key] = (prev ?: ControlStat(key, 0, m.value, m.value, m.value, firstSeenOrder = controlStats.size)).with(m.value)
            if (!paused) {
                val t = (m.timestampNanos - firstMidiTs) / 1_000_000_000.0
                val mapped = names.getOrNull(e.control)?.let { "  → ${it.name} = ${e.value}" } ?: ""
                midiLog.addLast("%10.3f s  %-9s  %s%s".format(t, m.hex(), m.describe(), mapped))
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
        var lastDisconnects = 0
        while (viewModelScope.isActive) {
            val st = EngineBridge.streamStats(EngineBridge.SLOT_USB)
            if (st.disconnects != lastDisconnects) {
                DiagLog.log("Audio stream DISCONNECTED (${StreamStats.resultName(st.lastError)}). Re-open it after replugging.")
                lastDisconnects = st.disconnects
            }
            val st2 = if (_audio.value.phoneStreamOpen) EngineBridge.streamStats(EngineBridge.SLOT_PHONE) else null
            _audio.update {
                it.copy(
                    secondStats = st2,
                    stats = if (it.mode == StreamMode.TRACK_INDEX) null else st,
                    streamOpen = if (it.mode == StreamMode.TRACK_INDEX) indexTest.isRunning else st.open,
                    trackUnderruns = indexTest.underruns(),
                )
            }
            delay(500)
        }
    }

    /** Plain-text report to paste back into the chat. */
    fun buildReport(): String = buildString {
        appendLine("=== Auxygen diagnostics report ===")
        appendLine("${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) | app ${BuildConfig.VERSION_NAME}")
        appendLine()
        appendLine("--- Audio outputs ---")
        _audio.value.outputs.forEach { appendLine(it.describe()) }
        appendLine()
        appendLine("--- DJ engine (last seen running) ---")
        val decks = getApplication<Application>().app.decks
        val es = decks.lastRunningStats
        if (es == null) appendLine("(no engine stream has run yet)") else {
            appendLine(decks.lastRunningStatus)
            appendLine(
                "main: open=${es.mainOpen} rate=${es.mainRate} ch=${es.mainChannels}/${es.mainHwChannels} burst=${es.mainBurst} " +
                    "buffer=${es.mainBuffer} latency=${es.mainLatencyMs?.let { "%.1f ms".format(it) } ?: "?"} mmap=${es.mainMmap} " +
                    "exclusive=${es.mainExclusive} xruns=${es.mainXruns} disconnects=${es.mainDisconnects}",
            )
            appendLine(
                "speaker: open=${es.spkOpen} rate=${es.spkRate} burst=${es.spkBurst} latency=${es.spkLatencyMs?.let { "%.1f ms".format(it) } ?: "?"} " +
                    "xruns=${es.spkXruns} ring=${es.ringFill}/${es.ringTarget} underruns=${es.spkUnderruns} cueDelay=${es.cueDelayFrames} frames",
            )
            appendLine("engine rate=${es.engineRate} callback max=${es.callbackMaxUs} µs route→speaker=${es.routeToSpeaker}")
        }
        appendLine("settings: ${decks.settings.value}")
        appendLine("mapping: ${mappings.source} (${mappings.mapping.value.controls.size} controls)")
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
        appendLine("Second stream: ${a.phoneResult.ifEmpty { "(not tried)" }}")
        a.secondStats?.takeIf { it.open }?.let { s ->
            appendLine("  second: channels=${s.channelCount} rate=${s.sampleRate} ${if (s.exclusive) "Exclusive" else "Shared"} perf=${s.perfModeName} " +
                "burst=${s.framesPerBurst} latency=${s.latencyMillis?.let { "%.1f ms".format(it) } ?: "?"} xruns=${s.xruns}")
        }
        appendLine()
        val p = power.value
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
        appendLine("mapping: ${mappings.source}, ${mappings.mapping.value.controls.size} controls, ${mappings.mapping.value.skipped.size} skipped")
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
        controller.removeListener(controllerListener)
        audioFinder.unwatch(devicesListener)
    }
}
