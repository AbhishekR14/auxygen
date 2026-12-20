package com.auxygen.dj.midi

import android.content.Context
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiManager
import android.os.Handler
import android.os.Looper
import com.auxygen.dj.DiagLog
import com.auxygen.dj.audio.AudioDeviceFinder
import com.auxygen.dj.engine.EngineBridge

data class MidiEntry(
    val id: Int,
    val name: String,
    val manufacturer: String,
    val product: String,
    val type: Int,
    val inputPorts: Int,
    val outputPorts: Int,
    val info: MidiDeviceInfo,
) {
    val isInpulse get() = AudioDeviceFinder.looksLikeInpulse("$name $manufacturer $product")
    val typeName get() = when (type) {
        MidiDeviceInfo.TYPE_USB -> "USB"
        MidiDeviceInfo.TYPE_VIRTUAL -> "virtual"
        MidiDeviceInfo.TYPE_BLUETOOTH -> "BT"
        else -> "type$type"
    }

    fun describe() = "#$id [$typeName] \"$name\" mfr=\"$manufacturer\" product=\"$product\" in=$inputPorts out=$outputPorts"
}

/**
 * Finds the Inpulse through MidiManager and hands the opened device to native AMidi,
 * so MIDI never crosses the JVM on its way to the engine.
 */
class ControllerManager(context: Context) {
    /** Null on devices without MIDI support (and in JVM tests): then there is simply no controller. */
    private val mm: MidiManager? = context.getSystemService(MidiManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private var device: MidiDevice? = null
    var openName: String? = null
        private set
    private var callback: MidiManager.DeviceCallback? = null
    private val listeners = mutableListOf<() -> Unit>()
    private val _openFlow = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    /** Name of the open controller, or null. */
    val openFlow: kotlinx.coroutines.flow.StateFlow<String?> = _openFlow

    /** Called on the main thread whenever devices are added/removed or opened/closed. */
    fun addListener(l: () -> Unit) { listeners += l }
    fun removeListener(l: () -> Unit) { listeners -= l }
    private fun notifyChanged() { _openFlow.value = openName; listeners.toList().forEach { it() } }

    fun list(): List<MidiEntry> =
        (mm ?: return emptyList()).getDevicesForTransport(MidiManager.TRANSPORT_MIDI_BYTE_STREAM).map { i ->
            val p = i.properties
            MidiEntry(
                id = i.id,
                name = p.getString(MidiDeviceInfo.PROPERTY_NAME) ?: "",
                manufacturer = p.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER) ?: "",
                product = p.getString(MidiDeviceInfo.PROPERTY_PRODUCT) ?: "",
                type = i.type,
                inputPorts = i.inputPortCount,
                outputPorts = i.outputPortCount,
                info = i,
            )
        }

    fun open(entry: MidiEntry, onResult: (Boolean) -> Unit) {
        close()
        val mm = mm ?: return onResult(false)
        mm.openDevice(entry.info, { dev ->
            if (dev == null) {
                DiagLog.log("MIDI open FAILED: ${entry.name}")
                onResult(false)
                return@openDevice
            }
            // MidiDeviceInfo naming: an *output* port sends data from the device to us.
            val out = if (entry.outputPorts > 0) 0 else -1
            val inp = if (entry.inputPorts > 0) 0 else -1
            val r = EngineBridge.midiOpen(dev, out, inp)
            if (r == 0) {
                device = dev
                openName = entry.name
                DiagLog.log("MIDI opened: ${entry.describe()}")
                notifyChanged()
                onResult(true)
            } else {
                DiagLog.log("MIDI native open failed ($r): ${entry.name}")
                dev.close()
                onResult(false)
            }
        }, main)
    }

    fun close() {
        if (device != null) {
            EngineBridge.midiClose()
            runCatching { device?.close() }
            DiagLog.log("MIDI closed: $openName")
        }
        device = null
        openName = null
        notifyChanged()
    }

    fun watch(onAdded: (MidiEntry) -> Unit, onRemoved: (MidiDeviceInfo) -> Unit) {
        val cb = object : MidiManager.DeviceCallback() {
            override fun onDeviceAdded(info: MidiDeviceInfo) {
                val e = list().firstOrNull { it.id == info.id } ?: return
                DiagLog.log("MIDI + ${e.describe()}")
                onAdded(e)
                notifyChanged()
            }

            override fun onDeviceRemoved(info: MidiDeviceInfo) {
                DiagLog.log("MIDI - #${info.id} \"${info.properties.getString(MidiDeviceInfo.PROPERTY_NAME)}\"")
                if (openName != null && info.properties.getString(MidiDeviceInfo.PROPERTY_NAME) == openName) close()
                onRemoved(info)
                notifyChanged()
            }
        }
        callback = cb
        mm?.registerDeviceCallback(MidiManager.TRANSPORT_MIDI_BYTE_STREAM, { r -> main.post(r) }, cb)
    }

    fun unwatch() {
        callback?.let { mm?.unregisterDeviceCallback(it) }
        callback = null
    }
}
