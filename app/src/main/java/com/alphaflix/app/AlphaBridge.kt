package com.alphaflix.app

import android.content.Intent
import android.util.Base64
import android.webkit.JavascriptInterface
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.net.URLDecoder
import java.util.concurrent.TimeUnit

class AlphaBridge(private val activity: MainActivity) {

    @JavascriptInterface
    fun isAccountLoggedIn(): Boolean = Session.isLoggedIn(activity)

    @JavascriptInterface
    fun signOutAndOpenLogin(): String {
        val serverRevoked = SupabaseClient.signOut(activity)
        activity.runOnUiThread {
            if (!activity.isFinishing) {
                activity.startActivity(Intent(activity, LoginActivity::class.java))
                activity.finish()
            }
        }
        return JSONObject().put("ok", true).put("server_revoked", serverRevoked).toString()
    }

    /** Runs on the JavaScript bridge thread; tokens stay inside native code. */
    @JavascriptInterface
    fun synchronizeAccountData(profileId: String, payload: String): String = try {
        require(payload.toByteArray(Charsets.UTF_8).size <= 512 * 1024) { "بيانات المزامنة كبيرة جداً" }
        val token = SupabaseClient.ensureSession(activity)
        CloudDataSync.synchronizeWebProfile(activity, profileId.take(80), JSONObject(payload), token).toString()
    } catch (e: Exception) {
        if (ProfileStore.activeId(activity) != profileId) activity.reloadActiveProfileFromBridge()
        JSONObject().put("ok", false).put("error", e.message.orEmpty().take(180)).toString()
    }

    @JavascriptInterface
    fun activeProfileId(): String = ProfileStore.activeId(activity).ifBlank { "default" }

    @JavascriptInterface
    fun isKidsMode(): Boolean = ProfileStore.isActiveKids(activity)

    @JavascriptInterface
    fun openProfileManager() { activity.showProfileManagerFromWeb() }

    @JavascriptInterface
    fun kidsDailyLimitMinutes(): Int = ProfileStore.kidsDailyLimitMinutes(activity)

    @JavascriptInterface
    fun setKidsDailyLimitMinutes(minutes: Int, parentPin: String): Boolean {
        if (!ProfileStore.isActiveKids(activity) || !ProfileStore.hasAppPin(activity) ||
            !ProfileStore.verifyAppPin(activity, parentPin)) return false
        ProfileStore.setKidsDailyLimitMinutes(activity, minutes)
        return true
    }

    @JavascriptInterface
    fun kidsMaximumAge(): Int = ProfileStore.kidsMaximumAge(activity)

    @JavascriptInterface
    fun setKidsMaximumAge(age: Int, parentPin: String): Boolean {
        if (!ProfileStore.isActiveKids(activity) || !ProfileStore.hasAppPin(activity) ||
            !ProfileStore.verifyAppPin(activity, parentPin)) return false
        ProfileStore.setKidsMaximumAge(activity, age)
        return true
    }

    @JavascriptInterface
    fun kidsUsageSummary(): String {
        val used = ProfileStore.kidsUsageSecondsToday(activity) / 60
        val limit = ProfileStore.kidsDailyLimitMinutes(activity)
        return JSONObject().put("used_minutes", used).put("limit_minutes", limit).toString()
    }

    @JavascriptInterface
    fun setNotificationEnabled(category: String, enabled: Boolean) {
        ProfileStore.setNotificationEnabled(activity, category, enabled)
    }

    @JavascriptInterface
    fun recentNotificationHistory(): String = NotificationChannels.history(activity)

    @JavascriptInterface
    fun clearNotificationHistory() { NotificationChannels.clearHistory(activity) }

    @JavascriptInterface
    fun openPlayer(realid: String, title: String, ep: String, thumb: String) {
        activity.runOnUiThread {
            activity.startActivity(
                Intent(activity, PlayerActivity::class.java)
                    .putExtra("realid", realid)
                    .putExtra("title", title)
                    .putExtra("ep", ep)
                    .putExtra("thumb", thumb)
            )
        }
    }

    @JavascriptInterface
    fun openPlayerWithPlaybackOptions(
        realid: String, title: String, ep: String, thumb: String,
        startAtMs: Long, forceStart: Boolean,
        episodeQueueJson: String, autoNextEnabled: Boolean
    ) {
        activity.runOnUiThread {
            activity.startActivity(
                Intent(activity, PlayerActivity::class.java)
                    .putExtra("realid", realid).putExtra("title", title)
                    .putExtra("ep", ep).putExtra("thumb", thumb)
                    .putExtra("content_type", if (ep.isBlank()) "movie" else "episode")
                    .putExtra("start_at_ms", startAtMs.coerceAtLeast(0L))
                    .putExtra("force_start", forceStart)
                    .putExtra("auto_next_enabled", autoNextEnabled)
                    .putExtra("episode_queue", episodeQueueJson.take(48_000))
            )
        }
    }

    /** Optional advanced playback entry point; legacy openPlayer remains unchanged. */
    @JavascriptInterface
    fun openPlayerWithOptions(
        realid: String, title: String, ep: String, thumb: String,
        nextRealid: String, nextTitle: String, nextEp: String,
        subtitleUrl: String, subtitleMime: String, subtitleLang: String
    ) {
        activity.runOnUiThread {
            activity.startActivity(
                Intent(activity, PlayerActivity::class.java)
                    .putExtra("realid", realid).putExtra("title", title)
                    .putExtra("ep", ep).putExtra("thumb", thumb)
                    .putExtra("next_realid", nextRealid).putExtra("next_title", nextTitle)
                    .putExtra("next_ep", nextEp).putExtra("subtitle_url", subtitleUrl)
                    .putExtra("subtitle_mime", subtitleMime).putExtra("subtitle_lang", subtitleLang)
            )
        }
    }


    @JavascriptInterface
    fun downloadContent(realid: String, title: String): String {
        return try {
            if (!contentAllowedForActiveProfile(realid)) return "error:kids_restricted"
            val (url, userAgent) = ApiClient.streamUrl(realid)
            if (url.isBlank()) return "error:no_stream"
            if (url.contains(".m3u8", true)) return "error:hls_offline_not_supported"
            val request = android.app.DownloadManager.Request(android.net.Uri.parse(url))
                .setTitle(title.ifBlank { "AlphaFlix download" })
                .setDescription("تنزيل للمشاهدة دون اتصال")
                .setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setAllowedOverMetered(true).setAllowedOverRoaming(false)
                .setDestinationInExternalFilesDir(activity, android.os.Environment.DIRECTORY_MOVIES, "AlphaFlix_${System.currentTimeMillis()}.mp4")
                .addRequestHeader("User-Agent", userAgent.ifBlank { "AlphaFlix/17" })
                .addRequestHeader("Referer", "https://wecima.bar/")
            val manager = activity.getSystemService(android.content.Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
            val id = manager.enqueue(request)
            activity.getSharedPreferences("alphaflix_download_meta_v1", android.content.Context.MODE_PRIVATE)
                .edit().putString(id.toString(), realid).apply()
            "queued:$id"
        } catch (e: Exception) { "error:${e.message ?: "download_failed"}" }
    }

    @JavascriptInterface
    fun cancelDownload(downloadId: Long): String = try {
        val manager = activity.getSystemService(android.content.Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
        val removed = manager.remove(downloadId)
        if (removed > 0) activity.getSharedPreferences("alphaflix_download_meta_v1", android.content.Context.MODE_PRIVATE)
            .edit().remove(downloadId.toString()).apply()
        if (removed > 0) "ok" else "error:not_found"
    } catch (_: Exception) { "error:download_manager" }

    @JavascriptInterface
    fun playOfflineDownload(downloadId: Long, title: String): Boolean {
        if (ProfileStore.isActiveKids(activity)) {
            val realid = activity.getSharedPreferences("alphaflix_download_meta_v1", android.content.Context.MODE_PRIVATE)
                .getString(downloadId.toString(), "").orEmpty()
            if (realid.isBlank() || !contentAllowedForActiveProfile(realid)) {
                activity.runOnUiThread {
                    android.widget.Toast.makeText(activity, "لا يمكن التحقق من أن هذا التنزيل مسموح لملف الأطفال", android.widget.Toast.LENGTH_LONG).show()
                }
                return false
            }
        }
        val manager = activity.getSystemService(android.content.Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
        val query = android.app.DownloadManager.Query().setFilterById(downloadId)
        val uri = manager.query(query)?.use { cursor ->
            if (!cursor.moveToFirst() || cursor.getInt(cursor.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_STATUS)) != android.app.DownloadManager.STATUS_SUCCESSFUL) null
            else cursor.getString(cursor.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_LOCAL_URI))
        } ?: return false
        activity.runOnUiThread {
            activity.startActivity(Intent(activity, PlayerActivity::class.java)
                .putExtra("realid", "offline:$downloadId")
                .putExtra("title", title)
                .putExtra("ep", "مشاهدة دون اتصال")
                .putExtra("offline_uri", uri))
        }
        return true
    }

    @JavascriptInterface
    fun request(method: String, url: String, body: String): String {
        return try {
            when {
                url.startsWith("/api/posts") -> posts(url)
                url.startsWith("/api/top") -> top(url)
                url.startsWith("/api/detail") -> detail(url)
                url.startsWith("/api/episodes") -> episodes(url)
                url.startsWith("/api/stream") -> stream(url)
                url.startsWith("/api/downloads_list") -> downloadsList()
                url.startsWith("/api/download_cancel") -> cancelDownload(q(url)["download_id"]?.toLongOrNull() ?: -1L).let { JSONObject().put("ok", it == "ok").toString() }
                url.startsWith("/api/downloads_clear") -> clearDownloads()
                url.startsWith("/api/room/") -> roomRelay(method, url, body)
                url.startsWith("/proxy") -> proxy(url)
                else -> err("not_found", 404)
            }
        } catch (e: Exception) {
            err(e.message ?: "error", 500)
        }
    }

    private fun err(m: String, s: Int) =
        JSONObject().put("__http_error", true).put("status", s).put("error", m).toString()

    /** Only fixed room routes may use the configured relay; the WebView never chooses a host. */
    private fun roomRelay(method: String, rawUrl: String, body: String): String {
        val match = Regex("^/api/room/(create|join|state|poll|command|chat|leave|kick|mute|transfer|clear_chat)(?:\\?[^#]*)?$")
            .matchEntire(rawUrl) ?: return err("مسار غرفة غير مدعوم", 404)
        val endpoint = match.groupValues[1]
        val expectedMethod = if (endpoint == "state" || endpoint == "poll") "GET" else "POST"
        if (!method.equals(expectedMethod, ignoreCase = true)) return err("طريقة طلب غير مدعومة", 405)
        val incoming = ("https://bridge.invalid" + rawUrl).toHttpUrlOrNull()
            ?: return err("عنوان طلب الغرفة غير صالح", 400)
        val allowedQuery = setOf("code", "client_id", "since")
        val queryValues = linkedMapOf<String, String>()
        for (i in 0 until incoming.querySize) {
            val key = incoming.queryParameterName(i)
            if (key !in allowedQuery || queryValues.containsKey(key)) return err("معلمات طلب الغرفة غير صالحة", 400)
            queryValues[key] = incoming.queryParameterValue(i).orEmpty()
        }
        val clientCredential = queryValues.remove("client_id").orEmpty()
        if (endpoint != "create" && endpoint != "join" &&
            (queryValues["code"].isNullOrBlank() || !Regex("^[A-Za-z0-9_-]{43}$").matches(clientCredential))) {
            return err("بيانات اعتماد الغرفة مفقودة", 400)
        }
        val configured = BuildConfig.ROOM_RELAY_URL.trim().trimEnd('/')
        val relayBase = configured.toHttpUrlOrNull()
        if (relayBase == null || !relayBase.isHttps || relayBase.host.contains("placeholder", true) ||
            relayBase.host.contains("example.com", true) || configured.contains("YOUR_", true) ||
            configured.contains("REPLACE", true)) {
            return err("خدمة غرف المشاهدة غير مضبوطة: حدّد ROOM_RELAY_URL بعنوان Cloudflare Worker صالح", 503)
        }
        val targetBuilder = relayBase.newBuilder().addPathSegments("room/$endpoint")
        queryValues.forEach { (key, value) -> targetBuilder.addQueryParameter(key, value) }
        val requestBuilder = Request.Builder().url(targetBuilder.build())
            .header("Accept", "application/json")
        if (clientCredential.isNotBlank()) requestBuilder.header("Authorization", "Bearer $clientCredential")
        if (expectedMethod == "POST") {
            if (body.toByteArray(Charsets.UTF_8).size > 16 * 1024) return err("طلب الغرفة كبير جدًا", 413)
            requestBuilder.header("Content-Type", "application/json; charset=utf-8")
                .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
        } else requestBuilder.get()
        return try {
            val client = ApiClient.httpClient().newBuilder()
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(6, TimeUnit.SECONDS)
                .writeTimeout(5, TimeUnit.SECONDS)
                .callTimeout(8, TimeUnit.SECONDS)
                .build()
            client.newCall(requestBuilder.build()).execute().use { response ->
                val text = response.body?.string().orEmpty()
                val data = try { JSONObject(text) } catch (_: Exception) { JSONObject().put("error", "رد غير صالح من خدمة الغرف") }
                if (response.isSuccessful) data.toString()
                else err(data.optString("error").ifBlank { "تعذر تنفيذ طلب الغرفة" }, response.code)
            }
        } catch (e: Exception) {
            err("تعذر الاتصال بخدمة الغرف. تحقق من إعدادات الشبكة والخدمة.", 502)
        }
    }

    private fun q(url: String): Map<String, String> {
        val part = url.substringAfter('?', "")
        if (part.isEmpty()) return emptyMap()
        return part.split('&').mapNotNull {
            val p = it.split('=', limit = 2)
            if (p.isEmpty()) null else p[0] to URLDecoder.decode(p.getOrElse(1) { "" }, "UTF-8")
        }.toMap()
    }

    private fun norm(p: JSONObject): JSONObject {
        val meta = p.optJSONObject("meta") ?: JSONObject()
        val title = p.optString("title")
        val isSer = p.optString("series_slug").isNotEmpty() || p.optString("season_slug").isNotEmpty() ||
                title.contains("مسلسل") || title.contains("الحلقة")
        return JSONObject()
            .put("id", p.opt("id"))
            .put("realid", if (p.has("realid")) p.opt("realid") else p.opt("id"))
            .put("title", title)
            .put("thumb", p.optString("thumbnail"))
            .put("year", p.optString("release-year", meta.optString("year")))
            .put("rating", meta.optString("rating", p.optString("rating")))
            .put("story", meta.optString("story"))
            .put("genres", meta.optJSONArray("genres") ?: JSONArray())
            .put("content_rating", firstNonBlank(p, meta, "content_rating", "age_rating", "certification", "mpaa"))
            .put("age_rating", firstNonBlank(p, meta, "age_rating", "content_rating", "certification", "mpaa"))
            .put("added_at", firstNonBlank(p, meta, "date_added", "created_at", "published_at", "post_date", "date"))
            .put("created_at", firstNonBlank(p, meta, "created_at", "date_added", "published_at", "post_date", "date"))
            .put("is_series", isSer)
            .put("series_slug", p.optString("series_slug"))
            .put("season_slug", p.optString("season_slug"))
            .put("meta", meta)
    }

    private fun firstNonBlank(post: JSONObject, meta: JSONObject, vararg keys: String): String {
        for (key in keys) {
            val value = post.optString(key).takeIf { it.isNotBlank() && it != "null" }
                ?: meta.optString(key).takeIf { it.isNotBlank() && it != "null" }
            if (!value.isNullOrBlank()) return value
        }
        return ""
    }

    /** Local best-effort gate; production safety still depends on verified provider ratings. */
    private fun kidsAllowed(item: JSONObject): Boolean = KidsContentPolicy.isAllowed(activity, item)

    private fun filterKids(items: JSONArray): JSONArray {
        if (!ProfileStore.isActiveKids(activity)) return items
        val safe = JSONArray()
        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            if (kidsAllowed(item)) safe.put(item)
        }
        return safe
    }

    private fun posts(url: String): String {
        val m = q(url)
        val ap = mutableMapOf(
            "action" to m.getOrDefault("action", "posts"),
            "page" to m.getOrDefault("page", "1"),
            "per_page" to m.getOrDefault("per_page", "30")
        )
        when {
            !m["search"].isNullOrBlank() -> ap["search"] = m["search"]!!
            !m["category"].isNullOrBlank() -> ap["category"] = m["category"]!!
            !m["type"].isNullOrBlank() -> ap["type"] = m["type"]!!
            else -> ap["type"] = "all"
        }
        val d = ApiClient.get(ap)
        val raw = d.optJSONArray("posts") ?: JSONArray()
        val out = JSONArray()
        for (i in 0 until raw.length()) out.put(norm(raw.getJSONObject(i)))
        var filtered = filterKids(out)
        val minYear = m["year_from"]?.toIntOrNull()
        val maxYear = m["year_to"]?.toIntOrNull()
        val minRating = m["rating_min"]?.toDoubleOrNull()
        val kept = JSONArray()
        for (i in 0 until filtered.length()) {
            val item = filtered.getJSONObject(i)
            val year = item.optString("year").take(4).toIntOrNull()
            val rating = item.optString("rating").replace(',', '.').toDoubleOrNull()
            if (minYear != null && (year == null || year < minYear)) continue
            if (maxYear != null && (year == null || year > maxYear)) continue
            if (minRating != null && (rating == null || rating < minRating)) continue
            kept.put(item)
        }
        filtered = kept
        return JSONObject().put("posts", filtered).put("total", filtered.length())
            .put("total_pages", d.opt("total_pages") ?: 1).toString()
    }

    private fun top(url: String): String {
        val pp = q(url).getOrDefault("per_page", "10")
        val d = ApiClient.get(mapOf("action" to "top", "per_page" to pp))
        val raw = d.optJSONArray("posts") ?: JSONArray()
        val out = JSONArray()
        for (i in 0 until raw.length()) out.put(norm(raw.getJSONObject(i)))
        return JSONObject().put("posts", filterKids(out)).toString()
    }

    private fun detail(url: String): String {
        val id = q(url)["id"].orEmpty()
        val d = ApiClient.get(mapOf("action" to "posts", "id" to id))
        val arr = d.optJSONArray("posts") ?: JSONArray()
        val post = if (arr.length() > 0) norm(arr.getJSONObject(0)) else JSONObject()
        if (post.length() > 0 && !kidsAllowed(post)) return JSONObject().put("post", JSONObject()).put("seasons", JSONArray()).put("similar", JSONArray()).put("restricted", true).toString()
        var seasons = JSONArray()
        val slug = post.optString("series_slug")
        if (slug.isNotEmpty()) {
            val raw = ApiClient.get(mapOf("action" to "seasons", "series_slug" to slug))
            seasons = when {
                raw.has("_array") -> raw.getJSONArray("_array")
                raw.has("seasons") -> raw.optJSONArray("seasons") ?: JSONArray()
                else -> JSONArray()
            }
        }
        return JSONObject().put("post", post).put("seasons", seasons).put("similar", JSONArray()).toString()
    }

    private fun episodes(url: String): String {
        val slug = q(url)["season_slug"].orEmpty()
        val d = ApiClient.get(mapOf("action" to "posts", "season_slug" to slug, "page" to "1", "per_page" to "300"))
        val raw = d.optJSONArray("posts") ?: JSONArray()
        val list = mutableListOf<JSONObject>()
        for (i in 0 until raw.length()) {
            val item = norm(raw.getJSONObject(i))
            if (kidsAllowed(item)) list.add(item)
        }
        list.sortBy { it.optJSONObject("meta")?.optString("number")?.toIntOrNull() ?: 0 }
        val out = JSONArray()
        list.forEach { out.put(it) }
        return out.toString()
    }

    private fun stream(url: String): String {
        val rid = q(url)["realid"].orEmpty()
        if (!contentAllowedForActiveProfile(rid)) return err("kids_restricted", 403)
        return ApiClient.get(mapOf("action" to "stream", "realid" to rid)).toString()
    }

    private fun contentAllowedForActiveProfile(realid: String): Boolean {
        if (!ProfileStore.isActiveKids(activity)) return true
        if (realid.isBlank()) return false
        return runCatching {
            val data = ApiClient.get(mapOf("action" to "posts", "id" to realid))
            val items = data.optJSONArray("posts") ?: JSONArray()
            items.length() > 0 && kidsAllowed(norm(items.getJSONObject(0)))
        }.getOrDefault(false)
    }

    private fun downloadsList(): String {
        val manager = activity.getSystemService(android.content.Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
        val jobs = JSONObject()
        manager.query(android.app.DownloadManager.Query())?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_ID)
            val titleCol = cursor.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_TITLE)
            val statusCol = cursor.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_STATUS)
            val reasonCol = cursor.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_REASON)
            val doneCol = cursor.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            val totalCol = cursor.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            val uriCol = cursor.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_LOCAL_URI)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val status = when (cursor.getInt(statusCol)) {
                    android.app.DownloadManager.STATUS_SUCCESSFUL -> "complete"
                    android.app.DownloadManager.STATUS_RUNNING -> "downloading"
                    android.app.DownloadManager.STATUS_PENDING -> "starting"
                    android.app.DownloadManager.STATUS_PAUSED -> "paused"
                    else -> "error"
                }
                val done = cursor.getLong(doneCol).coerceAtLeast(0L)
                val total = cursor.getLong(totalCol).coerceAtLeast(0L)
                val item = JSONObject().put("id", id).put("download_id", id)
                    .put("title", cursor.getString(titleCol).orEmpty())
                    .put("status", status).put("done", done).put("total", total)
                    .put("percent", if (total > 0) (done * 100 / total).coerceIn(0L, 100L) else 0)
                    .put("reason", cursor.getInt(reasonCol)).put("file", cursor.getString(uriCol).orEmpty())
                jobs.put(id.toString(), item)
            }
        }
        return JSONObject().put("jobs", jobs).toString()
    }

    private fun clearDownloads(): String {
        val manager = activity.getSystemService(android.content.Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
        val ids = mutableListOf<Long>()
        manager.query(android.app.DownloadManager.Query())?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(android.app.DownloadManager.COLUMN_ID)
            while (cursor.moveToNext()) ids.add(cursor.getLong(idCol))
        }
        if (ids.isNotEmpty()) manager.remove(*ids.toLongArray())
        activity.getSharedPreferences("alphaflix_download_meta_v1", android.content.Context.MODE_PRIVATE).edit().clear().apply()
        return JSONObject().put("removed", ids.size).toString()
    }

    private fun proxy(url: String): String {
        val m = q(url)
        val target = m["url"].orEmpty()
        val ua = m["ua"] ?: "okhttp/4.12.0"
        if (ua.length > 512 || ua.any { it.code < 0x20 || it.code == 0x7f }) return err("bad user agent", 400)
        var current = publicHttpUrl(target) ?: return err("bad url", 400)

        // Validate the exact DNS answers OkHttp will connect to, and reject mixed public/private
        // answer sets. This narrows SSRF exposure but is not a claim of absolute DNS-rebinding safety.
        val checkedDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                if (isBlockedHostname(hostname)) throw UnknownHostException("Blocked host")
                val addresses = Dns.SYSTEM.lookup(hostname)
                if (addresses.isEmpty() || addresses.any { !isPublicAddress(it) }) {
                    throw UnknownHostException("Host did not resolve exclusively to public addresses")
                }
                return addresses
            }
        }
        val client = ApiClient.httpClient().newBuilder()
            .dns(checkedDns)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        val maxBytes = 8 * 1024 * 1024
        for (redirectCount in 0..5) {
            val req = Request.Builder().url(current).get()
                .header("User-Agent", ua)
                .header("Referer", "https://wecima.bar/")
                .build()
            val resp = client.newCall(req).execute()
            try {
                val location = resp.header("Location")
                if (resp.code in listOf(301, 302, 303, 307, 308) && !location.isNullOrBlank()) {
                    if (redirectCount == 5) return err("too_many_redirects", 502)
                    val redirect = current.resolve(location)?.toString()
                    current = publicHttpUrl(redirect.orEmpty()) ?: return err("blocked redirect", 502)
                    continue
                }

                val body = resp.body
                if (body != null && body.contentLength() > maxBytes) return err("too_large", 413)
                val output = ByteArrayOutputStream(8192)
                val input = body?.byteStream()
                if (input != null) {
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        // Read at most one byte beyond the cap to detect overflow, without buffering it.
                        val remaining = maxBytes - total
                        val count = input.read(buffer, 0, minOf(buffer.size, remaining + 1))
                        if (count < 0) break
                        if (count > remaining) return err("too_large", 413)
                        output.write(buffer, 0, count)
                        total += count
                    }
                }
                val ct = resp.header("Content-Type") ?: "application/octet-stream"
                return JSONObject()
                    .put("__proxy_b64", Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP))
                    .put("status", resp.code)
                    .put("content_type", ct)
                    .toString()
            } finally {
                resp.close()
            }
        }
        return err("too_many_redirects", 502)
    }

    private fun publicHttpUrl(raw: String): HttpUrl? {
        val url = raw.toHttpUrlOrNull() ?: return null
        if ((url.scheme != "http" && url.scheme != "https") || url.host.isBlank()) return null
        if (url.encodedUsername.isNotEmpty() || url.encodedPassword.isNotEmpty()) return null
        if (isBlockedHostname(url.host)) return null
        return url.newBuilder().fragment(null).build()
    }

    private fun isBlockedHostname(host: String): Boolean {
        val normalized = host.trimEnd('.').lowercase()
        return normalized == "localhost" || normalized.endsWith(".localhost") ||
            normalized.endsWith(".local") || normalized.endsWith(".internal") ||
            normalized == "metadata" || normalized == "metadata.google.internal" ||
            normalized == "instance-data"
    }

    private fun isPublicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress) return false
        val bytes = address.address
        if (address is Inet4Address) return isPublicIpv4(bytes)
        if (address is Inet6Address) {
            // Treat IPv4-mapped IPv6 using the same IPv4 deny ranges.
            if (bytes.size == 16 && bytes.take(10).all { it == 0.toByte() } &&
                bytes[10] == 0xff.toByte() && bytes[11] == 0xff.toByte()) {
                return isPublicIpv4(bytes.copyOfRange(12, 16))
            }
            // Only global-unicast 2000::/3 is accepted; also reject documentation and transition ranges.
            if (bytes.size != 16 || (bytes[0].toInt() and 0xe0) != 0x20) return false
            val second = bytes[1].toInt() and 0xff
            val third = bytes[2].toInt() and 0xff
            if (bytes[0] == 0x20.toByte() && second == 0x01 &&
                (third == 0x00 || third == 0x01 || third == 0x02 || third == 0x03 || third == 0x0d)) return false
            if (bytes[0] == 0x20.toByte() && second == 0x02) return false // 6to4 can embed private IPv4.
            return true
        }
        return false
    }

    private fun isPublicIpv4(bytes: ByteArray): Boolean {
        if (bytes.size != 4) return false
        val a = bytes[0].toInt() and 0xff
        val b = bytes[1].toInt() and 0xff
        val c = bytes[2].toInt() and 0xff
        return when {
            a == 0 || a == 10 || a == 127 || a >= 224 -> false
            a == 100 && b in 64..127 -> false // Carrier-grade NAT.
            a == 169 && b == 254 -> false // Link-local, including cloud metadata addresses.
            a == 172 && b in 16..31 -> false
            a == 192 && b == 168 -> false
            a == 192 && b == 0 && c == 0 -> false
            a == 192 && b == 0 && c == 2 -> false // Documentation.
            a == 192 && b == 88 && c == 99 -> false // Deprecated 6to4 relay anycast.
            a == 198 && (b == 18 || b == 19) -> false // Benchmarking.
            a == 198 && b == 51 && c == 100 -> false // Documentation.
            a == 203 && b == 0 && c == 113 -> false // Documentation.
            else -> true
        }
    }
}
