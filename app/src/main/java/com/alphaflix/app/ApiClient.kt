package com.alphaflix.app

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

object ApiClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .build()

    private const val API = "https://wecima.bar/api.php"

    // Legacy server-compatibility headers only. These embedded constants are public,
    // are shared by every installation, and must never be treated as credentials,
    // a signature, or a trustworthy per-device identity.
    private val headers = mapOf(
        "User-Agent" to "okhttp/4.12.0",
        "X-App-Key" to "sv_x9k2m7p4q8n3r6t1w5y0z",
        "X-App-Sig" to "0de08ec6cd0526dcc699041ed8e6dfb3",
        "X-App-Chk" to "cebe2159",
        "X-Device-ID" to "3b29c9ef4e872d8a",
        "X-Device-Name" to "Samsung SM-S901B"
    )

    fun get(params: Map<String, String>): JSONObject {
        val qb = StringBuilder(API).append('?')
        params.entries.forEachIndexed { i, (k, v) ->
            if (i > 0) qb.append('&')
            qb.append(java.net.URLEncoder.encode(k, "UTF-8")).append('=')
                .append(java.net.URLEncoder.encode(v, "UTF-8"))
        }
        val b = Request.Builder().url(qb.toString())
        headers.forEach { (k, v) -> b.header(k, v) }
        client.newCall(b.build()).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("API request failed (HTTP ${resp.code})")
            val trimmed = body.trim()
            if (trimmed.isEmpty()) throw IOException("API returned an empty response")
            return try {
                if (trimmed.startsWith("[")) JSONObject().put("_array", JSONArray(trimmed))
                else JSONObject(trimmed)
            } catch (e: JSONException) {
                throw IOException("API returned invalid JSON", e)
            }
        }
    }

    fun streamUrl(realid: String): Pair<String, String> {
        val st = get(mapOf("action" to "stream", "realid" to realid))
        return st.optString("url") to st.optString("user_agent", headers["User-Agent"]!!)
    }

    fun httpClient() = client
}
