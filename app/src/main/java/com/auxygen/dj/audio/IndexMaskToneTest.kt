package com.auxygen.dj.audio

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin

/**
 * Fallback (a), second half: Java AudioTrack with a channel *index* mask (0xF = channels 0..3,
 * no speaker positions). Some USB stacks only expose >2 channels this way.
 * Phase 0 only; the real engine stays in native Oboe.
 */
class IndexMaskToneTest {
    @Volatile private var running = false
    @Volatile var toneMask = 0
    @Volatile var level = 0.1f
    private var track: AudioTrack? = null
    private var worker: Thread? = null

    /** Returns a human-readable result line. */
    fun start(device: AudioDeviceInfo, sampleRate: Int): String {
        stop()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(sampleRate)
            .setChannelIndexMask(0xF)
            .build()
        val t = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
        } catch (e: Exception) {
            return "AudioTrack(indexMask=0xF, $sampleRate Hz) failed: ${e.message}"
        }
        t.setPreferredDevice(device)
        t.play()
        track = t
        running = true
        val ch = t.channelCount
        worker = thread(name = "IndexMaskTone", priority = Thread.MAX_PRIORITY) {
            val frames = 256
            val buf = FloatArray(frames * ch)
            var p0 = 0.0
            var p1 = 0.0
            val gains = FloatArray(ch)
            while (running) {
                val mask = toneMask
                val lvl = level
                for (f in 0 until frames) {
                    val s0 = sin(p0).toFloat()
                    val s1 = sin(p1).toFloat()
                    p0 += 2 * PI * 440.0 / sampleRate; if (p0 > 2 * PI) p0 -= 2 * PI
                    p1 += 2 * PI * 880.0 / sampleRate; if (p1 > 2 * PI) p1 -= 2 * PI
                    for (c in 0 until ch) {
                        val target = if ((mask shr c) and 1 == 1) lvl else 0f
                        gains[c] += (target - gains[c]) * 0.002f
                        buf[f * ch + c] = gains[c] * if (c < 2) s0 else s1
                    }
                }
                t.write(buf, 0, buf.size, AudioTrack.WRITE_BLOCKING)
            }
        }
        // Routing is resolved asynchronously; give it a moment before reporting.
        Thread.sleep(150)
        val routed = t.routedDevice
        return "AudioTrack indexMask=0xF: channels=$ch rate=${t.sampleRate} " +
            "routed=${routed?.let { "#${it.id} ${AudioDeviceFinder.typeName(it.type)} \"${it.productName}\"" } ?: "unknown"} " +
            "perf=${if (t.performanceMode == AudioTrack.PERFORMANCE_MODE_LOW_LATENCY) "LowLatency" else t.performanceMode} " +
            "underruns=${t.underrunCount}"
    }

    fun underruns(): Int = track?.underrunCount ?: 0
    val isRunning get() = running

    fun stop() {
        running = false
        worker?.join(500)
        worker = null
        track?.let { runCatching { it.stop() }; it.release() }
        track = null
    }
}
