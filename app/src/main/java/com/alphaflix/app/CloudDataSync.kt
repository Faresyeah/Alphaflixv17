package com.alphaflix.app

import android.content.Context
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.concurrent.TimeUnit

/** Supabase REST persistence for authenticated, owner-scoped profile data. */
object CloudDataSync {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val media = "application/json; charset=utf-8".toMediaType()

    private fun requireToken(token: String) {
        check(token.isNotBlank()) { "سجّل الدخول للمزامنة" }
    }

    private fun baseUrl(): String {
        val url = BuildConfig.SUPABASE_URL.trimEnd('/')
        check(url.startsWith("https://") && !url.contains("YOUR_PROJECT") &&
            BuildConfig.SUPABASE_ANON_KEY.isNotBlank() && BuildConfig.SUPABASE_ANON_KEY != "YOUR_SUPABASE_ANON_KEY") {
            "أكمل إعداد Supabase في gradle.properties أولاً"
        }
        return url
    }

    private fun queryValue(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")

    private fun request(path: String, method: String, token: String, body: String? = null, prefer: String? = null): String {
        requireToken(token)
        val builder = Request.Builder().url("${baseUrl()}/rest/v1/$path")
            .header("apikey", BuildConfig.SUPABASE_ANON_KEY)
            .header("Authorization", "Bearer $token")
        if (!prefer.isNullOrBlank()) builder.header("Prefer", prefer)
        when (method) {
            "GET" -> builder.get()
            "DELETE" -> builder.delete()
            "PATCH" -> builder.patch((body ?: "{}").toRequestBody(media))
            else -> builder.post((body ?: "{}").toRequestBody(media))
        }
        http.newCall(builder.build()).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException("Cloud request failed (HTTP ${response.code})")
            return raw
        }
    }

    private fun upsert(tableAndQuery: String, payload: JSONObject, token: String) {
        request(tableAndQuery, "POST", token, JSONArray().put(payload).toString(), "resolution=merge-duplicates,return=minimal")
    }

    private fun upsertMany(tableAndQuery: String, payload: JSONArray, token: String) {
        if (payload.length() == 0) return
        request(tableAndQuery, "POST", token, payload.toString(), "resolution=merge-duplicates,return=minimal")
    }

    /** Decodes the subject only for routing; Supabase RLS is the authorization boundary. */
    fun currentUserId(token: String): String {
        requireToken(token)
        val parts = token.split('.')
        require(parts.size >= 2) { "جلسة Supabase غير صالحة" }
        val payload = String(
            Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING),
            StandardCharsets.UTF_8
        )
        return JSONObject(payload).getString("sub").also { require(it.isNotBlank()) { "جلسة Supabase غير صالحة" } }
    }

    private fun fetchArray(path: String, token: String): JSONArray {
        val raw = request(path, "GET", token)
        return if (raw.isBlank()) JSONArray() else JSONArray(raw)
    }

    fun fetchProgress(userId: String, profileId: String, contentId: String, token: String): JSONObject? {
        val rows = fetchArray(
            "watch_history?select=content_id,position_ms,duration_ms,updated_at" +
                "&user_id=eq.${queryValue(userId)}&profile_id=eq.${queryValue(profileId)}&is_deleted=eq.false" +
                "&content_id=eq.${queryValue(contentId)}&limit=1", token
        )
        return if (rows.length() == 0) null else rows.getJSONObject(0)
    }

    fun fetchWatchHistory(userId: String, profileId: String, token: String): JSONArray = fetchArray(
        "watch_history?select=content_id,content_type,title,poster,position_ms,duration_ms,updated_at" +
            "&user_id=eq.${queryValue(userId)}&profile_id=eq.${queryValue(profileId)}&is_deleted=eq.false" +
            "&order=updated_at.desc&limit=300", token
    )

    private fun fetchWatchRows(userId: String, profileId: String, token: String): JSONArray = fetchArray(
        "watch_history?select=content_id,is_deleted,updated_at&user_id=eq.${queryValue(userId)}" +
            "&profile_id=eq.${queryValue(profileId)}&limit=1000", token
    )

    fun saveFavorite(userId: String, profileId: String, contentId: String, type: String, title: String?, poster: String?, token: String) {
        upsert("favorites?on_conflict=user_id,profile_id,content_id", JSONObject()
            .put("user_id", userId).put("profile_id", profileId).put("content_id", contentId)
            .put("content_type", type).put("title", title ?: "").put("poster", poster ?: "").put("is_deleted", false), token)
    }

    fun saveProgress(
        userId: String,
        profileId: String,
        contentId: String,
        type: String,
        title: String?,
        poster: String?,
        positionMs: Long,
        durationMs: Long,
        token: String,
        clientUpdatedAt: String = Instant.now().toString()
    ) {
        upsert("watch_history?on_conflict=user_id,profile_id,content_id", JSONObject()
            .put("user_id", userId).put("profile_id", profileId).put("content_id", contentId)
            .put("content_type", type).put("title", title ?: "").put("poster", poster ?: "")
            .put("position_ms", positionMs.coerceAtLeast(0))
            .put("duration_ms", durationMs.coerceAtLeast(0)).put("is_deleted", false)
            .put("updated_at", clientUpdatedAt), token)
    }

    fun fetchProfiles(userId: String, token: String): JSONArray = fetchArray(
        "profiles?select=id,user_id,display_name,avatar,is_kids,updated_at&user_id=eq.${queryValue(userId)}&is_deleted=eq.false&order=updated_at.asc&limit=50", token
    )

    private fun fetchProfileRows(userId: String, token: String): JSONArray = fetchArray(
        "profiles?select=id,is_deleted&user_id=eq.${queryValue(userId)}&limit=100", token
    )

    fun upsertProfile(userId: String, profileId: String, name: String, avatar: String, kids: Boolean, token: String) {
        upsert("profiles?on_conflict=id", JSONObject().put("id", profileId).put("user_id", userId)
            .put("display_name", name.trim().take(40).ifBlank { "Profile" }).put("avatar", avatar.take(32))
            .put("is_kids", kids).put("is_deleted", false).put("updated_at", Instant.now().toString()), token)
    }

    fun deleteProfile(userId: String, profileId: String, token: String) {
        request("profiles?user_id=eq.${queryValue(userId)}&id=eq.${queryValue(profileId)}", "PATCH", token,
            JSONObject().put("is_deleted", true).put("updated_at", Instant.now().toString()).toString(), "return=minimal")
    }

    fun fetchFavorites(userId: String, profileId: String, token: String): JSONArray = fetchArray(
        "favorites?select=content_id,content_type,title,poster,created_at,updated_at&user_id=eq.${queryValue(userId)}" +
            "&profile_id=eq.${queryValue(profileId)}&is_deleted=eq.false&order=created_at.desc&limit=500", token
    )

    private fun fetchFavoriteRows(userId: String, profileId: String, token: String): JSONArray = fetchArray(
        "favorites?select=content_id,content_type,title,poster,is_deleted,updated_at&user_id=eq.${queryValue(userId)}" +
            "&profile_id=eq.${queryValue(profileId)}&limit=1000", token
    )

    fun deleteFavorite(userId: String, profileId: String, contentId: String, token: String, updatedAt: String = Instant.now().toString()) {
        upsert("favorites?on_conflict=user_id,profile_id,content_id", JSONObject()
            .put("user_id", userId).put("profile_id", profileId).put("content_id", contentId)
            .put("content_type", "unknown").put("title", "").put("poster", "")
            .put("is_deleted", true).put("updated_at", updatedAt), token)
    }

    fun deleteProgress(
        userId: String, profileId: String, contentId: String, contentType: String,
        title: String?, poster: String?, token: String, updatedAt: String = Instant.now().toString()
    ) {
        upsert("watch_history?on_conflict=user_id,profile_id,content_id", JSONObject()
            .put("user_id", userId).put("profile_id", profileId).put("content_id", contentId)
            .put("content_type", contentType).put("title", title ?: "").put("poster", poster ?: "")
            .put("position_ms", 0).put("duration_ms", 0).put("is_deleted", true)
            .put("updated_at", updatedAt), token)
    }

    /** Import stable cloud IDs before MainActivity creates a device-only default profile. */
    fun restoreProfiles(context: Context, token: String): JSONArray {
        val userId = currentUserId(token)
        val rows = fetchProfileRows(userId, token)
        val deletedIds = buildSet {
            for (i in 0 until rows.length()) rows.optJSONObject(i)?.let { if (it.optBoolean("is_deleted")) add(it.optString("id")) }
        }
        if (deletedIds.isNotEmpty()) ProfileStore.removeCloudDeletedProfiles(context, deletedIds)
        val profiles = fetchProfiles(userId, token)
        if (profiles.length() > 0) ProfileStore.mergeCloudProfiles(context, profiles)
        return profiles
    }

    /** Push pending profile deletions then upsert every remaining local profile. */
    private fun syncProfiles(context: Context, userId: String, token: String) {
        val remoteRows = fetchProfileRows(userId, token)
        val deletedIds = buildSet {
            for (i in 0 until remoteRows.length()) remoteRows.optJSONObject(i)?.let { if (it.optBoolean("is_deleted")) add(it.optString("id")) }
        }
        if (deletedIds.isNotEmpty()) ProfileStore.removeCloudDeletedProfiles(context, deletedIds)
        val pending = ProfileStore.pendingDeletedCloudProfileIds(context)
        pending.forEach { deleteProfile(userId, it, token) }
        if (pending.isNotEmpty()) ProfileStore.acknowledgeDeletedCloudProfiles(context, pending)
        val blocked = deletedIds + pending
        ProfileStore.all(context).filterNot { it.id in blocked }
            .forEach { p -> upsertProfile(userId, p.id, p.name, p.avatar, p.kids, token) }
    }

    /**
     * Two-way merge for the active WebView profile. Tombstones make favorite removals
     * survive offline retries and prevent deleted cloud items from reappearing.
     */
    fun synchronizeWebProfile(
        context: Context,
        profileId: String,
        payload: JSONObject,
        token: String
    ): JSONObject {
        requireToken(token)
        check(ProfileStore.activeId(context) == profileId) { "الملف النشط تغير؛ أعد المحاولة" }
        val userId = currentUserId(token)
        syncProfiles(context, userId, token)
        check(ProfileStore.activeId(context) == profileId) { "الملف النشط تغيّر أثناء المزامنة؛ أعد المحاولة" }
        val profile = ProfileStore.active(context) ?: error("لا يوجد ملف نشط")
        upsertProfile(userId, profile.id, profile.name, profile.avatar, profile.kids, token)

        val deleted = (payload.optJSONArray("deletedFavorites") ?: JSONArray())
        val localFavorites = payload.optJSONArray("favorites") ?: JSONArray()
        val remoteFavorites = fetchFavoriteRows(userId, profileId, token)
        val remoteById = HashMap<String, JSONObject>()
        for (i in 0 until remoteFavorites.length()) remoteFavorites.optJSONObject(i)?.let { remoteById[it.optString("content_id")] = it }
        val changedFavorites = JSONArray()
        for (i in 0 until localFavorites.length()) {
            val item = localFavorites.optJSONObject(i) ?: continue
            val id = item.optString("id").take(200)
            if (id.isBlank()) continue
            val remote = remoteById[id]
            val localUpdated = item.optString("updated_at")
            val remoteUpdated = remote?.optString("updated_at").orEmpty()
            // A stale device with no newer explicit user action must not undo a cloud tombstone.
            if (remote?.optBoolean("is_deleted") == true &&
                (localUpdated.isBlank() || parseTime(localUpdated) <= parseTime(remoteUpdated))) continue
            if (remote != null && !remote.optBoolean("is_deleted") &&
                (localUpdated.isBlank() || parseTime(localUpdated) <= parseTime(remoteUpdated))) continue
            val updated = localUpdated.ifBlank { Instant.now().toString() }
            changedFavorites.put(JSONObject().put("user_id", userId).put("profile_id", profileId).put("content_id", id)
                .put("content_type", item.optString("content_type", "unknown").take(40))
                .put("title", item.optString("title").take(200)).put("poster", item.optString("poster").take(2000))
                .put("is_deleted", false).put("updated_at", updated))
        }
        upsertMany("favorites?on_conflict=user_id,profile_id,content_id", changedFavorites, token)
        for (i in 0 until deleted.length()) {
            val item = deleted.optJSONObject(i)
            val id = (item?.optString("id") ?: deleted.optString(i)).take(200)
            if (id.isBlank()) continue
            val updated = item?.optString("updated_at").orEmpty().ifBlank { Instant.now().toString() }
            val remote = remoteById[id]
            if (remote == null || parseTime(updated) > parseTime(remote.optString("updated_at")))
                deleteFavorite(userId, profileId, id, token, updated)
        }

        val remoteWatchRows = fetchWatchRows(userId, profileId, token)
        val remoteWatchById = HashMap<String, JSONObject>()
        for (i in 0 until remoteWatchRows.length()) {
            remoteWatchRows.optJSONObject(i)?.let { remoteWatchById[it.optString("content_id")] = it }
        }
        val localWatch = payload.optJSONArray("watch") ?: JSONArray()
        val outgoing = LinkedHashMap<String, JSONObject>()
        for (i in 0 until localWatch.length()) {
            val item = localWatch.optJSONObject(i) ?: continue
            val id = item.optString("content_id").take(240)
            if (id.isBlank()) continue
            val updated = item.optString("updated_at").ifBlank { Instant.now().toString() }
            val remote = remoteWatchById[id]
            if (remote != null && parseTime(updated) <= parseTime(remote.optString("updated_at"))) continue
            outgoing[id] = JSONObject().put("user_id", userId).put("profile_id", profileId).put("content_id", id)
                .put("content_type", item.optString("content_type", "unknown").take(40))
                .put("title", item.optString("title").take(200)).put("poster", item.optString("poster").take(2000))
                .put("position_ms", item.optLong("position_ms", 0L).coerceAtLeast(0L))
                .put("duration_ms", item.optLong("duration_ms", 0L).coerceAtLeast(0L))
                .put("is_deleted", false).put("updated_at", updated)
        }
        val deletedWatch = payload.optJSONArray("deletedWatch") ?: JSONArray()
        for (i in 0 until deletedWatch.length()) {
            val item = deletedWatch.optJSONObject(i) ?: continue
            val id = item.optString("id").take(240)
            if (id.isBlank()) continue
            val updated = item.optString("updated_at").ifBlank { Instant.now().toString() }
            val remote = remoteWatchById[id]
            if (remote != null && parseTime(updated) <= parseTime(remote.optString("updated_at"))) continue
            outgoing[id] = JSONObject().put("user_id", userId).put("profile_id", profileId).put("content_id", id)
                .put("content_type", "unknown").put("title", "").put("poster", "")
                .put("position_ms", 0).put("duration_ms", 0).put("is_deleted", true).put("updated_at", updated)
        }
        upsertMany("watch_history?on_conflict=user_id,profile_id,content_id", JSONArray().apply {
            outgoing.values.forEach { row -> put(row) }
        }, token)

        val finalWatchById = HashMap(remoteWatchById)
        outgoing.forEach { (id, row) -> finalWatchById[id] = row }
        val deletedWatchResult = JSONArray()
        finalWatchById.forEach { (id, row) ->
            if (row.optBoolean("is_deleted")) {
                deletedWatchResult.put(JSONObject().put("content_id", id).put("updated_at", row.optString("updated_at")))
            }
        }

        return JSONObject().put("ok", true)
            .put("favorites", fetchFavorites(userId, profileId, token))
            .put("watch", fetchWatchHistory(userId, profileId, token))
            .put("deleted_watch", deletedWatchResult)
            .put("server_time", Instant.now().toString())
    }

    private fun parseTime(value: String): Long = runCatching { Instant.parse(value).toEpochMilli() }.getOrDefault(0L)
}
