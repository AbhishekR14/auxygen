package com.auxygen.dj

import android.app.Application
import com.auxygen.dj.audio.AudioDeviceFinder
import com.auxygen.dj.audio.OutputSettings
import com.auxygen.dj.audio.UsbPowerMonitor
import com.auxygen.dj.engine.DeckEngine
import com.auxygen.dj.library.LibraryRepository
import com.auxygen.dj.midi.ControllerManager
import com.auxygen.dj.midi.MappingStore
import com.auxygen.dj.midi.MidiHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** App-wide singletons. The controller connection lives here, not in any one screen. */
open class AuxygenApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    lateinit var controller: ControllerManager private set
    lateinit var midiHub: MidiHub private set
    lateinit var mappings: MappingStore private set
    lateinit var usbPower: UsbPowerMonitor private set
    lateinit var audioDevices: AudioDeviceFinder private set
    lateinit var library: LibraryRepository private set
    lateinit var outputs: OutputSettings private set
    lateinit var decks: DeckEngine private set

    override fun onCreate() {
        super.onCreate()
        mappings = MappingStore(this).also { it.load() }
        midiHub = MidiHub(appScope)
        usbPower = UsbPowerMonitor(this).also { it.start(); it.poll(appScope) }
        audioDevices = AudioDeviceFinder(this)
        outputs = OutputSettings(this)
        audioDevices.watch {}
        library = LibraryRepository(this, appScope)
        controller = ControllerManager(this)
        // Auto-connect to the Inpulse now and whenever it is plugged in.
        controller.list().firstOrNull { it.isInpulse }?.let { controller.open(it) {} }
        controller.watch(
            onAdded = { e -> if (e.isInpulse && controller.openName == null) controller.open(e) {} },
            onRemoved = {},
        )
        decks = DeckEngine(this, appScope, audioDevices, outputs, controller, mappings, midiHub).also { it.start() }
    }
}

val android.content.Context.app: AuxygenApp get() = applicationContext as AuxygenApp
