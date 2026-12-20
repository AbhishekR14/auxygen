package com.auxygen.dj.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.BatteryManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.auxygen.dj.DiagLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Tracks whether the controller stays attached (checkpoint: 10 minutes) and logs any
 * detach/re-attach, which is what a USB brown-out looks like from the phone's side.
 * Android does not expose VBUS voltage, so "power OK" = no unexpected detaches.
 */
class UsbPowerMonitor(private val context: Context) {
    data class Snapshot(
        val controllerPresent: Boolean,
        val description: String,
        val maxPowerMa: Int?,
        val connectedForMs: Long,
        val detachCount: Int,
        val attachCount: Int,
        val batteryPct: Int,
        val batteryCurrentMa: Int,
        val charging: Boolean,
    )

    private val usb = context.getSystemService(UsbManager::class.java)
    private val battery = context.getSystemService(BatteryManager::class.java)
    private var connectedSince: Long? = null
    private var detaches = 0
    private var attaches = 0

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            val name = dev?.let { describe(it) } ?: "?"
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    DiagLog.log("USB attached: $name")
                    if (dev != null && isHercules(dev)) { attaches++; connectedSince = SystemClock.elapsedRealtime() }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    DiagLog.log("USB DETACHED: $name")
                    if (dev != null && isHercules(dev)) { detaches++; connectedSince = null }
                }
            }
        }
    }

    fun start() {
        val f = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(context, receiver, f, ContextCompat.RECEIVER_EXPORTED)
        if (findController() != null) connectedSince = SystemClock.elapsedRealtime()
    }

    private val _state = MutableStateFlow<Snapshot?>(null)
    /** Refreshed every second while [poll] runs; drives the battery/charge chip in the top bar. */
    val state: StateFlow<Snapshot?> = _state

    fun poll(scope: CoroutineScope) = scope.launch {
        while (isActive) {
            _state.value = snapshot()
            delay(1000)
        }
    }

    fun stop() {
        runCatching { context.unregisterReceiver(receiver) }
    }

    fun snapshot(): Snapshot {
        val dev = findController()
        if (dev != null && connectedSince == null) connectedSince = SystemClock.elapsedRealtime()
        if (dev == null && connectedSince != null) {
            // Missed the broadcast (e.g. app was paused) but the device is gone.
            DiagLog.log("USB controller no longer listed")
            detaches++
            connectedSince = null
        }
        val status = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_STATUS)
        return Snapshot(
            controllerPresent = dev != null,
            description = dev?.let { describe(it) } ?: "not attached",
            maxPowerMa = dev?.let { d -> runCatching { if (d.configurationCount > 0) d.getConfiguration(0).maxPower else null }.getOrNull() },
            connectedForMs = connectedSince?.let { SystemClock.elapsedRealtime() - it } ?: 0,
            detachCount = detaches,
            attachCount = attaches,
            batteryPct = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            // Int.MIN_VALUE means the phone doesn't report it; keep that marker rather than dividing it.
            batteryCurrentMa = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                .let { if (it == Int.MIN_VALUE) it else it / 1000 },
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL,
        )
    }

    fun allUsbDevices(): List<String> = usb.deviceList.values.map { describe(it) }

    private fun findController(): UsbDevice? = usb.deviceList.values.firstOrNull { isHercules(it) }

    companion object {
        const val HERCULES_VENDOR_ID = 0x06F8

        fun isHercules(d: UsbDevice): Boolean =
            d.vendorId == HERCULES_VENDOR_ID || AudioDeviceFinder.looksLikeInpulse(d.productName ?: "")

        fun describe(d: UsbDevice): String {
            val name = runCatching { d.productName }.getOrNull() ?: d.deviceName
            val mfr = runCatching { d.manufacturerName }.getOrNull() ?: "?"
            return "\"$name\" by $mfr (VID 0x%04X PID 0x%04X, %d interfaces)".format(
                d.vendorId, d.productId, d.interfaceCount
            )
        }
    }
}
