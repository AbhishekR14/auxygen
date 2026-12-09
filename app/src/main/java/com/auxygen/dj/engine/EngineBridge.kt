package com.auxygen.dj.engine

/** JNI facade over the native engine (see app/src/main/cpp/jni_bridge.cpp). */
object EngineBridge {
    init {
        System.loadLibrary("auxygen")
    }

    const val SLOT_USB = 0
    const val SLOT_PHONE = 1

    enum class ChannelRequest(val code: Int, val label: String) {
        COUNT_4(0, "Oboe: channelCount = 4"),
        QUAD_MASK(1, "Oboe: channelMask = QUAD"),
        STEREO(2, "Oboe: channelCount = 2 (baseline)"),
    }

    fun openStream(slot: Int, deviceId: Int, req: ChannelRequest, sampleRate: Int, exclusive: Boolean): Int =
        nativeOpenStream(slot, deviceId, req.code, sampleRate, exclusive)

    fun closeStream(slot: Int) = nativeCloseStream(slot)
    fun setToneMask(slot: Int, mask: Int) = nativeSetToneMask(slot, mask)
    fun setLevel(slot: Int, level: Float) = nativeSetLevel(slot, level)
    fun streamStats(slot: Int): StreamStats = StreamStats.from(nativeStreamStats(slot))

    fun midiOpen(device: android.media.midi.MidiDevice, outPort: Int, inPort: Int): Int =
        nativeMidiOpen(device, outPort, inPort)

    fun midiClose() = nativeMidiClose()
    fun midiSend(vararg bytes: Int): Int = nativeMidiSend(ByteArray(bytes.size) { bytes[it].toByte() })
    /** Triples [timestamp, packed message, resolved control/value]; see MidiEvent.unpack. */
    fun midiDrain(max: Int = 1024): LongArray = nativeMidiDrain(max)
    fun mappingLoad(flat: IntArray) = nativeMappingLoad(flat)
    fun midiCounters(): LongArray = nativeMidiCounters()
    fun nowNanos(): Long = nativeNowNanos()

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
