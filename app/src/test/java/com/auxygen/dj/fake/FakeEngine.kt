package com.auxygen.dj.fake

import com.auxygen.dj.engine.EngineActions
import com.auxygen.dj.engine.EngineBridge
import com.auxygen.dj.engine.NativeApi
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Stands in for the native engine in JVM tests. It keeps enough state to behave like the real
 * one from the app's side: streams open and close, tracks decode from the file descriptor the app
 * passes in, decks play and move, CUE follows the CDJ rules, and controller messages reach the
 * engine's action table. The real DSP, decoder and MIDI parsing are covered by the C++ host tests.
 *
 * Test "audio files" are text: `seconds=245` sets the length, `BROKEN` makes the decode fail.
 */
class FakeEngine : NativeApi {
    class Deck {
        var frames = 0L
        var rate = 0
        var pos = 0.0
        var cue = 0.0
        var playing = false
        var previewing = false
        var trackId = 0L
    }

    private class Decoded(val frames: Long, val rate: Int)

    val decks = arrayOf(Deck(), Deck())
    private val params = HashMap<Pair<Int, Int>, Float>()
    private val handles = HashMap<Long, Decoded>()
    private var nextHandle = 1L
    private val decodeErrors = IntArray(4)
    private var actionTable = IntArray(0)
    private val midiQueue = ConcurrentLinkedQueue<Long>()
    private var lastTick = System.nanoTime()

    // What the app asked for, for assertions.
    @Volatile var mainDevice = 0; private set
    @Volatile var mainChannels = 0; private set
    @Volatile var mainRate = 0; private set
    @Volatile var speakerDevice = 0; private set
    @Volatile var routeToSpeaker = false; private set
    /** Bytes the last decode read through the file descriptor, per slot. */
    val bytesRead = LongArray(4)
    val midiSent: MutableList<List<Int>> = java.util.Collections.synchronizedList(mutableListOf())
    val log: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

    // ------------------------------------------------------------------ test controls

    /**
     * A controller message as the native MIDI thread would handle it: the engine applies the
     * action table, and the resolved control goes to the Kotlin side through midiDrain.
     */
    @Synchronized
    fun controllerSends(control: Int, value: Int, status: Int = 0x90, data1: Int = 0, data2: Int = value and 0x7F) {
        applyAction(control, value)
        val packed = (3L shl 24) or (status.toLong() shl 16) or (data1.toLong() shl 8) or data2.toLong()
        val resolved = ((control + 1).toLong() shl 32) or (value.toLong() and 0xFFFFFFFFL)
        midiQueue.add(System.nanoTime()); midiQueue.add(packed); midiQueue.add(resolved)
    }

    @Synchronized fun param(id: Int, deck: Int): Float = params[id to deck] ?: defaultParam(id)

    // ------------------------------------------------------------------ streams

    @Synchronized
    override fun engineOpenMain(deviceId: Int, sampleRate: Int, channels: Int, exclusive: Boolean, bursts: Int): Int {
        mainDevice = deviceId; mainRate = sampleRate; mainChannels = channels
        log += "openMain dev=$deviceId rate=$sampleRate ch=$channels excl=$exclusive bursts=$bursts"
        return 0
    }

    @Synchronized override fun engineCloseMain() { if (mainDevice != 0) log += "closeMain"; mainDevice = 0 }

    @Synchronized
    override fun engineOpenSpeaker(deviceId: Int): Int { speakerDevice = deviceId; log += "openSpeaker dev=$deviceId"; return 0 }

    @Synchronized override fun engineCloseSpeaker() { if (speakerDevice != 0) log += "closeSpeaker"; speakerDevice = 0 }
    @Synchronized override fun engineSetRoute(toSpeaker: Boolean) { routeToSpeaker = toSpeaker }
    override fun engineSetCueOffsetMs(ms: Float) {}

    @Synchronized
    override fun engineStats(): LongArray = LongArray(25).also { v ->
        val main = mainDevice != 0
        v[0] = if (main) 1 else 0; v[1] = mainRate.toLong(); v[2] = mainChannels.toLong(); v[3] = mainChannels.toLong()
        v[4] = 96; v[5] = 192; v[7] = if (main) 9_000 else -1; v[8] = 1; v[9] = 1
        v[10] = if (speakerDevice != 0) 1 else 0; v[11] = 48000; v[12] = 240; v[14] = if (speakerDevice != 0) 20_000 else -1
        v[22] = 400; v[23] = if (routeToSpeaker) 1 else 0
        v[24] = (if (main) mainRate else 48000).toLong()
    }

    // ------------------------------------------------------------------ decks

    @Synchronized override fun setParam(id: Int, deck: Int, v: Float) { params[id to deck] = v }
    @Synchronized override fun getParam(id: Int, deck: Int): Float = param(id, deck)

    private fun defaultParam(id: Int): Float = when (id) {
        EngineBridge.P.TEMPO, EngineBridge.P.FILTER, EngineBridge.P.EQ_HIGH, EngineBridge.P.EQ_LOW,
        EngineBridge.P.GAIN, EngineBridge.P.CROSSFADER -> 0.5f
        EngineBridge.P.VOLUME -> 1f
        else -> 0f
    }

    @Synchronized
    override fun deckCommand(type: Int, deck: Int, i: Int, kind: Int, d: Double): Boolean {
        val k = decks[deck]
        when (type) {
            EngineBridge.Cmd.PLAY -> if (k.frames > 0) { k.playing = !k.playing; k.previewing = false }
            EngineBridge.Cmd.CUE_DOWN -> when {
                k.frames == 0L -> {}
                k.playing -> { k.playing = false; k.pos = k.cue }
                kotlin.math.abs(k.pos - k.cue) < 1.0 -> { k.previewing = true; k.playing = true }
                else -> k.cue = k.pos
            }
            EngineBridge.Cmd.CUE_UP -> if (k.previewing) { k.previewing = false; k.playing = false; k.pos = k.cue }
            EngineBridge.Cmd.TO_START -> { k.pos = 0.0; k.cue = 0.0 }
            EngineBridge.Cmd.SEEK -> k.pos = d.coerceIn(0.0, 1.0) * k.frames
        }
        log += "deck$deck cmd=$type"
        return true
    }

    @Synchronized override fun setActionTable(flat: IntArray) { actionTable = flat }

    private fun applyAction(control: Int, value: Int) {
        var i = 0
        while (i + 3 < actionTable.size) {
            if (actionTable[i] == control) {
                val action = actionTable[i + 1]
                val deck = actionTable[i + 2]
                val max = actionTable[i + 3].coerceAtLeast(1)
                val v = value.toFloat() / max
                when (action) {
                    EngineActions.PLAY -> if (value > 0) deckCommand(EngineBridge.Cmd.PLAY, deck, 0, 0, 0.0)
                    EngineActions.CUE -> deckCommand(if (value > 0) EngineBridge.Cmd.CUE_DOWN else EngineBridge.Cmd.CUE_UP, deck, 0, 0, 0.0)
                    EngineActions.PFL -> if (value > 0) setParam(EngineBridge.P.PFL, deck, if (param(EngineBridge.P.PFL, deck) > 0.5f) 0f else 1f)
                    EngineActions.VOLUME -> setParam(EngineBridge.P.VOLUME, deck, v)
                    EngineActions.TEMPO -> setParam(EngineBridge.P.TEMPO, deck, v)
                    EngineActions.GAIN -> setParam(EngineBridge.P.GAIN, deck, v)
                    EngineActions.EQ_HIGH -> setParam(EngineBridge.P.EQ_HIGH, deck, v)
                    EngineActions.EQ_LOW -> setParam(EngineBridge.P.EQ_LOW, deck, v)
                    EngineActions.FILTER -> setParam(EngineBridge.P.FILTER, deck, v)
                    EngineActions.CROSSFADER -> setParam(EngineBridge.P.CROSSFADER, -1, v)
                }
                log += "action $action deck$deck value=$value"
            }
            i += 4
        }
    }

    /** Tempo rate as the real engine computes it (default: fader toward you = faster). */
    private fun tempoRate(deck: Int): Double {
        val range = params[EngineBridge.P.TEMPO_RANGE to deck] ?: 0.08f
        var x = (param(EngineBridge.P.TEMPO, deck) - 0.5f) * 2f
        if (param(EngineBridge.P.TEMPO_INVERT, -1) < 0.5f) x = -x
        return 1.0 + x * range
    }

    @Synchronized
    override fun engineState(): DoubleArray {
        val now = System.nanoTime()
        val dt = (now - lastTick) / 1e9
        lastTick = now
        val out = DoubleArray(2 * 12 + 4)
        decks.forEachIndexed { d, k ->
            if (k.playing && k.frames > 0) k.pos = (k.pos + dt * k.rate * tempoRate(d)).coerceAtMost(k.frames.toDouble())
            if (k.pos >= k.frames && k.playing) k.playing = false
            val o = d * 12
            out[o] = k.pos; out[o + 1] = k.cue; out[o + 2] = k.frames.toDouble(); out[o + 3] = if (k.playing) tempoRate(d) else 0.0
            out[o + 4] = k.rate.toDouble(); out[o + 5] = if (k.playing) 1.0 else 0.0; out[o + 6] = if (k.previewing) 1.0 else 0.0
            out[o + 8] = param(EngineBridge.P.KEY_LOCK, d).toDouble(); out[o + 9] = k.trackId.toDouble()
            out[o + 10] = if (k.playing) 0.7 else 0.0; out[o + 11] = tempoRate(d)
        }
        val g = 24
        out[g] = if (decks.any { it.playing }) 0.7 else 0.0; out[g + 2] = 1.0
        return out
    }

    // ------------------------------------------------------------------ tracks

    override fun decode(slot: Int, fd: Int, offset: Long, length: Long, targetRate: Int): Long {
        // Read the file through the descriptor the app opened, as the real decoder does.
        val bytes = runCatching { File("/proc/self/fd/$fd").readBytes() }.getOrNull()
        synchronized(this) {
            bytesRead[slot] = bytes?.size?.toLong() ?: -1
            val text = bytes?.toString(Charsets.UTF_8) ?: ""
            if (bytes == null || text.startsWith("BROKEN")) { decodeErrors[slot] = -3; return 0 }
            val seconds = Regex("seconds=(\\d+)").find(text)?.groupValues?.get(1)?.toLong() ?: 200
            val h = nextHandle++
            handles[h] = Decoded(seconds * targetRate, targetRate)
            decodeErrors[slot] = 0
            log += "decode slot=$slot bytes=${bytes.size} rate=$targetRate"
            return h
        }
    }

    override fun decodeProgress(slot: Int): Float = 1f
    override fun decodeCancel(slot: Int) {}
    @Synchronized override fun decodeError(slot: Int): Int = decodeErrors[slot]
    @Synchronized override fun trackInfo(handle: Long): LongArray = handles[handle]!!.let { longArrayOf(it.frames, it.rate.toLong()) }

    @Synchronized
    override fun trackWave(handle: Long): ByteArray {
        val bins = (handles[handle]!!.frames / 256).toInt()
        return ByteArray(bins * 2) { i -> if (i % 2 == 0) (40 + (i / 2 % 172) / 2).toByte() else (if (i / 2 % 172 < 20) 120 else 10).toByte() }
    }

    @Synchronized override fun trackFree(handle: Long) { handles.remove(handle) }

    @Synchronized
    override fun deckLoad(deck: Int, handle: Long, id: Long): Boolean {
        val k = decks[deck]
        if (handle == 0L) { k.frames = 0; k.rate = 0; k.pos = 0.0; k.cue = 0.0; k.playing = false; k.trackId = 0; return true }
        val t = handles.remove(handle) ?: return false
        k.frames = t.frames; k.rate = t.rate; k.pos = 0.0; k.cue = 0.0; k.playing = false; k.trackId = id
        log += "deck$deck loaded id=$id"
        return true
    }

    override fun collectGarbage(): Int = 0

    // ------------------------------------------------------------------ test tones and MIDI

    override fun openStream(slot: Int, deviceId: Int, req: Int, sampleRate: Int, exclusive: Boolean): Int = 0
    override fun closeStream(slot: Int) {}
    override fun setToneMask(slot: Int, mask: Int) {}
    override fun setLevel(slot: Int, level: Float) {}
    override fun streamStats(slot: Int): LongArray = LongArray(20).also { it[11] = -1 }
    override fun midiOpen(device: android.media.midi.MidiDevice, outPort: Int, inPort: Int): Int = 0
    override fun midiClose() {}
    override fun midiSend(bytes: ByteArray): Int { midiSent += bytes.map { it.toInt() and 0xFF }; return bytes.size }

    @Synchronized
    override fun midiDrain(max: Int): LongArray {
        val out = ArrayList<Long>()
        while (out.size + 3 <= max * 3) {
            val a = midiQueue.poll() ?: break
            out += a; out += midiQueue.poll()!!; out += midiQueue.poll()!!
        }
        if (out.isNotEmpty()) log += "midiDrain ${out.size / 3} events"
        return out.toLongArray()
    }

    override fun midiCounters(): LongArray = LongArray(8)
    override fun mappingLoad(flat: IntArray) {}
    override fun nowNanos(): Long = System.nanoTime()
}
