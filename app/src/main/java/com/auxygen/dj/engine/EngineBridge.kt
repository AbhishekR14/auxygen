package com.auxygen.dj.engine

/** JNI facade over the native engine (see app/src/main/cpp/jni_bridge.cpp). */
object EngineBridge {
    @Volatile private var testApi: NativeApi? = null
    private val api: NativeApi get() = testApi ?: Jni

    /** Swaps in a fake engine; call before anything touches the engine (i.e. before the app starts). */
    fun useForTests(fake: NativeApi?) { testApi = fake }

    const val SLOT_USB = 0
    const val SLOT_PHONE = 1

    enum class ChannelRequest(val code: Int, val label: String) {
        COUNT_4(0, "Oboe: channelCount = 4"),
        QUAD_MASK(1, "Oboe: channelMask = QUAD"),
        STEREO(2, "Oboe: channelCount = 2 (baseline)"),
    }

    fun openStream(slot: Int, deviceId: Int, req: ChannelRequest, sampleRate: Int, exclusive: Boolean): Int =
        api.openStream(slot, deviceId, req.code, sampleRate, exclusive)

    fun closeStream(slot: Int) = api.closeStream(slot)
    fun setToneMask(slot: Int, mask: Int) = api.setToneMask(slot, mask)
    fun setLevel(slot: Int, level: Float) = api.setLevel(slot, level)
    fun streamStats(slot: Int): StreamStats = StreamStats.from(api.streamStats(slot))

    fun midiOpen(device: android.media.midi.MidiDevice, outPort: Int, inPort: Int): Int =
        api.midiOpen(device, outPort, inPort)

    fun midiClose() = api.midiClose()
    fun midiSend(vararg bytes: Int): Int = api.midiSend(ByteArray(bytes.size) { bytes[it].toByte() })
    /** Triples [timestamp, packed message, resolved control/value]; see MidiEvent.unpack. */
    fun midiDrain(max: Int = 1024): LongArray = api.midiDrain(max)
    fun mappingLoad(flat: IntArray) = api.mappingLoad(flat)
    fun midiCounters(): LongArray = api.midiCounters()
    fun nowNanos(): Long = api.nowNanos()

    // ------------------------------------------------------------ DJ engine (Phase 2)

    /** Parameter ids; must match aux::ParamId in EngineCore.h. */
    object P {
        const val TEMPO = 0
        const val GAIN = 1
        const val EQ_HIGH = 2
        const val EQ_LOW = 3
        const val FILTER = 4
        const val VOLUME = 5
        const val TEMPO_RANGE = 6
        const val KEY_LOCK = 7
        const val VINYL = 8
        const val PFL = 9
        const val CROSSFADER = 100
        const val XF_CURVE = 101
        const val CUE_MIX = 102
        const val MASTER_GAIN = 103
        const val CUE_GAIN = 104
        const val TEMPO_INVERT = 105
    }

    /** Deck commands; must match aux::CmdType. */
    object Cmd {
        const val PLAY = 0
        const val CUE_DOWN = 1
        const val CUE_UP = 2
        const val TO_START = 3
        const val JOG_TOUCH = 4
        const val JOG_TICKS = 5
        const val SEEK = 6
    }

    fun engineOpenMain(deviceId: Int, sampleRate: Int, channels: Int, exclusive: Boolean, bursts: Int): Int =
        api.engineOpenMain(deviceId, sampleRate, channels, exclusive, bursts)
    fun engineCloseMain() = api.engineCloseMain()
    fun engineOpenSpeaker(deviceId: Int): Int = api.engineOpenSpeaker(deviceId)
    fun engineCloseSpeaker() = api.engineCloseSpeaker()
    fun engineSetRoute(toSpeaker: Boolean) = api.engineSetRoute(toSpeaker)
    fun engineSetCueOffsetMs(ms: Float) = api.engineSetCueOffsetMs(ms)
    fun engineStats(): EngineStats = EngineStats.from(api.engineStats())
    fun setParam(id: Int, deck: Int, v: Float) = api.setParam(id, deck, v)
    fun getParam(id: Int, deck: Int): Float = api.getParam(id, deck)
    fun deckCommand(type: Int, deck: Int, i: Int = 0, kind: Int = 0, d: Double = 0.0): Boolean =
        api.deckCommand(type, deck, i, kind, d)
    fun setActionTable(flat: IntArray) = api.setActionTable(flat)

    /** Blocking decode of an open file descriptor (still owned by the caller). Returns a handle or 0. */
    fun decode(slot: Int, fd: Int, offset: Long, length: Long, targetRate: Int): Long =
        api.decode(slot, fd, offset, length, targetRate)
    fun decodeProgress(slot: Int): Float = api.decodeProgress(slot)
    fun decodeCancel(slot: Int) = api.decodeCancel(slot)
    fun decodeError(slot: Int): Int = api.decodeError(slot)
    fun trackInfo(handle: Long): LongArray = api.trackInfo(handle)
    fun trackWave(handle: Long): ByteArray = api.trackWave(handle)
    fun trackFree(handle: Long) = api.trackFree(handle)
    /** Gives the track to the deck; the engine owns it afterwards. handle 0 ejects. */
    fun deckLoad(deck: Int, handle: Long, id: Long): Boolean = api.deckLoad(deck, handle, id)
    fun collectGarbage(): Int = api.collectGarbage()
    fun engineState(): EngineState = EngineState.from(api.engineState())

    /** The real engine. Loads libauxygen.so the first time it is touched. */
    private object Jni : NativeApi {
        init { System.loadLibrary("auxygen") }

        override fun engineOpenMain(deviceId: Int, sampleRate: Int, channels: Int, exclusive: Boolean, bursts: Int): Int = nativeEngineOpenMain(deviceId, sampleRate, channels, exclusive, bursts)
        override fun engineCloseMain() = nativeEngineCloseMain()
        override fun engineOpenSpeaker(deviceId: Int): Int = nativeEngineOpenSpeaker(deviceId)
        override fun engineCloseSpeaker() = nativeEngineCloseSpeaker()
        override fun engineSetRoute(toSpeaker: Boolean) = nativeEngineSetRoute(toSpeaker)
        override fun engineSetCueOffsetMs(ms: Float) = nativeEngineSetCueOffsetMs(ms)
        override fun engineStats(): LongArray = nativeEngineStats()
        override fun setParam(id: Int, deck: Int, v: Float) = nativeSetParam(id, deck, v)
        override fun getParam(id: Int, deck: Int): Float = nativeGetParam(id, deck)
        override fun deckCommand(type: Int, deck: Int, i: Int, kind: Int, d: Double): Boolean = nativeDeckCommand(type, deck, i, kind, d)
        override fun setActionTable(flat: IntArray) = nativeSetActionTable(flat)
        override fun decode(slot: Int, fd: Int, offset: Long, length: Long, targetRate: Int): Long = nativeDecode(slot, fd, offset, length, targetRate)
        override fun decodeProgress(slot: Int): Float = nativeDecodeProgress(slot)
        override fun decodeCancel(slot: Int) = nativeDecodeCancel(slot)
        override fun decodeError(slot: Int): Int = nativeDecodeError(slot)
        override fun trackInfo(handle: Long): LongArray = nativeTrackInfo(handle)
        override fun trackWave(handle: Long): ByteArray = nativeTrackWave(handle)
        override fun trackFree(handle: Long) = nativeTrackFree(handle)
        override fun deckLoad(deck: Int, handle: Long, id: Long): Boolean = nativeDeckLoad(deck, handle, id)
        override fun collectGarbage(): Int = nativeCollectGarbage()
        override fun engineState(): DoubleArray = nativeEngineState()
        override fun openStream(slot: Int, deviceId: Int, req: Int, sampleRate: Int, exclusive: Boolean): Int = nativeOpenStream(slot, deviceId, req, sampleRate, exclusive)
        override fun closeStream(slot: Int) = nativeCloseStream(slot)
        override fun setToneMask(slot: Int, mask: Int) = nativeSetToneMask(slot, mask)
        override fun setLevel(slot: Int, level: Float) = nativeSetLevel(slot, level)
        override fun streamStats(slot: Int): LongArray = nativeStreamStats(slot)
        override fun midiOpen(device: android.media.midi.MidiDevice, outPort: Int, inPort: Int): Int = nativeMidiOpen(device, outPort, inPort)
        override fun midiClose() = nativeMidiClose()
        override fun midiSend(bytes: ByteArray): Int = nativeMidiSend(bytes)
        override fun midiDrain(max: Int): LongArray = nativeMidiDrain(max)
        override fun midiCounters(): LongArray = nativeMidiCounters()
        override fun mappingLoad(flat: IntArray) = nativeMappingLoad(flat)
        override fun nowNanos(): Long = nativeNowNanos()
    }

    private external fun nativeEngineOpenMain(deviceId: Int, sampleRate: Int, channels: Int, exclusive: Boolean, bursts: Int): Int
    private external fun nativeEngineCloseMain()
    private external fun nativeEngineOpenSpeaker(deviceId: Int): Int
    private external fun nativeEngineCloseSpeaker()
    private external fun nativeEngineSetRoute(toSpeaker: Boolean)
    private external fun nativeEngineSetCueOffsetMs(ms: Float)
    private external fun nativeEngineStats(): LongArray
    private external fun nativeSetParam(id: Int, deck: Int, v: Float)
    private external fun nativeGetParam(id: Int, deck: Int): Float
    private external fun nativeDeckCommand(type: Int, deck: Int, i: Int, kind: Int, d: Double): Boolean
    private external fun nativeSetActionTable(flat: IntArray)
    private external fun nativeDecode(slot: Int, fd: Int, offset: Long, length: Long, targetRate: Int): Long
    private external fun nativeDecodeProgress(slot: Int): Float
    private external fun nativeDecodeCancel(slot: Int)
    private external fun nativeDecodeError(slot: Int): Int
    private external fun nativeTrackInfo(handle: Long): LongArray
    private external fun nativeTrackWave(handle: Long): ByteArray
    private external fun nativeTrackFree(handle: Long)
    private external fun nativeDeckLoad(deck: Int, handle: Long, id: Long): Boolean
    private external fun nativeCollectGarbage(): Int
    private external fun nativeEngineState(): DoubleArray

    private external fun nativeOpenStream(slot: Int, deviceId: Int, req: Int, sampleRate: Int, exclusive: Boolean): Int
    private external fun nativeCloseStream(slot: Int)
    private external fun nativeSetToneMask(slot: Int, mask: Int)
    private external fun nativeSetLevel(slot: Int, level: Float)
    private external fun nativeStreamStats(slot: Int): LongArray
    private external fun nativeMidiOpen(device: android.media.midi.MidiDevice, outPort: Int, inPort: Int): Int
    private external fun nativeMidiClose()
    private external fun nativeMidiSend(bytes: ByteArray): Int
    private external fun nativeMidiDrain(max: Int): LongArray
    private external fun nativeMidiCounters(): LongArray
    private external fun nativeMappingLoad(flat: IntArray)
    private external fun nativeNowNanos(): Long
}

/**
 * Every call into native code. Production uses the JNI library; JVM tests (Robolectric) install a
 * fake with [EngineBridge.useForTests] before the app starts, since the native library is built for
 * the phone only.
 */
interface NativeApi {
    fun engineOpenMain(deviceId: Int, sampleRate: Int, channels: Int, exclusive: Boolean, bursts: Int): Int
    fun engineCloseMain()
    fun engineOpenSpeaker(deviceId: Int): Int
    fun engineCloseSpeaker()
    fun engineSetRoute(toSpeaker: Boolean)
    fun engineSetCueOffsetMs(ms: Float)
    fun engineStats(): LongArray
    fun setParam(id: Int, deck: Int, v: Float)
    fun getParam(id: Int, deck: Int): Float
    fun deckCommand(type: Int, deck: Int, i: Int, kind: Int, d: Double): Boolean
    fun setActionTable(flat: IntArray)
    fun decode(slot: Int, fd: Int, offset: Long, length: Long, targetRate: Int): Long
    fun decodeProgress(slot: Int): Float
    fun decodeCancel(slot: Int)
    fun decodeError(slot: Int): Int
    fun trackInfo(handle: Long): LongArray
    fun trackWave(handle: Long): ByteArray
    fun trackFree(handle: Long)
    fun deckLoad(deck: Int, handle: Long, id: Long): Boolean
    fun collectGarbage(): Int
    fun engineState(): DoubleArray
    fun openStream(slot: Int, deviceId: Int, req: Int, sampleRate: Int, exclusive: Boolean): Int
    fun closeStream(slot: Int)
    fun setToneMask(slot: Int, mask: Int)
    fun setLevel(slot: Int, level: Float)
    fun streamStats(slot: Int): LongArray
    fun midiOpen(device: android.media.midi.MidiDevice, outPort: Int, inPort: Int): Int
    fun midiClose()
    fun midiSend(bytes: ByteArray): Int
    fun midiDrain(max: Int): LongArray
    fun midiCounters(): LongArray
    fun mappingLoad(flat: IntArray)
    fun nowNanos(): Long
}

/** Mirror of aux::StatIndex in Engine.h. Keep the order in sync. */
data class StreamStats(
    val open: Boolean,
    val channelCount: Int,
    val hwChannelCount: Int,
    val sampleRate: Int,
    val hwSampleRate: Int,
    val exclusive: Boolean,
    val perfMode: Int,
    val framesPerBurst: Int,
    val bufferSize: Int,
    val bufferCapacity: Int,
    val xruns: Int,
    val latencyMillis: Double?,
    val callbacks: Long,
    val format: Int,
    val deviceId: Int,
    val disconnects: Int,
    val channelMask: Long,
    val lastError: Int,
    val api: Int,
    val mmap: Boolean,
) {
    val perfModeName get() = when (perfMode) { 10 -> "None"; 11 -> "PowerSaving"; 12 -> "LowLatency"; else -> "$perfMode" }
    val apiName get() = when (api) { 1 -> "OpenSL ES"; 2 -> "AAudio"; else -> "?" }
    val formatName get() = when (format) { 1 -> "I16"; 2 -> "Float"; 3 -> "I24"; 4 -> "I32"; else -> "$format" }

    companion object {
        fun from(v: LongArray) = StreamStats(
            open = v[0] != 0L,
            channelCount = v[1].toInt(),
            hwChannelCount = v[2].toInt(),
            sampleRate = v[3].toInt(),
            hwSampleRate = v[4].toInt(),
            exclusive = v[5] == 0L,
            perfMode = v[6].toInt(),
            framesPerBurst = v[7].toInt(),
            bufferSize = v[8].toInt(),
            bufferCapacity = v[9].toInt(),
            xruns = v[10].toInt(),
            latencyMillis = if (v[11] < 0) null else v[11] / 1000.0,
            callbacks = v[12],
            format = v[13].toInt(),
            deviceId = v[14].toInt(),
            disconnects = v[15].toInt(),
            channelMask = v[16],
            lastError = v[17].toInt(),
            api = v[18].toInt(),
            mmap = v[19] != 0L,
        )

        /** Names for negative oboe::Result codes (AAudio error numbers). */
        fun resultName(code: Int): String = when (code) {
            0 -> "OK"
            -899 -> "ErrorDisconnected"
            -898 -> "ErrorIllegalArgument"
            -896 -> "ErrorInternal"
            -895 -> "ErrorInvalidState"
            -892 -> "ErrorInvalidHandle"
            -890 -> "ErrorUnimplemented"
            -889 -> "ErrorUnavailable"
            -888 -> "ErrorNoFreeHandles"
            -887 -> "ErrorNoMemory"
            -886 -> "ErrorNull"
            -885 -> "ErrorTimeout"
            -884 -> "ErrorWouldBlock"
            -883 -> "ErrorInvalidFormat"
            -882 -> "ErrorOutOfRange"
            -881 -> "ErrorNoService"
            -880 -> "ErrorInvalidRate"
            else -> "code $code"
        }
    }
}

/** Mirror of aux::EngineStat in DjEngine.h. Keep the order in sync. */
data class EngineStats(
    val mainOpen: Boolean = false,
    val mainRate: Int = 0,
    val mainChannels: Int = 0,
    val mainHwChannels: Int = 0,
    val mainBurst: Int = 0,
    val mainBuffer: Int = 0,
    val mainXruns: Int = 0,
    val mainLatencyMs: Double? = null,
    val mainMmap: Boolean = false,
    val mainExclusive: Boolean = false,
    val spkOpen: Boolean = false,
    val spkRate: Int = 0,
    val spkBurst: Int = 0,
    val spkXruns: Int = 0,
    val spkLatencyMs: Double? = null,
    val ringFill: Int = 0,
    val ringTarget: Int = 0,
    val spkUnderruns: Long = 0,
    val cueDelayFrames: Int = 0,
    val mainCallbacks: Long = 0,
    val mainDisconnects: Long = 0,
    val spkDisconnects: Long = 0,
    val callbackMaxUs: Long = 0,
    val routeToSpeaker: Boolean = false,
    val engineRate: Int = 44100,
) {
    companion object {
        fun from(v: LongArray) = EngineStats(
            mainOpen = v[0] != 0L, mainRate = v[1].toInt(), mainChannels = v[2].toInt(), mainHwChannels = v[3].toInt(),
            mainBurst = v[4].toInt(), mainBuffer = v[5].toInt(), mainXruns = v[6].toInt(),
            mainLatencyMs = if (v[7] < 0) null else v[7] / 1000.0, mainMmap = v[8] != 0L, mainExclusive = v[9] != 0L,
            spkOpen = v[10] != 0L, spkRate = v[11].toInt(), spkBurst = v[12].toInt(), spkXruns = v[13].toInt(),
            spkLatencyMs = if (v[14] < 0) null else v[14] / 1000.0, ringFill = v[15].toInt(), ringTarget = v[16].toInt(),
            spkUnderruns = v[17], cueDelayFrames = v[18].toInt(), mainCallbacks = v[19], mainDisconnects = v[20],
            spkDisconnects = v[21], callbackMaxUs = v[22], routeToSpeaker = v[23] != 0L, engineRate = v[24].toInt(),
        )
    }
}

/** Live state of one deck, read from native ~30 times a second. */
data class DeckLive(
    val pos: Double = 0.0,
    val cue: Double = 0.0,
    val frames: Long = 0,
    val rate: Float = 0f,
    val trackRate: Int = 0,
    val playing: Boolean = false,
    val previewing: Boolean = false,
    val scratching: Boolean = false,
    val keyLockActive: Boolean = false,
    val trackId: Long = 0,
    val peak: Float = 0f,
    val tempoRate: Float = 1f,
) {
    val seconds: Double get() = if (trackRate > 0) pos / trackRate else 0.0
    val durationSeconds: Double get() = if (trackRate > 0) frames.toDouble() / trackRate else 0.0
}

data class EngineState(
    val decks: List<DeckLive> = listOf(DeckLive(), DeckLive()),
    val masterPeak: Float = 0f,
    val cuePeak: Float = 0f,
    val limiterGain: Float = 1f,
    val midiActions: Long = 0,
    /** Headphone cue buttons; filled in by DeckEngine from the engine params, not by native code. */
    val pfl: List<Boolean> = listOf(false, false),
) {
    companion object {
        private const val F = 12

        fun from(v: DoubleArray): EngineState {
            val decks = (0 until 2).map { d ->
                val o = d * F
                DeckLive(
                    pos = v[o], cue = v[o + 1], frames = v[o + 2].toLong(), rate = v[o + 3].toFloat(),
                    trackRate = v[o + 4].toInt(), playing = v[o + 5] != 0.0, previewing = v[o + 6] != 0.0,
                    scratching = v[o + 7] != 0.0, keyLockActive = v[o + 8] != 0.0, trackId = v[o + 9].toLong(),
                    peak = v[o + 10].toFloat(), tempoRate = v[o + 11].toFloat(),
                )
            }
            val g = 2 * F
            return EngineState(decks, v[g].toFloat(), v[g + 1].toFloat(), v[g + 2].toFloat(), v[g + 3].toLong())
        }
    }
}
