package com.alphaflix.app

import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Client for the Cloudflare Worker room relay. Membership credentials are bearer-only. */
class RoomRelay(private val baseUrl: String) {
    private val json = "application/json; charset=utf-8".toMediaType()
    private val http = ApiClient.httpClient()
    private val callLock = Any()
    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()
    @Volatile private var closed = false

    private fun endpoint(name: String, query: Map<String, String> = emptyMap()): HttpUrl {
        val base = baseUrl.trimEnd('/').toHttpUrlOrNull()
            ?: throw IOException("Invalid room relay URL")
        val builder = base.newBuilder().addPathSegments("room/$name")
        query.forEach { (key, value) -> builder.addQueryParameter(key, value) }
        return builder.build()
    }

    private fun requireClientId(clientId: String): String {
        if (!Regex("^[A-Za-z0-9_-]{43}$").matches(clientId)) throw IOException("Invalid room membership credential")
        return clientId
    }

    fun create(name: String): JSONObject = post("create", emptyMap(), JSONObject().put("name", name).toString())

    fun join(code: String, name: String): JSONObject = post(
        "join", emptyMap(), JSONObject().put("code", code).put("name", name).toString()
    )

    fun state(code: String, clientId: String): JSONObject = get("state", mapOf("code" to code), clientId)

    fun command(code: String, clientId: String, state: JSONObject): JSONObject = post(
        "command", mapOf("code" to code), JSONObject().put("type", "video").put("data", state).toString(), clientId
    )

    fun chat(code: String, clientId: String, name: String, text: String): JSONObject = post(
        "chat", mapOf("code" to code), JSONObject().put("name", name).put("text", text).toString(), clientId
    )

    fun poll(code: String, clientId: String, since: Long): JSONObject = get(
        "poll", mapOf("code" to code, "since" to since.toString()), clientId
    )

    /** Best-effort leave is queued independently so Activity shutdown cannot cancel it. */
    fun leaveAsync(code: String, clientId: String) {
        if (code.isBlank() || !Regex("^[A-Za-z0-9_-]{43}$").matches(clientId)) return
        val req = Request.Builder().url(endpoint("leave", mapOf("code" to code)))
            .header("Authorization", "Bearer $clientId")
            .post(ByteArray(0).toRequestBody(null)).build()
        http.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = Unit
            override fun onResponse(call: Call, response: Response) { response.close() }
        })
    }

    /** Cancels in-flight relay requests and rejects any new request for this Activity's relay. */
    fun cancelAll() {
        synchronized(callLock) {
            if (closed) return
            closed = true
            activeCalls.forEach { call -> call.cancel() }
        }
    }

    private fun execute(req: Request): JSONObject {
        val call = synchronized(callLock) {
            if (closed) throw IOException("Room relay is closed")
            http.newCall(req).also(activeCalls::add)
        }
        try {
            call.execute().use { response ->
                val text = response.body?.string().orEmpty()
                val data = try { JSONObject(text) } catch (_: Exception) {
                    JSONObject().put("error", text.ifBlank { "Invalid response from room relay" })
                }
                if (!response.isSuccessful && !data.has("status")) data.put("status", response.code)
                return data
            }
        } finally {
            activeCalls.remove(call)
        }
    }

    private fun get(endpoint: String, query: Map<String, String>, clientId: String): JSONObject {
        val req = Request.Builder().url(this.endpoint(endpoint, query))
            .header("Authorization", "Bearer ${requireClientId(clientId)}")
            .get().build()
        return execute(req)
    }

    private fun post(endpoint: String, query: Map<String, String>, body: String, clientId: String = ""): JSONObject {
        val builder = Request.Builder().url(this.endpoint(endpoint, query))
            .header("Content-Type", "application/json")
            .post(body.toRequestBody(json))
        if (clientId.isNotBlank()) builder.header("Authorization", "Bearer ${requireClientId(clientId)}")
        return execute(builder.build())
    }
}
