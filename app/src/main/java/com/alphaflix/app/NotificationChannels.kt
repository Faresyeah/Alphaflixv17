package com.alphaflix.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

object NotificationChannels {
    const val NEW_EPISODES = "alphaflix_new_episodes"

    fun create(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            manager.createNotificationChannel(
                NotificationChannel(NEW_EPISODES, "الحلقات والإضافات الجديدة", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "تنبيهات الحلقات الجديدة وإضافات المكتبة"
                }
            )
        }
    }

    fun showRelease(context: Context, title: String, body: String, contentId: String = "", contentType: String = "", deepLink: String = "") {
        create(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val open = android.content.Intent(context, MainActivity::class.java).apply {
            flags = android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
            val parsedLink = runCatching { android.net.Uri.parse(deepLink) }.getOrNull()
            val validContentLink = parsedLink?.takeIf {
                it.scheme == "alphaflix" && it.host == "content" && it.pathSegments.size == 1 &&
                    (contentId.isBlank() || it.pathSegments[0] == contentId)
            }
            val validHomeLink = parsedLink?.takeIf { it.scheme == "alphaflix" && it.host == "home" && it.pathSegments.isEmpty() }
            val destination = validContentLink ?: validHomeLink ?: if (contentId.isNotBlank())
                android.net.Uri.Builder().scheme("alphaflix").authority("content").appendPath(contentId.take(200)).build()
            else android.net.Uri.Builder().scheme("alphaflix").authority("home").build()
            val resolvedContentId = contentId.ifBlank { destination.pathSegments.firstOrNull().orEmpty() }
            data = destination
            putExtra("notification_content_id", resolvedContentId)
            putExtra("notification_content_type", contentType)
        }
        val pending = android.app.PendingIntent.getActivity(context, contentId.hashCode(), open,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        val notification = androidx.core.app.NotificationCompat.Builder(context, NEW_EPISODES)
            .setSmallIcon(R.drawable.ic_logo_a).setContentTitle(title).setContentText(body)
            .setContentIntent(pending).setAutoCancel(true)
            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_DEFAULT).build()
        try {
            manager.notify((System.currentTimeMillis() % Int.MAX_VALUE).toInt(), notification)
            val prefs = context.getSharedPreferences("alphaflix_notifications_v1", Context.MODE_PRIVATE)
            val key = "history_${ProfileStore.activeId(context)}"
            val history = runCatching { JSONArray(prefs.getString(key, "[]")) }.getOrDefault(JSONArray())
            val updated = JSONArray().put(JSONObject().put("type", contentType.ifBlank { "episodes" })
                .put("text", "$title — $body").put("itemId", contentId).put("ts", System.currentTimeMillis()))
            for (i in 0 until minOf(history.length(), 49)) history.optJSONObject(i)?.let(updated::put)
            prefs.edit().putString(key, updated.toString()).apply()
        } catch (_: SecurityException) {
            // Permission can be revoked after the check above.
        }
    }

    fun history(context: Context): String {
        val key = "history_${ProfileStore.activeId(context)}"
        return context.getSharedPreferences("alphaflix_notifications_v1", Context.MODE_PRIVATE)
            .getString(key, "[]") ?: "[]"
    }

    fun clearHistory(context: Context) {
        val key = "history_${ProfileStore.activeId(context)}"
        context.getSharedPreferences("alphaflix_notifications_v1", Context.MODE_PRIVATE)
            .edit().remove(key).apply()
    }
}
