package com.auxygen.dj.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.auxygen.dj.engine.DeckLive
import com.auxygen.dj.engine.DeckSettings
import com.auxygen.dj.engine.EngineState
import com.auxygen.dj.engine.EngineStats
import com.auxygen.dj.engine.LoadedTrack
import com.auxygen.dj.library.TrackEntity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

/**
 * Renders the Decks screen on the JVM (no phone, no native engine) at the Pixel's landscape
 * size, saves screenshots to app/build/screenshots/, and checks the on-screen buttons reach
 * the right actions.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w915dp-h412dp-land-xhdpi")
class DecksScreenTest {
    @get:Rule val rule = createComposeRule()

    private class Recorder : DecksActions {
        val calls = mutableListOf<String>()
        override fun play(deck: Int) { calls += "play $deck" }
        override fun cue(deck: Int, down: Boolean) { calls += "cue $deck ${if (down) "down" else "up"}" }
        override fun toStart(deck: Int) { calls += "toStart $deck" }
        override fun eject(deck: Int) { calls += "eject $deck" }
        override fun seek(deck: Int, fraction: Double) { calls += "seek $deck" }
        override fun togglePfl(deck: Int) { calls += "pfl $deck" }
        override fun select(index: Int) { calls += "select $index" }
        override fun load(deck: Int, track: TrackEntity) { calls += "load $deck ${track.title}" }
        override fun setQuery(q: String) { calls += "query $q" }
        override fun clearMessage() { calls += "clearMessage" }
        override fun updateSettings(f: (DeckSettings) -> DeckSettings) { calls += "settings" }
        override fun setBufferBursts(bursts: Int) { calls += "buffer $bursts" }
    }

    private fun track(i: Int, title: String, artist: String, sec: Long) = TrackEntity(
        uri = "content://test/$i", sourceUri = "content://test", displayName = "$title.mp3", title = title, artist = artist,
        album = "", durationMs = sec * 1000, sizeBytes = 0, mime = "audio/mpeg", folder = "Music", lastModified = 0, addedAt = i.toLong(),
    )

    /** A plausible waveform: kick every half second (bass) over a busier top end. */
    private fun wave(seconds: Int, bpm: Double, seed: Int): ByteArray {
        val bins = seconds * 44100 / LoadedTrack.WAVE_BIN
        val out = ByteArray(bins * 2)
        val beat = 60.0 / bpm
        for (b in 0 until bins) {
            val t = b * LoadedTrack.WAVE_BIN / 44100.0
            val phase = (t % beat) / beat
            val kick = exp(-phase * 12)
            val hats = 0.25 + 0.15 * abs(sin(t * 37.0 + seed))
            val section = if ((t / 16).toInt() % 4 == 3) 0.5 else 1.0
            val peak = ((0.35 * hats + 0.6 * kick) * section).coerceIn(0.0, 1.0)
            out[2 * b] = (peak * 255).toInt().toByte()
            out[2 * b + 1] = (kick * 0.9 * section * 255).toInt().coerceIn(0, 255).toByte()
        }
        return out
    }

    private val tracks = listOf(
        track(1, "Midnight Run", "Nova Lane", 245),
        track(2, "Glass Rooftops", "Kite & Ember", 312),
        track(3, "Low Tide (Extended Mix)", "Harbor Lights", 401),
        track(4, "Paper Planets", "Juno Vale", 198),
        track(5, "Saffron", "The Quiet Arcade", 276),
        track(6, "Afterglow Avenue", "Mira Sol", 333),
    )

    private fun state(): DecksUiState {
        val a = LoadedTrack(1, tracks[0], 245L * 44100, 44100, wave(245, 124.0, 1))
        val b = LoadedTrack(2, tracks[2], 401L * 44100, 44100, wave(401, 122.0, 2))
        return DecksUiState(
            engine = EngineState(
                decks = listOf(
                    DeckLive(pos = 61.3 * 44100, cue = 60.0 * 44100, frames = a.frames, rate = 1.0f, trackRate = 44100,
                        playing = true, trackId = 1, peak = 0.62f, tempoRate = 1.0f),
                    DeckLive(pos = 32.0 * 44100, cue = 32.0 * 44100, frames = b.frames, rate = 0f, trackRate = 44100,
                        playing = false, trackId = 2, peak = 0f, tempoRate = 1.0164f),
                ),
                masterPeak = 0.71f, cuePeak = 0.55f, limiterGain = 1f,
            ),
            loaded = listOf(a, b),
            stats = EngineStats(mainOpen = true, mainRate = 44100, mainChannels = 4, mainHwChannels = 4, mainBurst = 96,
                mainLatencyMs = 9.4, mainMmap = true, mainExclusive = true, callbackMaxUs = 410, engineRate = 44100),
            settings = DeckSettings(),
            audioStatus = "Master on the controller (RCA), headphones on the controller",
            pfl = listOf(false, true),
            tracks = tracks,
            browseIndex = 3,
        )
    }

    private fun setContent(ui: DecksUiState, a: DecksActions, settingsOpen: Boolean = false) = rule.setContent {
        MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF4FC3F7))) {
            Surface(Modifier.fillMaxSize()) { DecksContent(ui, a, initialSettingsOpen = settingsOpen) }
        }
    }

    private fun save(name: String, bmp: Bitmap) {
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun rendersBothDecksAndTheLibrary() {
        val rec = Recorder()
        setContent(state(), rec)
        save("decks", rule.onRoot().captureToImage().asAndroidBitmap())
        rule.onAllNodesWithText("Midnight Run").onFirst().assertExists()  // deck title (also in the list)
        rule.onNodeWithText("Low Tide (Extended Mix)", substring = false, useUnmergedTree = true)
        rule.onNodeWithText("+1.64%", substring = true).assertExists()
        rule.onNodeWithText("1:01.3", substring = true).assertExists()
    }

    @Test fun buttonsReachTheEngine() {
        val rec = Recorder()
        setContent(state().copy(browseIndex = 0), rec)  // list at the top
        rule.onNodeWithText("❚❚").performClick()                    // deck 1 is playing: pause
        rule.onNodeWithText("▶").performClick()                     // deck 2 is paused: play
        rule.onAllNodesWithText("CUE")[1].performTouchInput { down(center); up() }
        rule.onAllNodesWithText("2 ▶")[1].performClick()            // "Glass Rooftops" to deck 2
        rule.onNodeWithText("🎧1").performClick()
        rule.waitForIdle()
        assertEquals(
            listOf("play 0", "play 1", "cue 1 down", "cue 1 up", "select 1", "load 1 Glass Rooftops", "pfl 0"),
            rec.calls,
        )
    }

    @Test fun settingsDialog() {
        setContent(state(), Recorder(), settingsOpen = true)
        rule.onNodeWithText("Deck settings").assertExists()
        rule.onNodeWithText("Done").assertExists()
        rule.onAllNodesWithText("Key lock (tempo changes keep the pitch)").assertCountEquals(2)  // one per deck
        rule.onNodeWithText("TEMPO fader: push away from you (up) = faster").assertExists()
    }
}
