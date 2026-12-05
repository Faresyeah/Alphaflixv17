package com.alphaflix.app

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

object Session {
    private const val PREF = "alphaflix_secure_session"
    private fun prefs(ctx: Context) = EncryptedSharedPreferences.create(
        ctx, PREF,
        MasterKey.Builder(ctx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )
    fun username(ctx: Context): String = runCatching { prefs(ctx).getString("user", "") ?: "" }.getOrDefault("")
    fun setUsername(ctx: Context, name: String) { prefs(ctx).edit().putString("user", name).apply() }
    fun accessToken(ctx: Context): String = runCatching { prefs(ctx).getString("access_token", "") ?: "" }.getOrDefault("")
    fun refreshToken(ctx: Context): String = runCatching { prefs(ctx).getString("refresh_token", "") ?: "" }.getOrDefault("")
    fun saveAuth(ctx: Context, email: String, access: String, refresh: String) {
        require(access.isNotBlank()) { "انتهت الجلسة؛ سجّل الدخول مجدداً" }
        prefs(ctx).edit().putString("user", email).putString("access_token", access)
            .putString("refresh_token", refresh).apply()
    }
    fun clear(ctx: Context) { prefs(ctx).edit().clear().apply() }
    fun isLoggedIn(ctx: Context) = accessToken(ctx).isNotBlank()
    fun saveRefreshed(ctx: Context, access: String, refresh: String) {
        require(access.isNotBlank()) { "انتهت الجلسة؛ سجّل الدخول مجدداً" }
        prefs(ctx).edit().putString("access_token", access)
            .putString("refresh_token", refresh.ifBlank { refreshToken(ctx) }).apply()
    }
    /** The unverified JWT exp claim is used only to decide when to request server refresh. */
    fun accessTokenExpiryMs(ctx: Context): Long = runCatching {
        val token = accessToken(ctx).split(".")[1]
        val payload = String(android.util.Base64.decode(token, android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING), Charsets.UTF_8)
        org.json.JSONObject(payload).optLong("exp", 0L) * 1000L
    }.getOrDefault(0L)
}
