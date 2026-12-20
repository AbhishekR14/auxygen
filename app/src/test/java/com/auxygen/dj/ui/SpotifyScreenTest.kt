package com.auxygen.dj.ui

import android.app.Application
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.auxygen.dj.spotify.NowPlaying
import com.auxygen.dj.spotify.Playback
import com.auxygen.dj.spotify.RemoteCommand
import com.auxygen.dj.spotify.SpotifyDevice
import com.auxygen.dj.spotify.SpotifyPlaylist
import com.auxygen.dj.spotify.SpotifyState
import com.auxygen.dj.spotify.SpotifyUser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Renders the Spotify tab on the JVM at the Pixel's landscape size and checks its buttons. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w915dp-h412dp-land-xhdpi")
class SpotifyScreenTest {
    @get:Rule val rule = createComposeRule()

    private class Recorder : SpotifyActions {
        val calls = mutableListOf<String>()
        override fun setVisible(v: Boolean) { calls += "visible $v" }
        override fun setClientId(id: String) { calls += "clientId $id" }
        override fun login() { calls += "login" }
        override fun cancelLogin() { calls += "cancelLogin" }
        override fun logout() { calls += "logout" }
        override fun setRemoteMode(on: Boolean) { calls += "remote $on" }
        override fun perform(c: RemoteCommand) { calls += "perform $c" }
        override fun setVolume(percent: Int) { calls += "volume $percent" }
        override fun select(index: Int) { calls += "select $index" }
        override fun playPlaylist(index: Int) { calls += "playPlaylist $index" }
        override fun transferTo(deviceId: String) { calls += "transfer $deviceId" }
        override fun refresh() { calls += "refresh" }
        override fun clearMessage() { calls += "clearMessage" }
        override fun openSpotifyApp() { calls += "openSpotify" }
    }

    private fun show(s: SpotifyState, a: SpotifyActions) = rule.setContent {
        MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF4FC3F7))) {
            Surface(Modifier.fillMaxSize()) { Box(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) { SpotifyContent(s, a) } }
        }
    }

    private fun save(name: String) {
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use {
            rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    private val playlists = listOf(
        SpotifyPlaylist("p0", "spotify:playlist:p0", "Warm-up", "DJ Test", 42),
        SpotifyPlaylist("p1", "spotify:playlist:p1", "Peak time", "DJ Test", 61),
        SpotifyPlaylist("p2", "spotify:playlist:p2", "House classics", "DJ Test", 120),
        SpotifyPlaylist("p3", "spotify:playlist:p3", "Afterhours", "DJ Test", 18),
        SpotifyPlaylist("p4", "spotify:playlist:p4", "Disco edits", "Friend", null),
    )

    private val connected = SpotifyState(
        clientId = "abc123",
        connected = true,
        user = SpotifyUser("dj", "DJ Test", "premium"),
        playback = Playback(
            isPlaying = true, progressMs = 83_000,
            item = NowPlaying("spotify:track:x", "Move Your Body", "Marshall Jefferson", "House classics", 300_000),
            device = SpotifyDevice("phone-1", "Pixel 9", "Smartphone", true, 72, true),
            shuffle = true, repeat = "context", contextUri = "spotify:playlist:p2",
        ),
        progressMs = 83_000,
        devices = listOf(
            SpotifyDevice("phone-1", "Pixel 9", "Smartphone", true, 72, true),
            SpotifyDevice("laptop-1", "Studio laptop", "Computer", false, 50, true),
        ),
        playlists = playlists,
        browseIndex = 2,
        remoteMode = true,
        volumePercent = 72,
    )

    @Test fun setupScreenAsksForTheClientId() {
        val rec = Recorder()
        show(SpotifyState(), rec)
        rule.onNodeWithText("http://127.0.0.1:8898/callback").assertExists()
        rule.onNodeWithText("Connect Spotify").assertIsNotEnabled()
        save("spotify-setup")
        assertTrue(rec.calls.contains("visible true"))
    }

    @Test fun setupConnects() {
        val rec = Recorder()
        show(SpotifyState(clientId = "abc123"), rec)
        rule.onNodeWithText("Connect Spotify").performClick()
        assertEquals("login", rec.calls.last())
    }

    @Test fun remoteScreenShowsPlaybackAndRoutesTaps() {
        val rec = Recorder()
        show(connected, rec)
        rule.onNodeWithText("Move Your Body").assertExists()
        rule.onNodeWithText("1:23").assertExists()
        rule.onNodeWithText("5:00").assertExists()
        rule.onNodeWithText("On: decks are off, Spotify plays through the controller").assertExists()
        save("spotify-remote")

        rule.onNodeWithText("⏭").performClick()
        rule.onNodeWithText("❚❚").performClick()
        rule.onNodeWithText("Peak time").performClick()
        rule.onNodeWithText("Play here").performClick()
        rule.onNodeWithText("Open Spotify").performClick()
        rule.onNodeWithText("Disconnect").performClick()
        assertEquals(
            listOf("perform Next", "perform TogglePlay", "playPlaylist 1", "transfer laptop-1", "openSpotify", "logout"),
            rec.calls.filter { !it.startsWith("visible") },
        )
    }

    @Test fun errorsShowAndCanBeDismissed() {
        val rec = Recorder()
        show(connected.copy(error = "Spotify Premium is needed to control playback."), rec)
        rule.onNodeWithText("Spotify Premium is needed to control playback.").assertExists()
        rule.onNodeWithText("✕").performClick()
        assertEquals("clearMessage", rec.calls.last())
    }
}
