package com.auxygen.dj.fake

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioProfile
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import androidx.lifecycle.ViewModelProvider
import com.auxygen.dj.AuxygenApp
import com.auxygen.dj.engine.EngineBridge
import kotlinx.coroutines.cancel
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.AudioDeviceInfoBuilder
import org.robolectric.shadows.AudioProfileBuilder
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.robolectric.shadows.util.DataSource
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.nio.file.Files

/**
 * The real app, started the way a phone would start it, except that:
 *  - the native engine is a [FakeEngine],
 *  - the phone has a speaker and the Inpulse's USB sound card plugged in,
 *  - a "Music" folder of test files is available through the folder picker ([FakeMusicFolder]).
 */
class TestApp : AuxygenApp() {
    override fun onCreate() {
        // Each test starts a new app in the same JVM. Stop the previous one's background loops,
        // or its MIDI loop would drain this test's fake controller.
        previous?.appScope?.cancel()
        previous = this
        engine = FakeEngine()
        EngineBridge.useForTests(engine)
        am = getSystemService(AudioManager::class.java)
        shadowOf(am).setOutputDevices(listOf(SPEAKER, INPULSE))
        makeMusicFolder()
        // The default ViewModel factory is a process-wide singleton holding the first Application it
        // saw. On a phone that is the only one; here each test has its own app, so start it fresh.
        ReflectionHelpers.setStaticField(ViewModelProvider.AndroidViewModelFactory::class.java, "_instance", null)
        super.onCreate()
    }

    /**
     * Robolectric keeps returning the first test's Application from applicationContext, so screens
     * (which find the app through it) would talk to a stale app. On a phone there is only one.
     */
    override fun getApplicationContext(): Context = this

    private fun makeMusicFolder() {
        val dir = Files.createTempDirectory("music").toFile()
        for (t in TRACKS) {
            val f = File(dir, t.path).apply { parentFile!!.mkdirs() }
            f.writeText(if (t.broken) "BROKEN" else "seconds=${t.seconds}\n" + "x".repeat(4000))
            val src = DataSource.toDataSource(this, FakeMusicFolder.documentUri(t.path))
            if (t.title != null) ShadowMediaMetadataRetriever.addMetadata(src, MediaMetadataRetriever.METADATA_KEY_TITLE, t.title)
            if (t.artist != null) ShadowMediaMetadataRetriever.addMetadata(src, MediaMetadataRetriever.METADATA_KEY_ARTIST, t.artist)
            ShadowMediaMetadataRetriever.addMetadata(src, MediaMetadataRetriever.METADATA_KEY_DURATION, "${t.seconds * 1000}")
        }
        File(dir, "notes.txt").writeText("not music")
        FakeMusicFolder.install(dir)
    }

    data class TestTrack(val path: String, val title: String?, val artist: String?, val seconds: Int, val broken: Boolean = false)

    companion object {
        lateinit var engine: FakeEngine
        private var previous: TestApp? = null
        lateinit var am: AudioManager

        /** Sorted by title, as the Decks list shows them. "Broken" has no tags and can't be decoded. */
        val TRACKS = listOf(
            TestTrack("Broken.mp3", null, null, 180, broken = true),
            TestTrack("House/Glass Rooftops.mp3", "Glass Rooftops", "Kite & Ember", 312),
            TestTrack("Low Tide.mp3", "Low Tide", "Harbor Lights", 401),
            TestTrack("Midnight Run.mp3", "Midnight Run", "Nova Lane", 245),
            TestTrack("Paper Planets.mp3", "Paper Planets", "Juno Vale", 198),
        )

        const val SPEAKER_ID = 2
        const val INPULSE_ID = 7
        val SPEAKER: AudioDeviceInfo = device(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, SPEAKER_ID, "Pixel", 48000, 0x3)
        // The MK2's sound card: 44.1 kHz only, 4 channels (master 1-2, headphones 3-4).
        val INPULSE: AudioDeviceInfo = device(AudioDeviceInfo.TYPE_USB_DEVICE, INPULSE_ID, "DJControl Inpulse 200 MK2", 44100, 0xF)

        /** Robolectric's builder only sets the type and profiles; the name, id and formats live on the audio port. */
        private fun device(type: Int, id: Int, name: String, rate: Int, indexMask: Int): AudioDeviceInfo {
            val profile = AudioProfileBuilder.newBuilder()
                .setFormat(AudioFormat.ENCODING_PCM_16BIT)
                .setSamplingRates(intArrayOf(rate))
                .setChannelMasks(intArrayOf(AudioFormat.CHANNEL_OUT_STEREO))
                .setChannelIndexMasks(intArrayOf(indexMask))
                .setEncapsulationType(AudioProfile.AUDIO_ENCAPSULATION_TYPE_NONE)
                .build()
            val info = AudioDeviceInfoBuilder.newBuilder().setType(type).setProfiles(listOf(profile)).build()
            val port = ReflectionHelpers.getField<Any>(info, "mPort")
            ReflectionHelpers.setField(port, "mName", name)
            ReflectionHelpers.setField(port, "mSamplingRates", intArrayOf(rate))
            ReflectionHelpers.setField(port, "mChannelMasks", intArrayOf(AudioFormat.CHANNEL_OUT_STEREO))
            ReflectionHelpers.setField(port, "mChannelIndexMasks", intArrayOf(indexMask))
            ReflectionHelpers.setField(port, "mFormats", intArrayOf(AudioFormat.ENCODING_PCM_16BIT))
            val handle = ReflectionHelpers.callConstructor(
                Class.forName("android.media.AudioHandle"),
                ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, id),
            )
            ReflectionHelpers.setField(port, "mHandle", handle)
            return info
        }
    }
}
