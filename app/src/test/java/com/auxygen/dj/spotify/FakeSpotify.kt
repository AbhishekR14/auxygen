package com.auxygen.dj.spotify

import org.json.JSONArray
import org.json.JSONObject

/**
 * An in-memory Spotify (accounts + Web API) that behaves like the real one for the calls remote
 * mode makes: PKCE token exchange and refresh, Bearer checks, player state, devices, playlists,
 * Premium and no-active-device errors, and rate limiting. Every request is kept in [log].
 */
class FakeSpotify : HttpTransport {
    data class Dev(val id: String, val name: String, val type: String)
    data class Track(val name: String, val artist: String, val durationMs: Long)
    data class List_(val id: String, val name: String, val tracks: List<Track>)

    val log = mutableListOf<String>()
    var premium = true
    var product: String? = "premium"
    var rateLimitNext = 0
    var accessToken = "access-1"
    var refreshes = 0
    var issuedCode = "auth-code-42"
    var lastVerifier: String? = null
    var lastRedirect: String? = null

    val devices = listOf(Dev("phone-1", "Pixel 9", "Smartphone"), Dev("laptop-1", "Studio laptop", "Computer"))
    val playlists = listOf(
        List_("p0", "Warm-up", listOf(Track("Sunrise", "Aria", 200_000), Track("Glow", "Kemi", 180_000))),
        List_("p1", "Peak time", listOf(Track("Pressure", "Volt", 240_000), Track("Rush", "Volt", 220_000))),
        List_("p2", "House classics", listOf(Track("Move Your Body", "Marshall", 300_000), Track("Promised", "Fingers", 260_000), Track("Strings", "Joe", 250_000))),
        List_("p3", "Afterhours", listOf(Track("Late", "Nox", 320_000))),
    )

    // player
    var active: String? = null
    var playing = false
    var context: List_? = null
    var trackIndex = 0
    var progressMs = 0L
    var shuffle = false
    var repeat = "off"
    var volume = 60

    val current: Track? get() = context?.tracks?.getOrNull(trackIndex)

    /** Requests to the Web API (not the token endpoint), "METHOD /path?query". */
    fun apiCalls(): List<String> = log.filter { !it.contains("/api/token") }.map { it.substringBefore(" body=") }

    override fun execute(req: HttpRequest): HttpResponse {
        val path = req.url.substringAfter("://").substringAfter('/').let { "/" + it }.substringBefore('?')
        val q = queryParams(req.url)
        log += "${req.method} ${req.url.substringAfter("/v1").substringAfter("fake")} body=${req.body ?: ""}"

        if (path == "/api/token") return token(req)

        if (req.headers["Authorization"] != "Bearer $accessToken") return err(401, "The access token expired")
        if (rateLimitNext > 0) { rateLimitNext--; return HttpResponse(429, "", mapOf("Retry-After" to "7")) }
        val api = path.removePrefix("/v1")
        val needsPremium = api.startsWith("/me/player") && req.method != "GET"
        if (needsPremium && !premium) return err(403, "Player command failed: Premium required", "PREMIUM_REQUIRED")

        return when ("${req.method} $api") {
            "GET /me" -> ok(JSONObject().put("id", "dj").put("display_name", "DJ Test").apply { product?.let { put("product", it) } })
            "GET /me/player" -> if (active == null) HttpResponse(204) else ok(playerJson())
            "GET /me/player/devices" -> ok(JSONObject().put("devices", JSONArray(devices.map(::deviceJson))))
            "GET /me/playlists" -> {
                val offset = q["offset"]?.toInt() ?: 0
                val page = playlists.drop(offset).take(q["limit"]?.toInt() ?: 20)
                ok(JSONObject().put("items", JSONArray(page.mapIndexed { i, p ->
                    JSONObject().put("id", p.id).put("uri", "spotify:playlist:${p.id}").put("name", p.name)
                        .put("owner", JSONObject().put("id", "dj").put("display_name", "DJ Test"))
                        // Old and new (2026) shape of the track count, both seen in the wild.
                        .put(if ((offset + i) % 2 == 0) "items" else "tracks", JSONObject().put("total", p.tracks.size))
                })).put("next", JSONObject.NULL))
            }
            "PUT /me/player/play" -> {
                q["device_id"]?.let { active = it }
                if (active == null) return err(404, "Player command failed: No active device found", "NO_ACTIVE_DEVICE")
                val body = req.body.orEmpty()
                if (body.isNotEmpty()) {
                    val uri = JSONObject(body).optString("context_uri")
                    context = playlists.first { "spotify:playlist:${it.id}" == uri }
                    trackIndex = 0
                    progressMs = 0
                }
                if (context == null) context = playlists[0]
                playing = true
                noContent()
            }
            "PUT /me/player/pause" -> active(204) { playing = false }
            "POST /me/player/next" -> active(204) { trackIndex = (trackIndex + 1) % (context?.tracks?.size ?: 1); progressMs = 0 }
            "POST /me/player/previous" -> active(204) { trackIndex = (trackIndex - 1).coerceAtLeast(0); progressMs = 0 }
            "PUT /me/player/seek" -> active(204) { progressMs = q.getValue("position_ms").toLong() }
            "PUT /me/player/volume" -> active(204) { volume = q.getValue("volume_percent").toInt() }
            "PUT /me/player/shuffle" -> active(204) { shuffle = q.getValue("state").toBoolean() }
            "PUT /me/player/repeat" -> active(204) { repeat = q.getValue("state") }
            "PUT /me/player" -> {
                active = JSONObject(req.body!!).getJSONArray("device_ids").getString(0)
                if (JSONObject(req.body).optBoolean("play")) { playing = true; if (context == null) context = playlists[0] }
                noContent()
            }
            else -> err(404, "Service not found")
        }
    }

    private fun token(req: HttpRequest): HttpResponse {
        val f = queryParams("?" + req.body)
        return when (f["grant_type"]) {
            "authorization_code" -> {
                if (f["code"] != issuedCode || f["client_id"].isNullOrEmpty()) {
                    return HttpResponse(400, JSONObject().put("error", "invalid_grant").put("error_description", "Invalid authorization code").toString())
                }
                lastVerifier = f["code_verifier"]
                lastRedirect = f["redirect_uri"]
                ok(JSONObject().put("access_token", accessToken).put("refresh_token", "refresh-1").put("expires_in", 3600))
            }
            "refresh_token" -> {
                if (f["refresh_token"] != "refresh-1") return HttpResponse(400, JSONObject().put("error", "invalid_grant").toString())
                refreshes++
                accessToken = "access-${refreshes + 1}"
                // Like Spotify often does: no new refresh token, keep using the old one.
                ok(JSONObject().put("access_token", accessToken).put("expires_in", 3600))
            }
            else -> HttpResponse(400, "{}")
        }
    }

    private fun active(code: Int, f: () -> Unit): HttpResponse {
        if (active == null) return err(404, "Player command failed: No active device found", "NO_ACTIVE_DEVICE")
        f()
        return HttpResponse(code)
    }

    private fun deviceJson(d: Dev) = JSONObject().put("id", d.id).put("name", d.name).put("type", d.type)
        .put("is_active", d.id == active).put("volume_percent", if (d.id == active) volume else 50).put("supports_volume", true)

    private fun playerJson(): JSONObject {
        val t = current
        return JSONObject()
            .put("device", deviceJson(devices.first { it.id == active }))
            .put("is_playing", playing)
            .put("progress_ms", progressMs)
            .put("shuffle_state", shuffle)
            .put("repeat_state", repeat)
            .put("context", context?.let { JSONObject().put("uri", "spotify:playlist:${it.id}") } ?: JSONObject.NULL)
            .put("item", t?.let {
                JSONObject().put("uri", "spotify:track:${it.name.lowercase()}").put("name", it.name).put("duration_ms", it.durationMs)
                    .put("artists", JSONArray().put(JSONObject().put("name", it.artist)))
                    .put("album", JSONObject().put("name", context!!.name))
            } ?: JSONObject.NULL)
    }

    private fun ok(o: JSONObject) = HttpResponse(200, o.toString())
    private fun noContent() = HttpResponse(204)
    private fun err(code: Int, msg: String, reason: String? = null) =
        HttpResponse(code, JSONObject().put("error", JSONObject().put("status", code).put("message", msg).apply { reason?.let { put("reason", it) } }).toString())

    companion object {
        const val ACCOUNTS = "https://accounts.fake"
        const val API = "https://api.fake/v1"
    }
}
