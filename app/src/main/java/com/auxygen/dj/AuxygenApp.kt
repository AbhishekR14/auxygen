package com.auxygen.dj

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.auxygen.dj.audio.AudioDeviceFinder
import com.auxygen.dj.audio.OutputSettings
import com.auxygen.dj.audio.UsbPowerMonitor
import com.auxygen.dj.engine.DeckEngine
import com.auxygen.dj.library.LibraryRepository
import com.auxygen.dj.midi.ControllerManager
import com.auxygen.dj.midi.MappingStore
import com.auxygen.dj.midi.MidiHub
import com.auxygen.dj.spotify.PrefsSpotifyStore
import com.auxygen.dj.spotify.SpotifyRemote
import com.auxygen.dj.spotify.UrlConnectionTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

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
    lateinit var spotify: SpotifyRemote private set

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
        spotify = SpotifyRemote(
            scope = appScope,
            io = Dispatchers.IO,
            http = UrlConnectionTransport(),
            store = PrefsSpotifyStore(this),
            decks = decks,
            openUrl = { url -> startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) },
            thisDeviceName = Build.MODEL,
        ).also { it.start() }
        // Remote mode: every resolved control goes to Spotify (the native engine ignores them then).
        appScope.launch {
            midiHub.events.collect { batch ->
                if (!spotify.state.value.remoteMode) return@collect
                val m = mappings.mapping.value
                batch.forEach { e -> spotify.onResolved(m, e.control, e.value) }
            }
        }
        appScope.launch { spotify.leds.collect { decks.remoteLeds = it } }
    }
}

val android.content.Context.app: AuxygenApp get() = applicationContext as AuxygenApp
