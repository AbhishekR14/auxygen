package com.auxygen.dj.spotify

import org.json.JSONArray
import org.json.JSONObject

data class SpotifyUser(val id: String, val name: String, val product: String?)

data class SpotifyDevice(
    val id: String?,
    val name: String,
    val type: String,
    val isActive: Boolean,
    val volumePercent: Int?,
    val supportsVolume: Boolean,
)

data class NowPlaying(
    val uri: String,
    val name: String,
    val artists: String,
    val album: String,
    val durationMs: Long,
)

data class Playback(
    val isPlaying: Boolean,
    val progressMs: Long,
    val item: NowPlaying?,
    val device: SpotifyDevice?,
    val shuffle: Boolean,
    /** off, context or track */
    val repeat: String,
    val contextUri: String?,
)

data class SpotifyPlaylist(val id: String, val uri: String, val name: String, val owner: String, val trackCount: Int?)

/** Source of a valid access token. [refreshNow] is called once after a 401. */
interface AccessTokens {
    fun current(): String
    fun refreshNow(): String
}

/**
 * The few Web API calls remote mode needs. Blocking; call off the main thread.
 * Playback control needs Spotify Premium (the API answers 403 PREMIUM_REQUIRED otherwise).
 */
class SpotifyApi(
    private val http: HttpTransport,
    private val tokens: AccessTokens,
    private val base: String = API,
) {
    fun me(): SpotifyUser {
        val o = JSONObject(call("GET", "/me").body)
        return SpotifyUser(
            id = o.optString("id"),
            name = o.optString("display_name").takeIf { it.isNotEmpty() && it != "null" } ?: o.optString("id"),
            // Removed from some app tiers in 2026: unknown rather than "free" when it is missing.
            product = o.optString("product").takeIf { it.isNotEmpty() },
        )
    }

    /** null when nothing is playing anywhere (204). */
    fun player(): Playback? {
        val r = call("GET", "/me/player")
        if (r.code == 204 || r.body.isBlank()) return null
        return parsePlayback(JSONObject(r.body))
    }

    fun devices(): List<SpotifyDevice> =
        JSONObject(call("GET", "/me/player/devices").body).optJSONArray("devices").objects().map(::parseDevice)

    /** The user's playlists, up to [max]. */
    fun playlists(max: Int = 200): List<SpotifyPlaylist> {
        val out = ArrayList<SpotifyPlaylist>()
        var offset = 0
        while (out.size < max) {
            val page = JSONObject(call("GET", "/me/playlists", "limit=50&offset=$offset").body)
            val items = page.optJSONArray("items").objects()
            items.forEach { p ->
                // The track count moved from "tracks" to "items" in the 2026 Web API changes; read either.
                val count = (p.optJSONObject("items") ?: p.optJSONObject("tracks"))?.optInt("total", -1)?.takeIf { it >= 0 }
                out += SpotifyPlaylist(
                    id = p.optString("id"),
                    uri = p.optString("uri"),
                    name = p.optString("name"),
                    owner = p.optJSONObject("owner")?.let { it.optString("display_name").ifEmpty { it.optString("id") } } ?: "",
                    trackCount = count,
                )
            }
            if (items.size < 50 || page.isNull("next")) break
            offset += 50
        }
        return out.take(max)
    }

    /** Resume, or start [contextUri] (a playlist) when given. */
    fun play(deviceId: String? = null, contextUri: String? = null) {
        val body = contextUri?.let { JSONObject().put("context_uri", it).toString() } ?: ""
        call("PUT", "/me/player/play", device(deviceId), body)
    }

    fun pause(deviceId: String? = null) { call("PUT", "/me/player/pause", device(deviceId)) }
    fun next() { call("POST", "/me/player/next") }
    fun previous() { call("POST", "/me/player/previous") }
    fun seek(positionMs: Long) { call("PUT", "/me/player/seek", "position_ms=$positionMs") }
    fun volume(percent: Int) { call("PUT", "/me/player/volume", "volume_percent=${percent.coerceIn(0, 100)}") }
    fun shuffle(on: Boolean) { call("PUT", "/me/player/shuffle", "state=$on") }
    fun repeat(mode: String) { call("PUT", "/me/player/repeat", "state=$mode") }

    fun transfer(deviceId: String, play: Boolean) {
        call("PUT", "/me/player", null, JSONObject().put("device_ids", JSONArray().put(deviceId)).put("play", play).toString())
    }

    private fun device(id: String?) = id?.let { "device_id=${enc(it)}" }

    private fun call(method: String, path: String, query: String? = null, body: String? = null): HttpResponse {
        val url = base + path + (query?.let { "?$it" } ?: "")
        fun send(token: String): HttpResponse {
            val headers = buildMap {
                put("Authorization", "Bearer $token")
                if (body != null && body.isNotEmpty()) put("Content-Type", "application/json")
            }
            return http.execute(HttpRequest(method, url, headers, if (method == "PUT" || method == "POST") body ?: "" else null))
        }
        var r = send(tokens.current())
        if (r.code == 401) r = send(tokens.refreshNow())
        if (r.code >= 400) throw error(r)
        return r
    }

    private fun error(r: HttpResponse): SpotifyException {
        val e = runCatching { JSONObject(r.body).optJSONObject("error") }.getOrNull()
        val reason = e?.optString("reason")?.takeIf { it.isNotEmpty() }
        val msg = e?.optString("message")?.takeIf { it.isNotEmpty() } ?: "HTTP ${r.code}"
        return SpotifyException(r.code, msg, reason, r.header("Retry-After")?.trim()?.toIntOrNull())
    }

    companion object {
        const val API = "https://api.spotify.com/v1"

        fun parseDevice(o: JSONObject) = SpotifyDevice(
            id = o.optString("id").takeIf { it.isNotEmpty() && !o.isNull("id") },
            name = o.optString("name"),
            type = o.optString("type"),
            isActive = o.optBoolean("is_active"),
            volumePercent = if (o.isNull("volume_percent") || !o.has("volume_percent")) null else o.optInt("volume_percent"),
            supportsVolume = o.optBoolean("supports_volume", true),
        )

        fun parsePlayback(o: JSONObject): Playback {
            val item = o.optJSONObject("item")?.let { i ->
                val artists = i.optJSONArray("artists").objects().joinToString(", ") { it.optString("name") }
                NowPlaying(
                    uri = i.optString("uri"),
                    name = i.optString("name"),
                    // Podcast episodes have a show instead of artists.
                    artists = artists.ifEmpty { i.optJSONObject("show")?.optString("name") ?: "" },
                    album = i.optJSONObject("album")?.optString("name") ?: "",
                    durationMs = i.optLong("duration_ms"),
                )
            }
            return Playback(
                isPlaying = o.optBoolean("is_playing"),
                progressMs = o.optLong("progress_ms"),
                item = item,
                device = o.optJSONObject("device")?.let(::parseDevice),
                shuffle = o.optBoolean("shuffle_state"),
                repeat = o.optString("repeat_state", "off").ifEmpty { "off" },
                contextUri = o.optJSONObject("context")?.optString("uri")?.takeIf { it.isNotEmpty() },
            )
        }

        private fun JSONArray?.objects(): List<JSONObject> =
            if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
    }
}
