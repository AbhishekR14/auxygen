package com.auxygen.dj.spotify

import com.auxygen.dj.midi.ControllerMapping
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/**
 * Spotify remote mode end to end, without a phone, a controller or a Spotify account:
 * a virtual Inpulse 200 MK2 (the starter map's control indices and values, exactly what MidiHub
 * delivers after the native resolver) drives [SpotifyRemote], which talks to [FakeSpotify].
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SpotifyRemoteTest {
    private val mapping = ControllerMapping.fromJson(File("src/main/assets/mappings/inpulse200mk2.json").readText())

    private class MemStore(override var clientId: String, override var tokens: Tokens?) : SpotifyStore

    private class Decks : DeckLock {
        var locked = false
        override fun lockDecks() { locked = true }
        override fun unlockDecks() { locked = false }
    }

    private inner class Rig(val ts: TestScope, signedIn: Boolean = true, expiresAt: Long = 3_600_000) {
        val fake = FakeSpotify()
        val store = MemStore("client-123", if (signedIn) Tokens("access-1", "refresh-1", expiresAt) else null)
        val decks = Decks()
        var browser: (String) -> Unit = {}
        val remote = SpotifyRemote(
            scope = ts.backgroundScope,
            io = StandardTestDispatcher(ts.testScheduler),
            http = fake,
            store = store,
            decks = decks,
            openUrl = { browser(it) },
            thisDeviceName = "Pixel 9",
            accountsBase = FakeSpotify.ACCOUNTS,
            apiBase = FakeSpotify.API,
            newReceiver = { LoopbackReceiver(0) },
            now = { ts.testScheduler.currentTime },
        )
        val s get() = remote.state.value

        fun settle(ms: Long = 1500) { ts.advanceTimeBy(ms); ts.runCurrent() }

        // ---- the virtual Inpulse 200 MK2
        private fun idx(id: String) = mapping.controls.indexOfFirst { it.id == id }.also { require(it >= 0) { "no $id in the starter map" } }
        fun press(id: String) { remote.onResolved(mapping, idx(id), 127); remote.onResolved(mapping, idx(id), 0) }
        fun turn(id: String, ticks: Int) = remote.onResolved(mapping, idx(id), ticks)
        fun move(id: String, pos: Double) = remote.onResolved(mapping, idx(id), (pos * mapping.controls[idx(id)].maxValue).roundToInt())

        fun callsSince(n: Int) = fake.apiCalls().drop(n)
    }

    @Test fun signInWithPkceThroughTheLoopbackRedirect() = runTest {
        val r = Rig(this, signedIn = false)
        r.remote.start()
        var challenge = ""
        var redirect = ""
        r.browser = { url ->
            // What the phone's browser does: the user approves, Spotify redirects to 127.0.0.1.
            val q = queryParams(url)
            challenge = q.getValue("code_challenge")
            redirect = q.getValue("redirect_uri")
            thread { httpGet("$redirect?code=${r.fake.issuedCode}&state=${q["state"]}") }
        }
        r.remote.login()
        r.settle()
        assertTrue(r.s.error ?: "", r.s.connected)
        assertFalse(r.s.signingIn)
        assertEquals("the verifier sent matches the challenge", challenge, Pkce.challenge(r.fake.lastVerifier!!))
        assertEquals(redirect, r.fake.lastRedirect)
        assertEquals("refresh-1", r.store.tokens!!.refreshToken)
        assertEquals("DJ Test", r.s.user!!.name)
        assertEquals(4, r.s.playlists.size)
        assertEquals(2, r.s.devices.size)
    }

    @Test fun signInStateMismatchIsRejected() = runTest {
        val r = Rig(this, signedIn = false)
        r.browser = { url -> thread { httpGet("${queryParams(url)["redirect_uri"]}?code=${r.fake.issuedCode}&state=forged") } }
        r.remote.login()
        r.settle()
        assertFalse(r.s.connected)
        assertNull(r.store.tokens)
        assertEquals("The sign-in answer didn't match. Try again.", r.s.error)
    }

    @Test fun virtualInpulseDrivesSpotify() = runTest {
        val r = Rig(this)
        r.remote.start()
        r.remote.setVisible(true)
        r.settle()
        assertEquals(listOf("Warm-up", "Peak time", "House classics", "Afterhours"), r.s.playlists.map { it.name })

        // Remote mode off: the controller belongs to the decks, Spotify hears nothing.
        var n = r.fake.apiCalls().size
        r.press("deckA.play")
        r.settle()
        assertTrue(r.callsSince(n).none { !it.startsWith("GET") })

        r.remote.setRemoteMode(true)
        assertTrue("decks locked", r.decks.locked)

        // BROWSER to the third playlist, push: plays it on this phone (Pixel 9), nothing was active.
        r.turn("mixer.browse.turn", 2)
        assertEquals(2, r.s.browseIndex)
        r.press("mixer.browse.push")
        r.settle()
        assertEquals("phone-1", r.fake.active)
        assertEquals("House classics", r.fake.context!!.name)
        assertTrue(r.fake.playing)
        assertTrue(r.fake.apiCalls().contains("PUT /me/player/play?device_id=phone-1"))
        assertEquals("Move Your Body", r.s.playback!!.item!!.name)
        assertEquals(true, r.remote.leds.value["deckA.play"])

        // PLAY on either deck: pause, then resume on the active device (no device_id).
        r.press("deckB.play")
        r.settle()
        assertFalse(r.fake.playing)
        assertEquals(false, r.remote.leds.value["deckB.play"])
        r.press("deckA.play")
        r.settle()
        assertTrue(r.fake.playing)
        assertEquals("PUT /me/player/play", r.fake.apiCalls().last { it.startsWith("PUT /me/player/play") })

        // SYNC = next, CUE near the start = previous.
        r.press("deckA.sync")
        r.settle()
        assertEquals("Promised", r.s.playback!!.item!!.name)
        r.press("deckB.cue")
        r.settle()
        assertEquals(0, r.fake.trackIndex)

        // Jog: a burst of turns becomes one seek once the hand stops.
        n = r.fake.apiCalls().size
        val startPos = r.s.progressMs  // the estimate moves on while the track plays
        repeat(12) { r.turn("deckA.jog.turnTop", 5); advanceTimeBy(8); runCurrent() }
        r.settle()
        val seeks = r.callsSince(n).filter { it.contains("/seek") }
        assertEquals(seeks.toString(), 1, seeks.size)
        // 60 ticks × 80 ms = 4.8 s ahead, plus the ~0.35 s the track played while the jog turned and settled
        assertTrue("${r.fake.progressMs - startPos}", r.fake.progressMs - startPos in 4_800L..5_300L)

        // CUE past 3 s = back to the start of the same track.
        r.press("deckA.cue")
        r.settle()
        assertEquals(0L, r.fake.progressMs)
        assertEquals(0, r.fake.trackIndex)

        // SHIFT + jog searches 8× faster; pad 4 jumps 10 s.
        var before = r.s.progressMs
        r.turn("deckB.shift.jog.search", 10)
        r.settle()
        assertTrue("${r.fake.progressMs - before}", r.fake.progressMs - before in 6_400L..6_900L)  // 10 × 640 ms + play time
        before = r.s.progressMs
        r.press("deckA.hotcue.pad4")
        r.settle()
        assertTrue("${r.fake.progressMs - before}", r.fake.progressMs - before in 10_000L..10_500L)

        // Pads 1 and 2: shuffle and repeat, with their LEDs.
        r.press("deckA.hotcue.pad1")
        r.press("deckB.hotcue.pad2")
        r.settle()
        assertTrue(r.fake.shuffle)
        assertEquals("context", r.fake.repeat)
        assertEquals(true, r.remote.leds.value["deckA.hotcue.pad1"])
        assertEquals(true, r.remote.leds.value["deckB.hotcue.pad2"])
        r.press("deckA.hotcue.pad2")
        r.settle()
        assertEquals("track", r.fake.repeat)

        // Channel fader up over 0.6 s: a handful of volume calls, ending at 100 %.
        n = r.fake.apiCalls().size
        for (i in 0..60) { r.move("deckA.volume", i / 60.0); advanceTimeBy(10); runCurrent() }
        r.settle()
        val vols = r.callsSince(n).filter { it.contains("/volume") }
        assertTrue(vols.toString(), vols.size in 2..5)
        assertEquals(100, r.fake.volume)
        assertEquals(100, r.s.volumePercent)

        // Mixer controls have no Spotify meaning: nothing is sent.
        n = r.fake.apiCalls().size
        r.move("mixer.crossfader", 1.0)
        r.move("deckA.eqLow", 0.0)
        r.move("deckB.filter", 0.2)
        r.move("deckA.tempo", 0.9)
        r.press("deckA.pfl")
        r.press("deckA.jog.touch")
        r.settle(200)
        assertTrue(r.callsSince(n).toString(), r.callsSince(n).none { !it.startsWith("GET") })

        // Spotify asks us to slow down: say so, and stop polling for Retry-After seconds.
        r.fake.rateLimitNext = 1
        r.press("deckA.sync")
        r.settle(500)
        assertEquals("Spotify asked us to slow down. Trying again in 7 s.", r.s.error)
        n = r.fake.apiCalls().size
        r.settle(5_000)
        assertTrue(r.callsSince(n).toString(), r.callsSince(n).none { it == "GET /me/player" })
        r.settle(3_000)
        assertTrue(r.callsSince(n).any { it == "GET /me/player" })

        // Remote mode off: decks back, LEDs released, the controller no longer reaches Spotify.
        r.remote.setRemoteMode(false)
        assertFalse(r.decks.locked)
        assertTrue(r.remote.leds.value.isEmpty())
        n = r.fake.apiCalls().size
        r.press("deckA.play")
        r.settle(300)
        assertTrue(r.callsSince(n).none { !it.startsWith("GET") })
    }

    @Test fun clearErrorsForPremiumAndNoDevice() = runTest {
        val r = Rig(this)
        r.remote.start()
        r.settle()
        r.remote.setRemoteMode(true)
        r.press("deckA.sync")  // nothing is active anywhere yet
        r.settle()
        assertEquals("No active Spotify device. Open Spotify on this phone, or pick a device.", r.s.error)
        r.fake.premium = false
        r.press("mixer.browse.push")
        r.settle()
        assertEquals("Spotify Premium is needed to control playback.", r.s.error)
        r.fake.premium = true
        r.press("mixer.browse.push")
        r.settle()
        assertNull("a command that works clears the error", r.s.error)
    }

    @Test fun expiredTokenIsRefreshedAndSaved() = runTest {
        val r = Rig(this, expiresAt = 0)  // already expired
        r.remote.start()
        r.settle()
        assertTrue(r.s.connected)
        assertEquals(1, r.fake.refreshes)
        assertEquals("access-2", r.store.tokens!!.accessToken)
        assertEquals("refresh-1", r.store.tokens!!.refreshToken)
        assertEquals("DJ Test", r.s.user!!.name)
    }

    @Test fun revokedSignInDisconnectsAndUnlocksTheDecks() = runTest {
        val r = Rig(this)
        r.remote.start()
        r.settle()
        r.remote.setRemoteMode(true)
        assertTrue(r.decks.locked)
        r.store.tokens = Tokens("stale", "revoked", 0)
        r.press("deckA.sync")
        r.settle()
        assertFalse(r.s.connected)
        assertFalse(r.s.remoteMode)
        assertFalse(r.decks.locked)
        assertNull(r.store.tokens)
        assertEquals("Spotify signed you out. Connect again.", r.s.error)
    }

    @Test fun remoteModeNeedsASignInAndLogoutGivesTheDecksBack() = runTest {
        val r = Rig(this, signedIn = false)
        r.remote.setRemoteMode(true)
        assertFalse(r.s.remoteMode)
        assertFalse(r.decks.locked)
        assertEquals("Connect Spotify first.", r.s.error)

        val r2 = Rig(this)
        r2.remote.start()
        r2.settle()
        r2.remote.setRemoteMode(true)
        r2.remote.logout()
        assertFalse(r2.decks.locked)
        assertFalse(r2.s.connected)
        assertNull(r2.store.tokens)
        assertEquals("client-123", r2.store.clientId)
    }

    @Test fun everyStarterMapControlHasAKnownRole() {
        // Which controls do something in remote mode. A new control in the map makes this fail,
        // so its remote-mode role gets decided on purpose.
        val mapped = mapping.controls.filter { c ->
            RemoteControls.commandFor(c.id, if (c.behaviour.startsWith("relative")) 1 else c.maxValue.coerceAtLeast(1), c.maxValue) != null
        }.map { it.id }.toSet()
        val perDeck = listOf("play", "cue", "shift.cue", "sync", "shift.sync", "jog.turnTop", "jog.turnSide", "shift.jog.search",
            "hotcue.pad1", "hotcue.pad2", "hotcue.pad3", "hotcue.pad4", "volume", "load")
        val expected = listOf("deckA", "deckB").flatMap { d -> perDeck.map { "$d.$it" } }.toSet() +
            setOf("mixer.browse.turn", "mixer.shift.browse.turn", "mixer.browse.push")
        assertEquals(expected, mapped)
        assertNotNull(RemoteControls.commandFor("deckA.jog.turnSide", -3, 0) as? RemoteCommand.Seek)
        assertEquals(RemoteCommand.Seek(-240), RemoteControls.commandFor("deckA.jog.turnSide", -3, 0))
        assertNull("button release", RemoteControls.commandFor("deckA.play", 0, 127))
    }

    private fun httpGet(url: String) {
        val c = URL(url).openConnection() as HttpURLConnection
        try { c.responseCode } finally { c.disconnect() }
    }
}
