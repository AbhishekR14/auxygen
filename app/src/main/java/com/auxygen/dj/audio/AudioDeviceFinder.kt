package com.auxygen.dj.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.auxygen.dj.DiagLog

data class OutputDevice(
    val id: Int,
    val type: Int,
    val product: String,
    val address: String,
    val channelCounts: List<Int>,
    val channelIndexMasks: List<Int>,
    val channelMasks: List<Int>,
    val sampleRates: List<Int>,
    val encodings: List<Int>,
    val profiles: List<String>,
    val info: AudioDeviceInfo,
) {
    val typeName: String get() = AudioDeviceFinder.typeName(type)
    val isUsb: Boolean get() = type == AudioDeviceInfo.TYPE_USB_DEVICE || type == AudioDeviceInfo.TYPE_USB_HEADSET
    val isInpulse: Boolean get() = isUsb && AudioDeviceFinder.looksLikeInpulse(product)
    val isBuiltinSpeaker: Boolean get() = type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    val isBluetooth: Boolean get() = type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
        type == AudioDeviceInfo.TYPE_BLE_HEADSET || type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
        type == AudioDeviceInfo.TYPE_BLE_BROADCAST

    /** Outputs that make sense as a master/speaker destination (not earpiece, telephony, ...). */
    val isMasterCandidate: Boolean get() = isUsb || isBuiltinSpeaker || isBluetooth ||
        type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
        type == AudioDeviceInfo.TYPE_HDMI

    /** Friendly label for pickers. */
    val label: String get() = when {
        isInpulse -> "DJ controller (RCA out)"
        isBuiltinSpeaker -> "Phone speaker"
        isBluetooth -> "Bluetooth: $product"
        else -> "$typeName: $product"
    }

    fun describe(): String = buildString {
        append("#$id ${typeName} \"$product\"")
        if (address.isNotEmpty()) append(" addr=$address")
        append("\n  channelCounts=${channelCounts.ifEmpty { listOf("any") }}")
        append(" sampleRates=${sampleRates.ifEmpty { listOf("any") }}")
        append("\n  encodings=${encodings.map { AudioDeviceFinder.encodingName(it) }.ifEmpty { listOf("any") }}")
        if (channelIndexMasks.isNotEmpty()) append("\n  indexMasks=${channelIndexMasks.map { "0x" + it.toString(16) }}")
        if (channelMasks.isNotEmpty()) append("\n  positionMasks=${channelMasks.map { "0x" + it.toString(16) }}")
        profiles.forEach { append("\n  profile: $it") }
    }
}

class AudioDeviceFinder(context: Context) {
    private val am = context.getSystemService(AudioManager::class.java)
    private var callback: AudioDeviceCallback? = null

    fun outputs(): List<OutputDevice> =
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { d ->
            OutputDevice(
                id = d.id,
                type = d.type,
                product = d.productName.toString(),
                address = d.address,
                channelCounts = d.channelCounts.toList(),
                channelIndexMasks = d.channelIndexMasks.toList(),
                channelMasks = d.channelMasks.toList(),
                sampleRates = d.sampleRates.toList(),
                encodings = d.encodings.toList(),
                profiles = d.audioProfiles.map { p ->
                    "${encodingName(p.format)} rates=${p.sampleRates.toList()} " +
                        "idxMasks=${p.channelIndexMasks.map { "0x" + it.toString(16) }} " +
                        "posMasks=${p.channelMasks.map { "0x" + it.toString(16) }}"
                },
                info = d,
            )
        }

    private val listeners = mutableListOf<() -> Unit>()

    /** Logs add/remove of every output device; listeners run on the main thread. */
    fun watch(listener: () -> Unit) {
        listeners += listener
        if (callback != null) return
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) {
                added.filter { it.isSink }.forEach { DiagLog.log("AUDIO + ${typeName(it.type)} \"${it.productName}\" id=${it.id}") }
                listeners.toList().forEach { it() }
            }

            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) {
                removed.filter { it.isSink }.forEach { DiagLog.log("AUDIO - ${typeName(it.type)} \"${it.productName}\" id=${it.id}") }
                listeners.toList().forEach { it() }
            }
        }
        callback = cb
        am.registerAudioDeviceCallback(cb, Handler(Looper.getMainLooper()))
    }

    fun unwatch(listener: () -> Unit) {
        listeners -= listener
    }

    companion object {
        fun looksLikeInpulse(name: String): Boolean {
            val n = name.lowercase()
            return "inpulse" in n || "djcontrol" in n || "hercules" in n
        }

        fun typeName(t: Int): String = when (t) {
            AudioDeviceInfo.TYPE_USB_DEVICE -> "USB_DEVICE"
            AudioDeviceInfo.TYPE_USB_HEADSET -> "USB_HEADSET"
            AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB_ACCESSORY"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "BUILTIN_SPEAKER"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "EARPIECE"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> "SPEAKER_SAFE"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BT_A2DP"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BT_SCO"
            AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE_HEADSET"
            AudioDeviceInfo.TYPE_BLE_SPEAKER -> "BLE_SPEAKER"
            AudioDeviceInfo.TYPE_BLE_BROADCAST -> "BLE_BROADCAST"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "WIRED_HEADPHONES"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "WIRED_HEADSET"
            AudioDeviceInfo.TYPE_HDMI -> "HDMI"
            AudioDeviceInfo.TYPE_TELEPHONY -> "TELEPHONY"
            AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "REMOTE_SUBMIX"
            AudioDeviceInfo.TYPE_HEARING_AID -> "HEARING_AID"
            else -> "type$t"
        }

        fun encodingName(e: Int): String = when (e) {
            AudioFormat.ENCODING_PCM_16BIT -> "PCM16"
            AudioFormat.ENCODING_PCM_FLOAT -> "FLOAT"
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> "PCM24"
            AudioFormat.ENCODING_PCM_32BIT -> "PCM32"
            AudioFormat.ENCODING_PCM_8BIT -> "PCM8"
            else -> "enc$e"
        }
    }
}
