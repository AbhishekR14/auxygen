package com.auxygen.dj.engine

import android.content.Context
import android.net.Uri
import com.auxygen.dj.DiagLog
import com.auxygen.dj.audio.AudioDeviceFinder
import com.auxygen.dj.audio.OutputDevice
import com.auxygen.dj.audio.OutputSettings
import com.auxygen.dj.library.TrackEntity
import com.auxygen.dj.midi.ControllerManager
import com.auxygen.dj.midi.LedAddr
import com.auxygen.dj.midi.MappedControl
import com.auxygen.dj.midi.MappingStore
import com.auxygen.dj.midi.MidiHub
import com.auxygen.dj.spotify.DeckLock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs

/** A track sitting on a deck, as the UI sees it. */
data class LoadedTrack(
    val id: Long,
    val track: TrackEntity,
    val frames: Long,
    val sampleRate: Int,
    /** Two bytes per bin of [WAVE_BIN] frames: peak, low-band peak. */
    val wave: ByteArray,
) {
    companion object { const val WAVE_BIN = 256 }
}

/** User settings for the decks, kept in SharedPreferences. */
data class DeckSettings(
    val tempoRange: List<Float> = listOf(0.08f, 0.08f),
    val keyLock: List<Boolean> = listOf(true, true),
    val vinyl: List<Boolean> = listOf(true, true),
    /** false (default): pulling the TEMPO fader toward you (down) makes it faster, like a CDJ. */
    val tempoUpIsFaster: Boolean = false,
    val sharpCrossfader: Boolean = false,
    /** 0 = only the cued decks in the headphones, 1 = only the master. */
    val cueMix: Float = 0f,
    /** Extra delay for the headphones when the master plays on Bluetooth/phone speaker. */
    val cueOffsetMs: Float = 0f,
    /** Output buffer in bursts: 1 = lowest latency, 2 = normal, 4 = safe. */
    val bufferBursts: Int = 2,
)

/**
 * The DJ engine for the whole app: opens the audio streams on the right devices, loads tracks,
 * publishes deck state for the UI, drives the controller LEDs, and handles the library side
 * of the controller (BROWSER knob, LOAD buttons). Audio-critical controls never come through
 * here; the native MIDI thread sends them to the engine directly.
 */
class DeckEngine(
    private val context: Context,
    private val scope: CoroutineScope,
    private val audioDevices: AudioDeviceFinder,
    private val outputs: OutputSettings,
    private val controller: ControllerManager,
    private val mappings: MappingStore,
    private val midiHub: MidiHub,
) : DeckLock {
    private val _state = MutableStateFlow(EngineState())
    val state: StateFlow<EngineState> = _state
    private val _stats = MutableStateFlow(EngineStats())
    val stats: StateFlow<EngineStats> = _stats
    private val _loaded = MutableStateFlow<List<LoadedTrack?>>(listOf(null, null))
    val loaded: StateFlow<List<LoadedTrack?>> = _loaded
    /** Decode progress per deck, null when idle. */
    private val _loading = MutableStateFlow<List<Float?>>(listOf(null, null))
    val loading: StateFlow<List<Float?>> = _loading
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message
    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<DeckSettings> = _settings
    /** Last stats taken while a stream was running (Diagnostics closes the streams while it is open). */
    @Volatile var lastRunningStats: EngineStats? = null
        private set
    @Volatile var lastRunningStatus: String = ""
        private set
    private val _audioStatus = MutableStateFlow("Audio not started")
    val audioStatus: StateFlow<String> = _audioStatus

    /** The list the BROWSER knob moves through (set by the Decks screen) and the selection in it. */
    private var browseList: List<TrackEntity> = emptyList()
    private val _browseIndex = MutableStateFlow(0)
    val browseIndex: StateFlow<Int> = _browseIndex

    private val ids = AtomicLong(0)
    private val loadJobs = arrayOfNulls<Job>(2)
    private var holds = 0
    private var mainDeviceId = 0
    private var speakerDeviceId = 0
    private var lastMainDisconnects = 0L
    private val ledCache = java.util.concurrent.ConcurrentHashMap<String, Int>()  // written by the poll thread

    /** Spotify remote mode has the controller: decks paused and locked, sound card released. */
    @Volatile var locked = false
        private set
    /** LEDs Spotify remote mode wants lit, by control id (see RemoteControls.leds). */
    @Volatile var remoteLeds: Map<String, Boolean> = emptyMap()

    fun start() {
        applySettings(_settings.value)
        ensureAudio()
        audioDevices.watch { ensureAudio() }
        scope.launch { outputs.master.collect { ensureAudio() } }
        scope.launch {
            controller.openFlow.collect { name ->
                ledCache.clear()
                if (name != null) {
                    // Hercules controllers report every knob and fader position on this message
                    // (Mixxx sends it on start-up), so the engine starts in sync with the hardware.
                    EngineBridge.midiSend(0xB0, 0x7F, 0x7F)
                }
            }
        }
        scope.launch { midiHub.events.collect { batch -> batch.forEach { onMidi(it.control, it.value) } } }
        scope.launch(Dispatchers.Default) { pollLoop() }
    }

    // ------------------------------------------------------------------ audio routing

    /** Releases the sound cards so the test-tone screens can use them. Pair with [release]. */
    fun hold() {
        holds++
        if (holds == 1) {
            EngineBridge.engineCloseSpeaker()
            EngineBridge.engineCloseMain()
            mainDeviceId = 0
            speakerDeviceId = 0
            _audioStatus.value = "Audio paused while a test screen uses the sound card"
        }
    }

    fun release() {
        if (holds > 0) holds--
        if (holds == 0) ensureAudio()
    }

    /** Opens/closes streams so they match what is plugged in and the chosen master output. */
    fun ensureAudio() {
        if (holds > 0) return
        val all = audioDevices.outputs()
        val inpulse = all.firstOrNull { it.isInpulse }
        val chosen = outputs.resolve(all.filter { it.isMasterCandidate })
        val s = _settings.value

        if (inpulse == null && mainDeviceId != 0) {
            // Controller unplugged mid-set: stop the decks rather than blast the phone speaker.
            pauseAll()
            EngineBridge.engineCloseMain()
            mainDeviceId = 0
            DiagLog.log("Engine: controller audio gone, decks paused")
        }
        if (inpulse != null && inpulse.id != mainDeviceId) {
            val rate = preferredRate(inpulse)
            var r = EngineBridge.engineOpenMain(inpulse.id, rate, 4, true, s.bufferBursts)
            if (r != 0) r = EngineBridge.engineOpenMain(inpulse.id, rate, 4, false, s.bufferBursts)
            if (r != 0) {
                r = EngineBridge.engineOpenMain(inpulse.id, rate, 2, false, s.bufferBursts)
                if (r == 0) DiagLog.log("Engine: 4-channel stream failed, master only (no headphone cue)")
            }
            mainDeviceId = if (r == 0) inpulse.id else 0
            DiagLog.log("Engine: controller stream ${if (r == 0) "open" else "FAILED (${StreamStats.resultName(r)})"} at $rate Hz")
        }

        // Master: the controller's RCA, or a second device.
        val masterElsewhere: OutputDevice? = when {
            mainDeviceId != 0 && (chosen == null || chosen.isInpulse) -> null
            chosen != null && !chosen.isInpulse -> chosen
            else -> all.firstOrNull { it.isBuiltinSpeaker }  // no controller: phone speaker
        }
        val wantSpeaker = masterElsewhere?.id ?: 0
        if (wantSpeaker != speakerDeviceId) {
            EngineBridge.engineCloseSpeaker()
            speakerDeviceId = 0
            if (wantSpeaker != 0) {
                val r = EngineBridge.engineOpenSpeaker(wantSpeaker)
                if (r == 0) speakerDeviceId = wantSpeaker
                DiagLog.log("Engine: master on ${masterElsewhere?.label}: ${if (r == 0) "open" else "FAILED (${StreamStats.resultName(r)})"}")
            }
        }
        EngineBridge.engineSetRoute(speakerDeviceId != 0 && mainDeviceId != 0)
        _audioStatus.value = when {
            mainDeviceId != 0 && speakerDeviceId != 0 -> "Master on ${masterElsewhere?.label}, headphones on the controller"
            mainDeviceId != 0 -> "Master on the controller (RCA), headphones on the controller"
            speakerDeviceId != 0 -> "No controller: master on ${masterElsewhere?.label}, no headphone cue"
            else -> "No audio output open"
        }
    }

    private fun preferredRate(d: OutputDevice): Int = when {
        d.sampleRates.isEmpty() -> 44100
        44100 in d.sampleRates -> 44100
        48000 in d.sampleRates -> 48000
        else -> d.sampleRates.first()
    }

    private fun pauseAll() {
        // Read the engine now: the polled state can be up to a poll interval old.
        EngineBridge.engineState().decks.forEachIndexed { d, s ->
            if (s.playing) EngineBridge.deckCommand(EngineBridge.Cmd.PLAY, d)
        }
    }

    // ------------------------------------------------------------------ Spotify remote mode

    /**
     * Spotify takes over the controller. The decks stop and can't play (Spotify's developer
     * policy forbids overlapping its audio with anything else), the engine ignores the controller,
     * and the sound card is released so Android can play Spotify through the controller's outputs.
     */
    override fun lockDecks() {
        if (locked) return
        locked = true
        pauseAll()
        mappings.engineActionsEnabled = false
        hold()
        _audioStatus.value = "Spotify remote mode: the controller drives Spotify, decks are off"
        DiagLog.log("Spotify remote mode on: decks locked")
    }

    override fun unlockDecks() {
        if (!locked) return
        locked = false
        mappings.engineActionsEnabled = true
        // Pads lit for shuffle/repeat would otherwise stay on.
        val m = mappings.mapping.value
        remoteLeds.keys.forEach { led(m.byId(it), false) }
        remoteLeds = emptyMap()
        release()
        DiagLog.log("Spotify remote mode off: decks back")
    }

    // ------------------------------------------------------------------ decks

    fun play(deck: Int): Boolean {
        if (locked) return lockedMessage()
        return EngineBridge.deckCommand(EngineBridge.Cmd.PLAY, deck)
    }

    private fun lockedMessage(): Boolean {
        _message.value = "Spotify remote mode is on. Turn it off on the Spotify tab to use the decks."
        return false
    }

    fun cue(deck: Int, down: Boolean): Boolean {
        if (locked) return lockedMessage()
        return EngineBridge.deckCommand(if (down) EngineBridge.Cmd.CUE_DOWN else EngineBridge.Cmd.CUE_UP, deck)
    }
    fun toStart(deck: Int) = EngineBridge.deckCommand(EngineBridge.Cmd.TO_START, deck)
    fun seek(deck: Int, fraction: Double) = EngineBridge.deckCommand(EngineBridge.Cmd.SEEK, deck, d = fraction)
    fun setParam(id: Int, deck: Int, v: Float) = EngineBridge.setParam(id, deck, v)
    fun param(id: Int, deck: Int): Float = EngineBridge.getParam(id, deck)
    fun togglePfl(deck: Int) = setParam(EngineBridge.P.PFL, deck, if (param(EngineBridge.P.PFL, deck) > 0.5f) 0f else 1f)

    /** Loads a track. Refuses a deck that is playing unless [force]. */
    fun load(deck: Int, track: TrackEntity, force: Boolean = false): Boolean {
        if (!force && _state.value.decks[deck].playing) {
            _message.value = "Deck ${deck + 1} is playing. Pause it first (or long-press LOAD on screen)."
            return false
        }
        loadJobs[deck]?.cancel()
        EngineBridge.decodeCancel(deck)
        loadJobs[deck] = scope.launch {
            setLoading(deck, 0f)
            val progress = launch { while (isActive) { setLoading(deck, EngineBridge.decodeProgress(deck)); delay(100) } }
            val rate = _stats.value.engineRate.takeIf { it > 0 } ?: 44100
            val t0 = System.nanoTime()
            val result = withContext(Dispatchers.IO) { decode(deck, Uri.parse(track.uri), rate) }
            progress.cancel()
            setLoading(deck, null)
            if (result == null) {
                _message.value = "Could not load \"${track.title}\" (${decodeErrorName(EngineBridge.decodeError(deck))})"
                return@launch
            }
            val (handle, wave) = result
            val info = EngineBridge.trackInfo(handle)
            val id = ids.incrementAndGet()
            if (!EngineBridge.deckLoad(deck, handle, id)) {
                EngineBridge.trackFree(handle)
                _message.value = "Engine busy, try again"
                return@launch
            }
            _loaded.update { l -> l.toMutableList().also { it[deck] = LoadedTrack(id, track, info[0], info[1].toInt(), wave) } }
            DiagLog.log("Deck ${deck + 1}: loaded \"${track.title}\" in ${(System.nanoTime() - t0) / 1_000_000} ms " +
                "(${info[0]} frames at ${info[1]} Hz)")
        }
        return true
    }

    fun eject(deck: Int) {
        if (_state.value.decks[deck].playing) return
        EngineBridge.deckLoad(deck, 0, 0)
        _loaded.update { l -> l.toMutableList().also { it[deck] = null } }
    }

    private fun decode(slot: Int, uri: Uri, rate: Int): Pair<Long, ByteArray>? {
        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull() ?: return null
        pfd.use {
            val handle = EngineBridge.decode(slot, it.fd, 0, it.statSize.takeIf { s -> s > 0 } ?: Long.MAX_VALUE, rate)
            if (handle == 0L) return null
            return handle to EngineBridge.trackWave(handle)
        }
    }

    private fun setLoading(deck: Int, v: Float?) = _loading.update { l -> l.toMutableList().also { it[deck] = v } }

    fun clearMessage() { _message.value = null }

    // ------------------------------------------------------------------ settings

    fun updateSettings(f: (DeckSettings) -> DeckSettings) {
        val s = f(_settings.value)
        _settings.value = s
        applySettings(s)
        saveSettings(s)
    }

    private fun applySettings(s: DeckSettings) {
        for (d in 0..1) {
            EngineBridge.setParam(EngineBridge.P.TEMPO_RANGE, d, s.tempoRange[d])
            EngineBridge.setParam(EngineBridge.P.KEY_LOCK, d, if (s.keyLock[d]) 1f else 0f)
            EngineBridge.setParam(EngineBridge.P.VINYL, d, if (s.vinyl[d]) 1f else 0f)
        }
        EngineBridge.setParam(EngineBridge.P.TEMPO_INVERT, -1, if (s.tempoUpIsFaster) 1f else 0f)
        EngineBridge.setParam(EngineBridge.P.XF_CURVE, -1, if (s.sharpCrossfader) 1f else 0f)
        EngineBridge.setParam(EngineBridge.P.CUE_MIX, -1, s.cueMix)
        EngineBridge.engineSetCueOffsetMs(s.cueOffsetMs)
    }

    private val prefs = context.getSharedPreferences("decks", Context.MODE_PRIVATE)

    private fun loadSettings(): DeckSettings {
        val p = context.getSharedPreferences("decks", Context.MODE_PRIVATE)
        return DeckSettings(
            tempoRange = listOf(p.getFloat("range0", 0.08f), p.getFloat("range1", 0.08f)),
            keyLock = listOf(p.getBoolean("keyLock0", true), p.getBoolean("keyLock1", true)),
            vinyl = listOf(p.getBoolean("vinyl0", true), p.getBoolean("vinyl1", true)),
            tempoUpIsFaster = p.getBoolean("tempoUpIsFaster", false),
            sharpCrossfader = p.getBoolean("sharpXf", false),
            cueMix = p.getFloat("cueMix", 0f),
            cueOffsetMs = p.getFloat("cueOffsetMs", 0f),
            bufferBursts = p.getInt("bufferBursts", 2),
        )
    }

    private fun saveSettings(s: DeckSettings) {
        prefs.edit()
            .putFloat("range0", s.tempoRange[0]).putFloat("range1", s.tempoRange[1])
            .putBoolean("keyLock0", s.keyLock[0]).putBoolean("keyLock1", s.keyLock[1])
            .putBoolean("vinyl0", s.vinyl[0]).putBoolean("vinyl1", s.vinyl[1])
            .putBoolean("tempoUpIsFaster", s.tempoUpIsFaster)
            .putBoolean("sharpXf", s.sharpCrossfader)
            .putFloat("cueMix", s.cueMix)
            .putFloat("cueOffsetMs", s.cueOffsetMs)
            .putInt("bufferBursts", s.bufferBursts)
            .apply()
    }

    /** Re-opens the controller stream with a new buffer size. */
    fun setBufferBursts(b: Int) {
        updateSettings { it.copy(bufferBursts = b) }
        mainDeviceId = 0
        ensureAudio()
    }

    // ------------------------------------------------------------------ library from the controller

    fun setBrowseList(list: List<TrackEntity>) {
        val selectedUri = browseList.getOrNull(_browseIndex.value)?.uri
        browseList = list
        val keep = list.indexOfFirst { it.uri == selectedUri }
        _browseIndex.value = if (keep >= 0) keep else _browseIndex.value.coerceIn(0, (list.size - 1).coerceAtLeast(0))
    }

    fun select(index: Int) { _browseIndex.value = index.coerceIn(0, (browseList.size - 1).coerceAtLeast(0)) }

    private fun browse(delta: Int) = select(_browseIndex.value + delta)

    private fun loadSelected(deck: Int) {
        browseList.getOrNull(_browseIndex.value)?.let { load(deck, it) }
    }

    /** BROWSER push: load into the deck that isn't playing (deck 1 if both are free and 1 is empty). */
    private fun smartLoad() {
        val d = _state.value.decks
        val l = _loaded.value
        val deck = when {
            d[0].playing && !d[1].playing -> 1
            d[1].playing && !d[0].playing -> 0
            l[0] == null -> 0
            l[1] == null -> 1
            else -> return run { _message.value = "Both decks are loaded: use LOAD on the deck you want" }
        }
        loadSelected(deck)
    }

    private fun onMidi(control: Int, value: Int) {
        if (control < 0 || locked) return  // remote mode: AuxygenApp hands the controller to Spotify
        val id = mappings.mapping.value.controls.getOrNull(control)?.id ?: return
        when (id) {
            "mixer.browse.turn" -> browse(value)
            "mixer.shift.browse.turn" -> browse(value * 10)
            "mixer.browse.push" -> if (value > 0) smartLoad()
            "deckA.load" -> if (value > 0) loadSelected(0)
            "deckB.load" -> if (value > 0) loadSelected(1)
        }
    }

    // ------------------------------------------------------------------ state, LEDs

    private suspend fun pollLoop() {
        var tick = 0
        while (scope.isActive) {
            val st = EngineBridge.engineState().copy(
                pfl = listOf(param(EngineBridge.P.PFL, 0) > 0.5f, param(EngineBridge.P.PFL, 1) > 0.5f),
            )
            _state.value = st
            EngineBridge.collectGarbage()
            if (tick % 15 == 0) {
                val stats = EngineBridge.engineStats()
                _stats.value = stats
                if (stats.mainOpen || stats.spkOpen) { lastRunningStats = stats; lastRunningStatus = _audioStatus.value }
                if (stats.mainDisconnects != lastMainDisconnects) {
                    lastMainDisconnects = stats.mainDisconnects
                    withContext(Dispatchers.Main) { mainDeviceId = 0; ensureAudio() }
                }
            }
            if (controller.openName != null) updateLeds(st, tick)
            tick++
            delay(33)
        }
    }

    private fun updateLeds(st: EngineState, tick: Int) {
        val m = mappings.mapping.value
        if (locked) {
            remoteLeds.forEach { (id, on) -> led(m.byId(id), on) }
            return
        }
        val blink = (tick / 8) % 2 == 0  // ~2 Hz
        for (d in 0..1) {
            val p = if (d == 0) "deckA" else "deckB"
            val s = st.decks[d]
            val loaded = s.frames > 0
            val atCue = abs(s.pos - s.cue) < 1.0
            led(m.byId("$p.play"), s.playing || s.previewing)
            led(m.byId("$p.cue"), s.previewing || (loaded && !s.playing && (atCue || blink)))
            led(m.byId("$p.pfl"), param(EngineBridge.P.PFL, d) > 0.5f)
            led(m.byId("$p.shift.vinyl"), param(EngineBridge.P.VINYL, d) > 0.5f)
        }
    }

    private fun led(c: MappedControl?, on: Boolean) {
        c ?: return
        val addr = c.led ?: if (c.msg == "note") LedAddr("note", c.channel, c.number) else return
        val v = if (on) addr.on else addr.off
        if (ledCache[c.id] == v) return
        ledCache[c.id] = v
        val status = (if (addr.msg == "note") 0x90 else 0xB0) or ((addr.channel - 1) and 0x0F)
        EngineBridge.midiSend(status, addr.number, v)
    }

    companion object {
        fun decodeErrorName(e: Int) = when (e) {
            -1 -> "can't open the file"
            -2 -> "no audio in the file"
            -3 -> "format not supported"
            -4 -> "decoder error"
            -5 -> "empty file"
            -6 -> "cancelled"
            else -> "error $e"
        }
    }
}
