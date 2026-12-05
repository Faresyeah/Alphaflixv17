package com.alphaflix.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import java.security.SecureRandom
import android.util.Base64
import java.util.UUID

/** Local profile store. Cloud sync requires a configured authenticated backend. */
object ProfileStore {
    private const val PREF = "alphaflix_profiles_v16"
    private const val KEY = "profiles"
    private const val ACTIVE = "active_profile"
    private const val APP_PIN = "app_pin_hash"
    private const val DELETED_CLOUD_PROFILES = "deleted_cloud_profiles"
    private const val KIDS_LIMIT_PREFIX = "kids_limit_"
    private const val KIDS_MAX_AGE_PREFIX = "kids_max_age_"
    private const val KIDS_USAGE_PREFIX = "kids_usage_"
    private const val NOTIFY_PREFIX = "notify_"

    data class Profile(val id: String, val name: String, val avatar: String, val kids: Boolean, val pinHash: String)

    /** Keep each authenticated account in its own local namespace; guest data stays in the legacy store. */
    private fun prefs(ctx: Context) = runCatching {
        val userId = CloudDataSync.currentUserId(Session.accessToken(ctx))
        val digest = MessageDigest.getInstance("SHA-256").digest(userId.toByteArray(Charsets.UTF_8))
            .take(16).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        ctx.getSharedPreferences("${PREF}_account_$digest", Context.MODE_PRIVATE)
    }.getOrElse {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    }

    fun all(ctx: Context): List<Profile> {
        val raw = prefs(ctx).getString(KEY, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                Profile(o.optString("id"), o.optString("name"), o.optString("avatar", "🎬"), o.optBoolean("kids"), o.optString("pinHash"))
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun save(ctx: Context, profiles: List<Profile>) {
        val arr = JSONArray()
        profiles.forEach { p -> arr.put(JSONObject().put("id", p.id).put("name", p.name).put("avatar", p.avatar).put("kids", p.kids).put("pinHash", p.pinHash)) }
        prefs(ctx).edit().putString(KEY, arr.toString()).apply()
    }

    fun activeId(ctx: Context): String = prefs(ctx).getString(ACTIVE, "").orEmpty()
    fun active(ctx: Context): Profile? = all(ctx).firstOrNull { it.id == activeId(ctx) }
    /** True only when the currently selected profile is explicitly marked as a Kids profile. */
    fun isActiveKids(ctx: Context): Boolean = active(ctx)?.kids == true
    fun select(ctx: Context, id: String) { prefs(ctx).edit().putString(ACTIVE, id).apply() }

    /** Merge server profiles by stable UUID; local PIN hashes remain on this device only. */
    fun mergeCloudProfiles(ctx: Context, rows: JSONArray) {
        val deleted = pendingDeletedCloudProfileIds(ctx).toSet()
        val local = all(ctx).associateBy { it.id }
        val merged = LinkedHashMap<String, Profile>()
        local.values.filterNot { it.id in deleted }.forEach { merged[it.id] = it }
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val id = row.optString("id")
            val name = row.optString("display_name").trim().take(40)
            if (id.isBlank() || name.isBlank() || id in deleted) continue
            val old = local[id]
            merged[id] = Profile(id, name, row.optString("avatar", "🎬").ifBlank { "🎬" }, row.optBoolean("is_kids"), old?.pinHash.orEmpty())
        }
        save(ctx, merged.values.toList())
        val active = activeId(ctx)
        if (active.isBlank() || active !in merged) {
            val remoteFirst = (0 until rows.length()).asSequence()
                .mapNotNull { rows.optJSONObject(it) }
                .firstOrNull { it.optString("id") in merged }
                ?.optString("id")
            val next = remoteFirst ?: merged.keys.firstOrNull().orEmpty()
            if (next.isNotBlank()) select(ctx, next)
        }
    }

    fun pendingDeletedCloudProfileIds(ctx: Context): List<String> = runCatching {
        val raw = prefs(ctx).getString(DELETED_CLOUD_PROFILES, "[]") ?: "[]"
        val arr = JSONArray(raw)
        (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }.distinct()
    }.getOrDefault(emptyList())

    fun acknowledgeDeletedCloudProfiles(ctx: Context, ids: Collection<String>) {
        val remaining = pendingDeletedCloudProfileIds(ctx).filterNot { it in ids }
        prefs(ctx).edit().putString(DELETED_CLOUD_PROFILES, JSONArray(remaining).toString()).apply()
    }

    /** Apply server tombstones locally without queueing another cloud deletion. */
    fun removeCloudDeletedProfiles(ctx: Context, ids: Collection<String>) {
        if (ids.isEmpty()) return
        save(ctx, all(ctx).filterNot { it.id in ids })
        if (activeId(ctx) in ids) {
            val next = all(ctx).firstOrNull()?.id.orEmpty()
            if (next.isBlank()) prefs(ctx).edit().remove(ACTIVE).apply() else select(ctx, next)
        }
    }

    fun create(ctx: Context, name: String, avatar: String, kids: Boolean, pin: String = ""): Profile {
        val p = Profile(UUID.randomUUID().toString(), name.trim(), avatar, kids, hash(pin))
        val list = all(ctx).toMutableList(); list.add(p); save(ctx, list); select(ctx, p.id)
        return p
    }

    fun delete(ctx: Context, id: String) {
        if (id.isNotBlank()) {
            val pending = (pendingDeletedCloudProfileIds(ctx) + id).distinct()
            prefs(ctx).edit().putString(DELETED_CLOUD_PROFILES, JSONArray(pending).toString()).apply()
        }
        save(ctx, all(ctx).filterNot { it.id == id })
        if (activeId(ctx) == id) prefs(ctx).edit().remove(ACTIVE).apply()
    }

    fun verifyProfilePin(profile: Profile, pin: String): Boolean = verify(profile.pinHash, pin)
    fun setAppPin(ctx: Context, pin: String) { prefs(ctx).edit().putString(APP_PIN, hash(pin)).apply() }
    fun hasAppPin(ctx: Context): Boolean = prefs(ctx).getString(APP_PIN, "").orEmpty().isNotBlank()
    fun verifyAppPin(ctx: Context, pin: String): Boolean = verify(prefs(ctx).getString(APP_PIN, "").orEmpty(), pin)

    fun kidsDailyLimitMinutes(ctx: Context, profileId: String = activeId(ctx)): Int =
        prefs(ctx).getInt(KIDS_LIMIT_PREFIX + profileId, 0).coerceIn(0, 600)

    fun setKidsDailyLimitMinutes(ctx: Context, minutes: Int, profileId: String = activeId(ctx)) {
        prefs(ctx).edit().putInt(KIDS_LIMIT_PREFIX + profileId, minutes.coerceIn(0, 600)).apply()
    }

    fun kidsMaximumAge(ctx: Context, profileId: String = activeId(ctx)): Int =
        prefs(ctx).getInt(KIDS_MAX_AGE_PREFIX + profileId, 12).coerceIn(0, 18)

    fun setKidsMaximumAge(ctx: Context, age: Int, profileId: String = activeId(ctx)) {
        prefs(ctx).edit().putInt(KIDS_MAX_AGE_PREFIX + profileId, age.coerceIn(0, 18)).apply()
    }

    fun setNotificationEnabled(ctx: Context, category: String, enabled: Boolean, profileId: String = activeId(ctx)) {
        if (category !in setOf("movies", "episodes", "favorites", "admin")) return
        prefs(ctx).edit().putBoolean("$NOTIFY_PREFIX${profileId}_$category", enabled).apply()
    }

    fun notificationEnabled(ctx: Context, category: String, profileId: String = activeId(ctx)): Boolean {
        if (category !in setOf("movies", "episodes", "favorites", "admin")) return false
        return prefs(ctx).getBoolean("$NOTIFY_PREFIX${profileId}_$category", category == "favorites")
    }

    fun kidsUsageSecondsToday(ctx: Context, profileId: String = activeId(ctx)): Int {
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val p = prefs(ctx)
        if (p.getString("${KIDS_USAGE_PREFIX}${profileId}_day", "") != day) return 0
        return p.getInt("${KIDS_USAGE_PREFIX}${profileId}_seconds", 0).coerceAtLeast(0)
    }

    /** Adds approximate foreground playback time and reports when the daily limit is reached. */
    fun recordKidsUsage(ctx: Context, seconds: Int, profileId: String = activeId(ctx)): Boolean {
        if (active(ctx)?.let { it.id == profileId && it.kids } != true) return false
        val limit = kidsDailyLimitMinutes(ctx, profileId)
        val current = kidsUsageSecondsToday(ctx, profileId)
        if (limit > 0 && current >= limit * 60) return true
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val total = current + seconds.coerceIn(0, 60)
        prefs(ctx).edit().putString("${KIDS_USAGE_PREFIX}${profileId}_day", day)
            .putInt("${KIDS_USAGE_PREFIX}${profileId}_seconds", total).apply()
        return limit > 0 && total >= limit * 60
    }

    private fun hash(value: String): String {
        if (value.isBlank()) return ""
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val spec = PBEKeySpec(value.toCharArray(), salt, 120_000, 256)
        val derived = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        spec.clearPassword()
        return Base64.encodeToString(salt, Base64.NO_WRAP) + ":" + Base64.encodeToString(derived, Base64.NO_WRAP)
    }

    private fun verify(stored: String, value: String): Boolean {
        if (stored.isBlank()) return true
        return try {
            val parts = stored.split(":", limit = 2)
            val salt = Base64.decode(parts[0], Base64.NO_WRAP)
            val expected = Base64.decode(parts[1], Base64.NO_WRAP)
            val spec = PBEKeySpec(value.toCharArray(), salt, 120_000, 256)
            val actual = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            spec.clearPassword()
            MessageDigest.isEqual(expected, actual)
        } catch (_: Exception) { false }
    }
}
