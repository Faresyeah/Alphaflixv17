package com.alphaflix.app

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

object SupabaseClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
    private val json = "application/json; charset=utf-8".toMediaType()

    private fun configured() = BuildConfig.SUPABASE_URL.startsWith("https://") &&
        !BuildConfig.SUPABASE_URL.contains("YOUR_PROJECT") &&
        BuildConfig.SUPABASE_ANON_KEY.isNotBlank() &&
        BuildConfig.SUPABASE_ANON_KEY != "YOUR_SUPABASE_ANON_KEY"

    private fun request(path: String, body: JSONObject, token: String? = null): JSONObject {
        check(configured()) { "أكمل إعداد Supabase في gradle.properties أولاً" }
        val b = Request.Builder().url(BuildConfig.SUPABASE_URL.trimEnd('/') + path)
            .header("apikey", BuildConfig.SUPABASE_ANON_KEY)
            .header("Content-Type", "application/json")
            .post(body.toString().toRequestBody(json))
        if (!token.isNullOrBlank()) b.header("Authorization", "Bearer $token")
        http.newCall(b.build()).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException("Supabase request failed (HTTP ${response.code})")
            if (raw.isBlank()) return JSONObject()
            return try {
                JSONObject(raw)
            } catch (e: org.json.JSONException) {
                throw IOException("Supabase returned an invalid response", e)
            }
        }
    }

    fun signIn(ctx: Context, email: String, password: String) {
        val out = request("/auth/v1/token?grant_type=password", JSONObject().put("email", email).put("password", password))
        Session.saveAuth(ctx, email, out.getString("access_token"), out.optString("refresh_token"))
    }

    fun signUp(email: String, password: String): JSONObject =
        request("/auth/v1/signup", JSONObject().put("email", email).put("password", password))

    /** Refreshes a Supabase session before expiry; caller must run off the main thread. */
    @Synchronized
    fun refreshSession(ctx: Context, force: Boolean = false): Boolean {
        val refresh = Session.refreshToken(ctx)
        if (refresh.isBlank()) return false
        val expiry = Session.accessTokenExpiryMs(ctx)
        if (!force && expiry > System.currentTimeMillis() + 120_000L) return true
        val out = request("/auth/v1/token?grant_type=refresh_token", JSONObject().put("refresh_token", refresh))
        val access = out.optString("access_token")
        if (access.isBlank()) return false
        // Supabase may rotate refresh tokens; keep the existing value if it omits a new one.
        Session.saveRefreshed(ctx, access, out.optString("refresh_token", refresh))
        return true
    }

    @Synchronized
    fun ensureSession(ctx: Context): String {
        val access = Session.accessToken(ctx)
        check(access.isNotBlank()) { "انتهت الجلسة؛ سجّل الدخول مجدداً" }
        if (Session.accessTokenExpiryMs(ctx) <= System.currentTimeMillis() + 120_000L) {
            check(refreshSession(ctx, true)) { "تعذر تجديد الجلسة؛ سجّل الدخول مجدداً" }
        }
        return Session.accessToken(ctx)
    }

    /** Revoke the remote session when reachable, but always clear locally stored credentials. */
    fun signOut(ctx: Context): Boolean {
        val token = Session.accessToken(ctx)
        val revoked = try {
            if (token.isBlank()) false else { request("/auth/v1/logout", JSONObject(), token); true }
        } catch (_: Exception) {
            false
        } finally {
            Session.clear(ctx)
        }
        return revoked
    }
}
