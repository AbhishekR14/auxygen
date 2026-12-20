package com.auxygen.dj.spotify

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URL
import kotlin.concurrent.thread

/** PKCE, sign-in, the Web API client, the HTTP transport and the sign-in redirect listener. */
class SpotifyClientTest {

    // ---------------------------------------------------------------- PKCE

    @Test fun pkceChallengeMatchesRfc7636Example() {
        // RFC 7636, appendix B
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", Pkce.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }

    @Test fun pkceVerifierIsLongRandomAndUrlSafe() {
        val a = Pkce.verifier()
        val b = Pkce.verifier()
        assertNotEquals(a, b)
        assertTrue(a.length in 43..128)
        assertTrue(a.all { it.isLetterOrDigit() || it == '-' || it == '_' })
    }

    // ---------------------------------------------------------------- sign-in

    @Test fun authorizeUrlCarriesEveryPkceParameter() {
        val url = SpotifyAuth(FakeSpotify(), FakeSpotify.ACCOUNTS).authorizeUrl("cid", "http://127.0.0.1:8898/callback", "chal", "st8")
        assertTrue(url.startsWith("${FakeSpotify.ACCOUNTS}/authorize?"))
        val q = queryParams(url)
        assertEquals("cid", q["client_id"])
        assertEquals("code", q["response_type"])
        assertEquals("http://127.0.0.1:8898/callback", q["redirect_uri"])
        assertEquals("S256", q["code_challenge_method"])
        assertEquals("chal", q["code_challenge"])
        assertEquals("st8", q["state"])
        assertTrue(q.getValue("scope").split(' ').containsAll(listOf("user-modify-playback-state", "user-read-playback-state", "playlist-read-private")))
        assertFalse("spaces must be %20, not +", url.contains("+"))
    }

    @Test fun exchangeAndRefreshKeepTheRefreshToken() {
        val fake = FakeSpotify()
        var clock = 1_000L
        val auth = SpotifyAuth(fake, FakeSpotify.ACCOUNTS) { clock }
        val t = auth.exchange("cid", fake.issuedCode, "http://127.0.0.1:1/callback", "verifier-x")
        assertEquals("access-1", t.accessToken)
        assertEquals("refresh-1", t.refreshToken)
        assertEquals(1_000L + 3_600_000L, t.expiresAtMs)
        assertEquals("verifier-x", fake.lastVerifier)
        assertTrue(fake.log.single().contains("grant_type=authorization_code"))
        assertTrue(fake.log.single().contains("code_verifier=verifier-x"))
        clock = 5_000L
        val r = auth.refresh("cid", t.refreshToken!!)
        assertEquals("access-2", r.accessToken)
        assertEquals("refresh-1", r.refreshToken)  // Spotify sent none: the old one stays
        assertTrue(t.expired(1_000L + 3_600_000L - 30_000))  // within the 60 s margin
    }

    @Test fun badCodeGivesAReadableError() {
        try {
            SpotifyAuth(FakeSpotify(), FakeSpotify.ACCOUNTS).exchange("cid", "wrong", "http://127.0.0.1:1/callback", "v")
            fail()
        } catch (e: SpotifyException) {
            assertEquals(400, e.status)
            assertEquals("Spotify sign-in failed: Invalid authorization code", e.message)
        }
    }

    // ---------------------------------------------------------------- Web API

    private class Tokens(val fake: FakeSpotify) : AccessTokens {
        var token = fake.accessToken
        var refreshed = 0
        override fun current() = token
        override fun refreshNow(): String { refreshed++; token = fake.accessToken; return token }
    }

    @Test fun apiReadsPlayerDevicesPlaylistsAndUser() {
        val fake = FakeSpotify()
        val api = SpotifyApi(fake, Tokens(fake), FakeSpotify.API)
        assertNull("204 = nothing playing", api.player())
        assertEquals(SpotifyUser("dj", "DJ Test", "premium"), api.me())
        fake.product = null
        assertNull("product may be missing in 2026 tiers", api.me().product)

        val devices = api.devices()
        assertEquals(listOf("Pixel 9", "Studio laptop"), devices.map { it.name })
        assertEquals("Smartphone", devices[0].type)

        val lists = api.playlists()
        assertEquals(4, lists.size)
        assertEquals("spotify:playlist:p2", lists[2].uri)
        assertEquals(listOf(2, 2, 3, 1), lists.map { it.trackCount })  // "items" and "tracks" forms both read

        api.play(deviceId = "phone-1", contextUri = "spotify:playlist:p1")
        val p = api.player()!!
        assertTrue(p.isPlaying)
        assertEquals("Pressure", p.item!!.name)
        assertEquals("Volt", p.item.artists)
        assertEquals("Peak time", p.item.album)
        assertEquals("spotify:playlist:p1", p.contextUri)
        assertEquals("Pixel 9", p.device!!.name)
        assertTrue(p.device.isActive)
    }

    @Test fun apiSendsTheRightRequests() {
        val fake = FakeSpotify()
        val api = SpotifyApi(fake, Tokens(fake), FakeSpotify.API)
        api.play(deviceId = "phone-1")
        api.pause()
        api.next()
        api.previous()
        api.seek(61_000)
        api.volume(150)
        api.shuffle(true)
        api.repeat("context")
        api.transfer("laptop-1", play = true)
        assertEquals(
            listOf(
                "PUT /me/player/play?device_id=phone-1", "PUT /me/player/pause", "POST /me/player/next", "POST /me/player/previous",
                "PUT /me/player/seek?position_ms=61000", "PUT /me/player/volume?volume_percent=100",
                "PUT /me/player/shuffle?state=true", "PUT /me/player/repeat?state=context", "PUT /me/player",
            ),
            fake.apiCalls(),
        )
        val transfer = org.json.JSONObject(fake.log.last().substringAfter("body="))
        assertEquals("laptop-1", transfer.getJSONArray("device_ids").getString(0))
        assertTrue(transfer.getBoolean("play"))
        assertEquals("laptop-1", fake.active)
    }

    @Test fun expiredTokenIsRefreshedOnceAndRetried() {
        val fake = FakeSpotify()
        val tokens = Tokens(fake)
        val api = SpotifyApi(fake, tokens, FakeSpotify.API)
        fake.accessToken = "access-new"  // the old token no longer works
        assertEquals("DJ Test", api.me().name)
        assertEquals(1, tokens.refreshed)
        assertEquals(2, fake.apiCalls().size)  // first try 401, then the retry
    }

    @Test fun errorsCarrySpotifysReason() {
        val fake = FakeSpotify()
        val api = SpotifyApi(fake, Tokens(fake), FakeSpotify.API)
        assertThrows("NO_ACTIVE_DEVICE", 404) { api.pause() }
        fake.premium = false
        assertThrows("PREMIUM_REQUIRED", 403) { api.play(deviceId = "phone-1") }
        fake.rateLimitNext = 1
        try { api.me(); fail() } catch (e: SpotifyException) { assertEquals(429, e.status); assertEquals(7, e.retryAfterSec) }
    }

    private fun assertThrows(reason: String, status: Int, f: () -> Unit) {
        try { f(); fail("expected $reason") } catch (e: SpotifyException) {
            assertEquals(reason, e.reason)
            assertEquals(status, e.status)
        }
    }

    // ---------------------------------------------------------------- real HTTP

    @Test fun urlConnectionTransportSendsBodiesAndReadsErrors() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val seen = mutableListOf<String>()
        server.createContext("/") { ex ->
            val body = ex.requestBody.readBytes().decodeToString()
            seen += "${ex.requestMethod} ${ex.requestURI} len=${ex.requestHeaders.getFirst("Content-Length")} auth=${ex.requestHeaders.getFirst("Authorization")} body=$body"
            val (code, out) = if (ex.requestURI.path == "/err") 403 to """{"error":{"status":403,"message":"nope","reason":"PREMIUM_REQUIRED"}}""" else 200 to """{"ok":true}"""
            ex.responseHeaders.add("Retry-After", "3")
            val bytes = out.toByteArray()
            ex.sendResponseHeaders(code, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val t = UrlConnectionTransport()
            val put = t.execute(HttpRequest("PUT", "$base/me/player/pause", mapOf("Authorization" to "Bearer x"), null))
            assertEquals(200, put.code)
            assertEquals("""{"ok":true}""", put.body)
            assertEquals("3", put.header("retry-after"))
            val err = t.execute(HttpRequest("GET", "$base/err"))
            assertEquals(403, err.code)
            assertTrue(err.body.contains("PREMIUM_REQUIRED"))
            t.execute(HttpRequest("POST", "$base/api/token", body = "a=1&b=2"))
            assertEquals("PUT /me/player/pause len=0 auth=Bearer x body=", seen[0])  // Content-Length: 0, never missing
            assertTrue(seen[2], seen[2].endsWith("len=7 auth=null body=a=1&b=2"))
        } finally {
            server.stop(0)
        }
    }

    @Test fun loopbackReceiverCatchesTheRedirect() {
        LoopbackReceiver(0).use { r ->
            assertTrue(r.redirectUri.matches(Regex("http://127\\.0\\.0\\.1:\\d+/callback")))
            var page = ""
            val browser = thread {
                assertEquals(404, get("http://127.0.0.1:${r.port}/favicon.ico").first)  // browsers ask for this too
                page = get("${r.redirectUri}?code=abc%2F123&state=s1").second
            }
            val res = r.await(10_000)!!
            browser.join()
            assertEquals("abc/123", res.code)
            assertEquals("s1", res.state)
            assertNull(res.error)
            assertTrue(page.contains("Spotify is connected"))
            assertTrue(page.contains("Back to Auxygen"))
        }
    }

    @Test fun loopbackReceiverReportsDeniedAndFallsBackWhenThePortIsTaken() {
        ServerSocket(0).use { busy ->
            LoopbackReceiver(busy.localPort).use { r ->
                assertNotEquals(busy.localPort, r.port)  // another port: allowed for PKCE loopback redirects
                thread { get("${r.redirectUri}?error=access_denied&state=s2") }
                val res = r.await(10_000)!!
                assertEquals("access_denied", res.error)
                assertNull(res.code)
            }
        }
        LoopbackReceiver(0).use { assertNull("times out", it.await(200)) }
    }

    private fun get(url: String): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        return try {
            val code = c.responseCode
            code to ((if (code >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.readText() ?: "")
        } finally { c.disconnect() }
    }
}
