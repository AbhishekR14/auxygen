package com.auxygen.dj

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import com.auxygen.dj.engine.EngineBridge
import com.auxygen.dj.fake.FakeEngine
import com.auxygen.dj.fake.FakeMusicFolder
import com.auxygen.dj.fake.TestApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/**
 * The whole app on a JVM: the real activity, screens, view models, Room library, folder scan,
 * settings and controller routing, with a [FakeEngine] in place of the native audio engine
 * (see TestApp). Screenshots of each step go to app/build/screenshots/app-*.png.
 *
 * What this can't cover: real sound, the USB controller's MIDI and LEDs, and decoding real
 * audio files. Those need the phone; the engine's DSP is covered by the C++ host tests.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w915dp-h412dp-land-xhdpi")
class FullAppTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private val engine: FakeEngine get() = TestApp.engine
    private val app: AuxygenApp get() = rule.activity.application as AuxygenApp

    // ------------------------------------------------------------------ helpers

    /** Lets the app's coroutines and timers run (Robolectric's clock only moves when told to). */
    private fun waitFor(what: String, timeoutMs: Long = 8000, cond: () -> Boolean) {
        val end = System.currentTimeMillis() + timeoutMs
        while (true) {
            rule.waitForIdle()
            if (cond()) return
            if (System.currentTimeMillis() > end) {
                shot("timeout")
                throw AssertionError("Timed out waiting for: $what\nengine log:\n" + engine.log.takeLast(20).joinToString("\n") +
                    "\napp log:\n" + DiagLog.events.value.takeLast(20).joinToString("\n"))
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40))
            Thread.sleep(15)
        }
    }

    private fun shows(text: String, substring: Boolean = false) =
        rule.onAllNodesWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun textOf(node: SemanticsNodeInteraction): String =
        node.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text } ?: ""

    private fun deckText(deck: Int, part: String) = textOf(rule.onNodeWithTag("deck$deck.$part", useUnmergedTree = true))

    private fun tab(name: String) { rule.onNodeWithText(name).performClick(); rule.waitForIdle() }

    private fun shot(name: String) {
        val dir = File("build/screenshots").apply { mkdirs() }
        val bmp = rule.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "app-$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Library tab → "+ Pick a folder" → the system picker returns the Music folder. */
    private fun addMusicFolder() {
        tab("Library")
        rule.onNodeWithText("+ Pick a folder").performClick()
        rule.waitForIdle()
        val shadow = shadowOf(rule.activity)
        val request = shadow.nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT_TREE, request.intent.action)
        val result = Intent().setData(FakeMusicFolder.treeUri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        // Straight to this activity's result registry: Robolectric's receiveResult() matches requests by
        // intent and can route an identical intent to an earlier test's activity.
        rule.runOnUiThread { rule.activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK, result) }
        waitFor("library scan finds the 5 songs") { shows("5 / 5") }
    }

    /** Index of a song in the Decks list (sorted by title; "Broken" has no tags, so its file name). */
    private fun row(title: String) = TestApp.TRACKS.indexOfFirst { (it.title ?: it.path.substringBefore('.')) == title }

    private fun loadChip(deck: Int, title: String) {
        val i = row(title)
        rule.onNodeWithTag("decks.list").performScrollToIndex(i)
        rule.onNodeWithTag("track.$i.load$deck").performClick()
    }

    private fun waitLoaded(deck: Int, title: String) = waitFor("deck ${deck + 1} shows \"$title\"") {
        deckText(deck, "title") == title && !deckText(deck, "time").endsWith("−0:00.0")
    }

    private fun control(id: String): Int = app.mappings.mapping.value.controls.indexOfFirst { it.id == id }.also {
        assertTrue("starter map has $id", it >= 0)
    }

    // ------------------------------------------------------------------ tests

    @Test fun startsOnTheControllerSoundCard() {
        // Controller plugged in at start: 4 channels (master + headphones) at the MK2's 44.1 kHz.
        waitFor("engine opened the controller") { engine.mainDevice == TestApp.INPULSE_ID }
        assertEquals(4, engine.mainChannels)
        assertEquals(44100, engine.mainRate)
        assertEquals(0, engine.speakerDevice)
        waitFor("status text") { shows("Master on the controller (RCA)", substring = true) }
        assertTrue(shows("No tracks yet: add a folder in the Library tab."))
        shot("1-start")
    }

    /** The bug from the first phone test: songs in the library but an empty list on the Decks tab. */
    @Test fun folderSongsShowOnTheDecksTab() {
        addMusicFolder()
        assertTrue("subfolders are scanned", shows("Glass Rooftops"))
        assertFalse("non-audio files are skipped", shows("notes", substring = true))
        shot("2-library")
        tab("Decks")
        waitFor("Decks list shows the songs") { shows("5 tracks", substring = true) }
        for (t in listOf("Broken", "Glass Rooftops", "Low Tide", "Midnight Run", "Paper Planets")) {
            rule.onNodeWithTag("decks.list").performScrollToIndex(row(t))
            assertTrue("$t on the Decks tab", shows(t))
        }
        rule.onNodeWithTag("decks.list").performScrollToIndex(0)
        shot("3-decks-list")
    }

    @Test fun loadPlayCueAndSearchFromTheScreen() {
        addMusicFolder()
        tab("Decks")
        waitFor("songs listed") { shows("5 tracks", substring = true) }

        loadChip(0, "Midnight Run")
        waitLoaded(0, "Midnight Run")
        val size = File(FakeMusicFolder.root, "Midnight Run.mp3").length()
        assertEquals("decoder read the whole file through the descriptor", size, engine.bytesRead[0])
        assertEquals(245L * 44100, engine.decks[0].frames)
        assertTrue(deckText(0, "time"), deckText(0, "time").endsWith("−4:05.0"))

        rule.onNodeWithTag("deck0.play").performClick()
        waitFor("deck 1 plays") { engine.decks[0].playing }
        waitFor("time moves and ❚❚ shows") { !deckText(0, "time").startsWith("0:00.0") && shows("❚❚") }
        shot("4-playing")

        // A playing deck can't be replaced by accident.
        loadChip(0, "Paper Planets")
        waitFor("refusal message") { shows("Deck 1 is playing", substring = true) }
        assertEquals("Midnight Run", deckText(0, "title"))
        rule.onNodeWithText("OK").performClick()

        // CUE while playing: back to the cue point and stop (CDJ).
        rule.onNodeWithTag("deck0.cue").performTouchInput { down(center); up() }
        waitFor("stopped at the cue point") { !engine.decks[0].playing && deckText(0, "time").startsWith("0:00.0") }

        // Second deck, while the first is stopped.
        loadChip(1, "Low Tide")
        waitLoaded(1, "Low Tide")

        // A file that can't be decoded says so and leaves the deck as it was.
        loadChip(0, "Broken")
        waitFor("decode error message") { shows("Could not load \"Broken\"", substring = true) }
        assertEquals("Midnight Run", deckText(0, "title"))
        rule.onNodeWithText("OK").performClick()

        // Long-press ⏮ ejects.
        rule.onNodeWithTag("deck0.start").performTouchInput { longClick() }
        waitFor("deck 1 empty") { deckText(0, "title") == "Empty deck" && engine.decks[0].frames == 0L }

        // Search.
        rule.onNode(hasSetTextAction()).performTextInput("tide")
        waitFor("search narrows the list") { shows("1 tracks", substring = true) }
        assertFalse(shows("Paper Planets"))
        shot("5-search")
    }

    @Test fun controllerBrowsesLoadsAndPlays() {
        addMusicFolder()
        tab("Decks")
        waitFor("songs listed") { shows("5 tracks", substring = true) }

        // BROWSER: turn two steps (relative value 2), then LOAD on deck B.
        engine.controllerSends(control("mixer.browse.turn"), 2, status = 0xB0, data1 = 0x01, data2 = 2)
        waitFor("selection moved to Low Tide") { app.decks.browseIndex.value == 2 }
        engine.controllerSends(control("deckB.load"), 127, status = 0x92, data1 = 0x0D)
        waitLoaded(1, "Low Tide")

        engine.controllerSends(control("deckB.play"), 127, status = 0x92, data1 = 0x07)
        waitFor("deck 2 plays") { engine.decks[1].playing && shows("❚❚") }

        // BROWSER push loads the deck that isn't playing (deck A here).
        engine.controllerSends(control("mixer.browse.turn"), -1, status = 0xB0, data1 = 0x01, data2 = 0x7F)
        waitFor("selection moved up") { app.decks.browseIndex.value == 1 }
        engine.controllerSends(control("mixer.browse.push"), 127, status = 0x90, data1 = 0x00)
        waitLoaded(0, "Glass Rooftops")
        assertTrue("deck 2 still playing", engine.decks[1].playing)

        // Mixer controls reach the engine.
        engine.controllerSends(control("deckB.pfl"), 127, status = 0x92, data1 = 0x0C)
        assertEquals(1f, engine.param(EngineBridge.P.PFL, 1))
        waitFor("🎧2 lit on screen") { app.decks.state.value.pfl[1] }
        engine.controllerSends(control("deckA.volume"), 8192, status = 0xB1, data1 = 0x00)
        assertEquals(0.5f, engine.param(EngineBridge.P.VOLUME, 0), 0.01f)
        engine.controllerSends(control("mixer.crossfader"), 0, status = 0xB0, data1 = 0x00)
        assertEquals(0f, engine.param(EngineBridge.P.CROSSFADER, -1))
        shot("6-controller")

        // PLAY again pauses.
        engine.controllerSends(control("deckB.play"), 127, status = 0x92, data1 = 0x07)
        waitFor("deck 2 paused") { !engine.decks[1].playing }
    }

    @Test fun unplugPausesAndReplugRestores() {
        addMusicFolder()
        tab("Decks")
        waitFor("songs listed") { shows("5 tracks", substring = true) }
        loadChip(0, "Paper Planets")
        waitLoaded(0, "Paper Planets")
        rule.onNodeWithTag("deck0.play").performClick()
        waitFor("playing") { engine.decks[0].playing }

        shadowOf(TestApp.am).removeOutputDevice(TestApp.INPULSE, true)
        waitFor("controller gone: deck paused, phone speaker opened") {
            !engine.decks[0].playing && engine.mainDevice == 0 && engine.speakerDevice == TestApp.SPEAKER_ID
        }
        waitFor("status") { shows("No controller: master on Phone speaker", substring = true) }
        shot("7-unplugged")

        shadowOf(TestApp.am).addOutputDevice(TestApp.INPULSE, true)
        waitFor("controller back") { engine.mainDevice == TestApp.INPULSE_ID && engine.speakerDevice == 0 }
        waitFor("status") { shows("Master on the controller (RCA)", substring = true) }
        assertEquals("track still loaded", "Paper Planets", deckText(0, "title"))
    }

    @Test fun settingsReachTheEngineAndPersist() {
        waitFor("engine running") { engine.mainDevice != 0 }
        rule.onNodeWithText("⚙ Settings").performClick()
        rule.waitForIdle()
        shot("8-settings")
        rule.onNodeWithText("TEMPO fader: push away from you (up) = faster").performScrollTo().performClick()
        waitFor("tempo direction flipped") { engine.param(EngineBridge.P.TEMPO_INVERT, -1) == 1f }
        rule.onAllNodesWithText("±16%").onFirst().performScrollTo().performClick()
        waitFor("deck 1 range ±16%") { engine.param(EngineBridge.P.TEMPO_RANGE, 0) == 0.16f }
        rule.onNodeWithText("Safe").performScrollTo().performClick()
        waitFor("stream re-opened with 4 bursts") { engine.log.any { it.contains("bursts=4") } }
        rule.onNodeWithText("Done").performClick()

        val prefs = app.getSharedPreferences("decks", 0)
        assertTrue(prefs.getBoolean("tempoUpIsFaster", false))
        assertEquals(0.16f, prefs.getFloat("range0", 0f))
        assertEquals(4, prefs.getInt("bufferBursts", 0))
    }

    @Test fun everyTabOpens() {
        waitFor("engine running") { engine.mainDevice != 0 }
        tab("Spotify"); waitFor("Spotify tab, signed out") { shows("Spotify remote mode") && shows("Connect Spotify") }; shot("9-spotify")
        tab("Output"); waitFor("Output tab") { shows("Speakers (master mix) play through") }; shot("9-output")
        tab("MIDI learn"); waitFor("MIDI learn tab") { shows("learned", substring = true) }; shot("10-learn")
        tab("Mapping test"); waitFor("Mapping test tab") { shows("starter map", substring = true) }; shot("11-mapping-test")
        tab("Library"); waitFor("Library tab") { shows("+ Pick a folder") }

        // Diagnostics (long-press the title) frees the sound card for its own tests and gives it back.
        rule.onNodeWithText("Auxygen").performTouchInput { longClick() }
        waitFor("diagnostics open, engine stepped aside") { shows("Auxygen · Diagnostics") && engine.mainDevice == 0 }
        shot("12-diagnostics")
        rule.onAllNodesWithText("Close").onFirst().performClick()  // top bar (Diagnostics has its own "Close" buttons)
        waitFor("engine back on the controller") { engine.mainDevice == TestApp.INPULSE_ID }
    }
}
