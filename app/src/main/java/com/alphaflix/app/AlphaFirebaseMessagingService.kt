package com.alphaflix.app

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

class AlphaFirebaseMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        CloudSyncClient.registerPushTokenWhenReady(this, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val targetProfile = message.data["profile_id"].orEmpty()
        val activeProfile = ProfileStore.activeId(this)
        if (targetProfile.isNotBlank() && targetProfile != activeProfile) return
        val contentType = message.data["content_type"].orEmpty().lowercase()
        val inferredCategory = when {
            contentType.contains("admin") || contentType.contains("announcement") -> "admin"
            contentType.contains("favorite") -> "favorites"
            contentType.contains("movie") || contentType.contains("film") -> "movies"
            else -> "episodes"
        }
        val category = message.data["category"]?.takeIf { it in setOf("movies", "episodes", "favorites", "admin") } ?: inferredCategory
        if (!ProfileStore.notificationEnabled(this, category, activeProfile)) return
        NotificationChannels.showRelease(
            this,
            message.notification?.title ?: message.data["title"] ?: "حلقة جديدة",
            message.notification?.body ?: message.data["body"] ?: "تمت إضافة حلقة جديدة إلى AlphaFlix",
            message.data["content_id"].orEmpty(),
            contentType,
            message.data["deep_link"].orEmpty()
        )
    }
}
