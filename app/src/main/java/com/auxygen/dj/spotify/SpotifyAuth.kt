package com.auxygen.dj.spotify

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** PKCE (RFC 7636): lets a phone app sign in to Spotify without a client secret. */
object Pkce {
    private val random = SecureRandom()

    /** 43..128 characters from the unreserved set. 64 random bytes → 86 characters. */
    fun verifier(): String = b64(ByteArray(64).also { random.nextBytes(it) })

    fun challenge(verifier: String): String = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    fun state(): String = b64(ByteArray(16).also { random.nextBytes(it) })

    private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
}

data class Tokens(val accessToken: String, val refreshToken: String?, val expiresAtMs: Long) {
    fun expired(nowMs: Long, marginMs: Long = 60_000) = nowMs + marginMs >= expiresAtMs
}

/** Spotify's authorization-code-with-PKCE flow against accounts.spotify.com. */
class SpotifyAuth(
    private val http: HttpTransport,
    private val accountsBase: String = ACCOUNTS,
    private val now: () -> Long = System::currentTimeMillis,
) {
    fun authorizeUrl(clientId: String, redirectUri: String, challenge: String, state: String, scopes: List<String> = SCOPES): String =
        "$accountsBase/authorize?" + form(
            "client_id" to clientId,
            "response_type" to "code",
            "redirect_uri" to redirectUri,
            "code_challenge_method" to "S256",
            "code_challenge" to challenge,
            "state" to state,
            "scope" to scopes.joinToString(" "),
        )

    fun exchange(clientId: String, code: String, redirectUri: String, verifier: String): Tokens = token(
        form(
            "grant_type" to "authorization_code",
            "code" to code,
            "redirect_uri" to redirectUri,
            "client_id" to clientId,
            "code_verifier" to verifier,
        ),
        previousRefresh = null,
    )

    /** Spotify may or may not hand out a new refresh token; keep the old one if it doesn't. */
    fun refresh(clientId: String, refreshToken: String): Tokens = token(
        form("grant_type" to "refresh_token", "refresh_token" to refreshToken, "client_id" to clientId),
        previousRefresh = refreshToken,
    )

    private fun token(body: String, previousRefresh: String?): Tokens {
        val r = http.execute(
            HttpRequest("POST", "$accountsBase/api/token", mapOf("Content-Type" to "application/x-www-form-urlencoded"), body),
        )
        val json = runCatching { JSONObject(r.body) }.getOrNull()
        if (r.code != 200 || json == null || !json.has("access_token")) {
            val msg = json?.optString("error_description")?.takeIf { it.isNotEmpty() }
                ?: json?.optString("error")?.takeIf { it.isNotEmpty() } ?: "HTTP ${r.code}"
            throw SpotifyException(r.code, "Spotify sign-in failed: $msg", json?.optString("error"))
        }
        return Tokens(
            accessToken = json.getString("access_token"),
            refreshToken = json.optString("refresh_token").takeIf { it.isNotEmpty() } ?: previousRefresh,
            expiresAtMs = now() + json.optLong("expires_in", 3600) * 1000,
        )
    }

    companion object {
        const val ACCOUNTS = "https://accounts.spotify.com"
        val SCOPES = listOf(
            "user-read-playback-state",
            "user-modify-playback-state",
            "user-read-currently-playing",
            "playlist-read-private",
            "playlist-read-collaborative",
            "user-read-private",
        )
    }
}
