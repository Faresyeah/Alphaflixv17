package com.alphaflix.app

import android.content.Context
import org.json.JSONObject

/** Fail-closed local maturity filter. A verified provider rating is still required for production safety. */
object KidsContentPolicy {
    fun isAllowed(context: Context, item: JSONObject): Boolean {
        if (!ProfileStore.isActiveKids(context)) return true
        val meta = item.optJSONObject("meta") ?: JSONObject()
        val rating = listOf(
            item.optString("content_rating"), item.optString("age_rating"),
            item.optString("certification"), meta.optString("content_rating"),
            meta.optString("age_rating"), meta.optString("certification"), meta.optString("mpaa")
        ).filter { it.isNotBlank() && it != "null" }.joinToString(" ")
            .uppercase().replace("RATED", "").replace(" ", "")
        if (rating.isBlank()) return false
        val age = when {
            rating.contains("NC-17") || rating.contains("18+") || rating == "18" -> 18
            rating.contains("MA15+") -> 15
            rating.contains("TV-MA") || rating == "R" -> 17
            rating.contains("TV-14") -> 14
            rating.contains("PG-13") -> 13
            rating.contains("TV-PG") || rating == "PG" -> 10
            rating.contains("TV-Y7") -> 7
            rating.contains("TV-Y") || rating.contains("TV-G") || rating == "G" || rating == "U" -> 0
            else -> Regex("(?:^|\\D)(\\d{1,2})\\+?(?:$|\\D)").find(rating)
                ?.groupValues?.getOrNull(1)?.toIntOrNull()
        } ?: return false
        if (age > ProfileStore.kidsMaximumAge(context)) return false
        val genres = item.optJSONArray("genres")?.let { arr ->
            (0 until arr.length()).joinToString(" ") { arr.optString(it) }
        }.orEmpty()
        val text = (item.optString("title") + " " + genres + " " + meta.toString()).lowercase()
        val restricted = listOf("adult", "xxx", "18+", "للكبار فقط", "إباحي", "اباحي", "جنس", "جنسي")
        return restricted.none(text::contains)
    }
}
