package com.alphaflix.app

import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessaging
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object CloudSyncClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
    private val registrationExecutor = Executors.newSingleThreadScheduledExecutor()
    private val pendingTokens = ConcurrentHashMap.newKeySet<String>()
    private val attemptCounts = ConcurrentHashMap<String, Int>()
    private val retryDelaysMs = longArrayOf(2_000L, 10_000L, 30_000L, 60_000L)

    fun registerPushToken(token: String, accessToken: String) {
        require(token.isNotBlank()) { "FCM token is missing" }
        require(accessToken.isNotBlank()) { "Session is unavailable" }
        val baseUrl = BuildConfig.CLOUDFLARE_API_URL.trimEnd('/')
        check(baseUrl.startsWith("https://") && !baseUrl.contains("YOUR_WORKER")) {
            "أكمل رابط Cloudflare Worker"
        }
        val body = JSONObject().put("token", token).put("platform", "android")
        val req = Request.Builder().url("$baseUrl/v1/device/register")
            .header("Authorization", "Bearer $accessToken")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(req).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Push token registration failed (HTTP ${response.code})")
        }
    }

    /**
     * The worker upserts on the FCM token, so retries are safe. The FCM token remains
     * in memory only; access tokens and any additional secrets are never persisted here.
     */
    fun registerPushTokenWhenReady(context: Context, fcmToken: String) {
        if (fcmToken.isBlank() || !pendingTokens.add(fcmToken)) return
        val appContext = context.applicationContext
        attemptCounts[fcmToken] = 0
        scheduleRegistration(appContext, fcmToken, 0L)
    }

    private fun scheduleRegistration(context: Context, fcmToken: String, delayMs: Long) {
        registrationExecutor.schedule({
            if (!pendingTokens.contains(fcmToken)) return@schedule
            if (!Session.isLoggedIn(context)) {
                pendingTokens.remove(fcmToken)
                attemptCounts.remove(fcmToken)
                return@schedule
            }
            try {
                val accessToken = SupabaseClient.ensureSession(context)
                registerPushToken(fcmToken, accessToken)
                pendingTokens.remove(fcmToken)
                attemptCounts.remove(fcmToken)
            } catch (_: Exception) {
                val attempt = (attemptCounts[fcmToken] ?: 0) + 1
                attemptCounts[fcmToken] = attempt
                if (attempt == 1 || attempt % 10 == 0) {
                    // Avoid exception details: request/auth errors may contain sensitive values.
                    Log.w("AlphaFlixFCM", "Token registration deferred; retry scheduled")
                }
                val retryIndex = (attempt - 1).coerceAtMost(retryDelaysMs.lastIndex)
                val nextDelay = if (attempt <= retryDelaysMs.size) retryDelaysMs[retryIndex] else 5 * 60_000L
                scheduleRegistration(context, fcmToken, nextDelay)
            }
        }, delayMs, TimeUnit.MILLISECONDS)
    }

    /** Re-fetch the FCM-managed token at login/app startup to recover missed callbacks. */
    fun syncCurrentPushToken(context: Context) {
        if (FirebaseApp.getApps(context).isEmpty()) return
        val appContext = context.applicationContext
        try {
            FirebaseMessaging.getInstance().token
                .addOnSuccessListener { token -> registerPushTokenWhenReady(appContext, token) }
                .addOnFailureListener {
                    Log.w("AlphaFlixFCM", "Unable to obtain the current push token")
                }
        } catch (_: IllegalStateException) {
            // Firebase is not configured in this build; push registration is optional.
        }
    }
}
