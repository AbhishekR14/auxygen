package com.auxygen.dj.spotify

import android.content.Context

/** Client id and tokens in app-private SharedPreferences (the app has backups turned off). */
class PrefsSpotifyStore(context: Context) : SpotifyStore {
    private val p = context.getSharedPreferences("spotify", Context.MODE_PRIVATE)

    override var clientId: String
        get() = p.getString("clientId", "") ?: ""
        set(v) { p.edit().putString("clientId", v).apply() }

    override var tokens: Tokens?
        get() {
            val access = p.getString("access", null) ?: return null
            return Tokens(access, p.getString("refresh", null), p.getLong("expiresAt", 0))
        }
        set(t) {
            p.edit().apply {
                if (t == null) remove("access").remove("refresh").remove("expiresAt")
                else putString("access", t.accessToken).putString("refresh", t.refreshToken).putLong("expiresAt", t.expiresAtMs)
            }.apply()
        }
}
