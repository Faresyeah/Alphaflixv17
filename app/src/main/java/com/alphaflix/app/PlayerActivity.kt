package com.alphaflix.app

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import com.google.android.material.button.MaterialButton
import org.json.JSONArray
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

@UnstableApi
class PlayerActivity : AppCompatActivity() {
    private var player: ExoPlayer? = null
    private lateinit var realid: String
    private lateinit var title: String
    private lateinit var episode: String
    private lateinit var progressKey: String
    private var progressListener: Player.Listener? = null
    private val handler = Handler(Looper.getMainLooper())
    private val background = Executors.newSingleThreadExecutor()
    @Volatile private var destroyed = false
    @Volatile private var completed = false
    private var lastCloudSave = 0L
    private var autoNextEnabled = false
    private val cloudSaveRunnable = object : Runnable {
        override fun run() {
            if (destroyed) return
            if (ProfileStore.isActiveKids(this@PlayerActivity) && player?.isPlaying == true) {
                if (ProfileStore.recordKidsUsage(this@PlayerActivity, 10)) {
                    player?.pause()
                    Toast.makeText(this@PlayerActivity, "تم بلوغ حد المشاهدة اليومي لهذا الملف", Toast.LENGTH_LONG).show()
                }
            }
            saveProgress()
            if (!destroyed) handler.postDelayed(this, 10_000)
        }
    }
    private val prefs by lazy { getSharedPreferences("alphaflix_playback_v1", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        realid = intent.getStringExtra("realid").orEmpty()
        title = intent.getStringExtra("title").orEmpty()
        episode = intent.getStringExtra("ep").orEmpty()
        autoNextEnabled = intent.getBooleanExtra("auto_next_enabled", false)
        progressKey = "${ProfileStore.activeId(this)}:$realid:$episode"
        findViewById<TextView>(R.id.title).text = title
        findViewById<TextView>(R.id.subtitle).text = episode
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }
        findViewById<MaterialButton>(R.id.btnWatchParty).setOnClickListener {
            startActivity(Intent(this, RoomActivity::class.java)
                .putExtra("mode", "create").putExtra("name", Session.username(this))
                .putExtra("realid", realid).putExtra("title", title).putExtra("ep", episode))
        }
        findViewById<MaterialButton>(R.id.btnPip).setOnClickListener { enterPipIfSupported() }
        loadAndPlay()
        handler.postDelayed(cloudSaveRunnable, 10_000)
    }

    private fun executeInBackground(block: () -> Unit) {
        try {
            background.execute { block() }
        } catch (_: RejectedExecutionException) {
            // The Activity is shutting down; no further work should be queued.
        }
    }

    private fun postToUiIfActive(block: () -> Unit) {
        if (destroyed) return
        runOnUiThread {
            if (!destroyed && !isFinishing && !isDestroyed) block()
        }
    }

    private fun loadAndPlay() {
        val offlineUri = intent.getStringExtra("offline_uri").orEmpty()
        if (offlineUri.isNotBlank()) {
            startExo(offlineUri, "", 0L, "")
            return
        }
        executeInBackground {
            try {
                var remotePosition = 0L
                var remoteUpdatedAt = ""
                if (Session.isLoggedIn(this) && !destroyed) {
                    runCatching {
                        val token = SupabaseClient.ensureSession(this)
                        if (destroyed) return@runCatching
                        val userId = CloudDataSync.currentUserId(token)
                        val cloud = CloudDataSync.fetchProgress(
                            userId,
                            ProfileStore.activeId(this),
                            "$realid:$episode".take(240),
                            token
                        )
                        if (cloud != null && !destroyed) {
                            remotePosition = cloud.optLong("position_ms", 0L)
                            remoteUpdatedAt = cloud.optString("updated_at")
                        }
                    }
                }
                if (destroyed) return@executeInBackground
                if (ProfileStore.isActiveKids(this)) {
                    val catalog = ApiClient.get(mapOf("action" to "posts", "id" to realid))
                    val items = catalog.optJSONArray("posts") ?: JSONArray()
                    val content = items.optJSONObject(0)
                    if (content == null || !KidsContentPolicy.isAllowed(this, content)) {
                        postToUiIfActive {
                            Toast.makeText(this, "هذا المحتوى غير مسموح به في ملف الأطفال أو لا يحمل تصنيفاً معروفاً", Toast.LENGTH_LONG).show()
                            finish()
                        }
                        return@executeInBackground
                    }
                }
                val (url, ua) = ApiClient.streamUrl(realid)
                if (destroyed) return@executeInBackground
                if (url.isBlank()) {
                    postToUiIfActive {
                        Toast.makeText(this, "لا يوجد رابط بث", Toast.LENGTH_LONG).show()
                        finish()
                    }
                    return@executeInBackground
                }
                postToUiIfActive { startExo(url, ua, remotePosition, remoteUpdatedAt) }
            } catch (e: Exception) {
                postToUiIfActive {
                    Toast.makeText(this, "خطأ في تشغيل الفيديو: ${e.message}", Toast.LENGTH_LONG).show()
                    finish()
                }
            }
        }
    }

    private fun startExo(url: String, ua: String, remotePosition: Long, remoteUpdatedAt: String) {
        if (destroyed || isFinishing || isDestroyed) return
        val view = findViewById<PlayerView>(R.id.playerView)
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(ua.ifBlank { "okhttp/4.12.0" })
            .setDefaultRequestProperties(mapOf("Referer" to "https://wecima.bar/"))
            .setAllowCrossProtocolRedirects(true)
        val factory = DefaultDataSource.Factory(this, httpFactory)

        val builder = MediaItem.Builder().setUri(url)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setDisplayTitle(episode.ifBlank { title }).build())
        val subtitleUrl = intent.getStringExtra("subtitle_url").orEmpty()
        if (subtitleUrl.isNotBlank()) {
            val mime = intent.getStringExtra("subtitle_mime").orEmpty().ifBlank {
                if (subtitleUrl.substringBefore('?').endsWith(".vtt", true)) MimeTypes.TEXT_VTT else MimeTypes.APPLICATION_SUBRIP
            }
            builder.setSubtitleConfigurations(listOf(
                MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(subtitleUrl))
                    .setMimeType(mime).setLanguage(intent.getStringExtra("subtitle_lang") ?: "und")
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
            ))
        }
        val item = builder.build()
        val createdPlayer = try {
            ExoPlayer.Builder(this).build()
        } catch (e: Exception) {
            Toast.makeText(this, "خطأ في تشغيل الفيديو: ${e.message}", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        try {
            view.player = createdPlayer
            player = createdPlayer
                    createdPlayer.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (!destroyed && playbackState == Player.STATE_ENDED) {
                        markProgressCompleted()
                        if (autoNextEnabled) playNextIfAvailable()
                        else Toast.makeText(this@PlayerActivity, "انتهى العرض — فعّل Auto Next للانتقال تلقائياً", Toast.LENGTH_LONG).show()
                    }
                }
            }.also { progressListener = it })
            val source = if (url.contains(".m3u8", true))
                HlsMediaSource.Factory(factory).createMediaSource(item)
            else ProgressiveMediaSource.Factory(factory).createMediaSource(item)
            createdPlayer.setMediaSource(source)
            createdPlayer.prepare()
            val localSaved = prefs.getLong(progressKey, 0L)
            val localUpdated = prefs.getLong("${progressKey}:updated", 0L)
            val parsedRemoteUpdated = runCatching { java.time.Instant.parse(remoteUpdatedAt).toEpochMilli() }.getOrDefault(0L)
            // Choose the most recently updated device, not the largest playback position.
            val saved = if (intent.getBooleanExtra("force_start", false)) {
                intent.getLongExtra("start_at_ms", 0L).coerceAtLeast(0L)
            } else if (parsedRemoteUpdated > localUpdated) remotePosition else localSaved
            if (saved > 5_000L) createdPlayer.seekTo(saved)
            createdPlayer.playWhenReady = true
        } catch (e: Exception) {
            if (player === createdPlayer) player = null
            progressListener?.let(createdPlayer::removeListener)
            progressListener = null
            view.player = null
            createdPlayer.release()
            if (!destroyed && !isFinishing) {
                Toast.makeText(this, "خطأ في تشغيل الفيديو: ${e.message}", Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    private fun saveProgress(forceCloud: Boolean = false) {
        if (destroyed || completed || realid.startsWith("offline:")) return
        val p = player ?: return
        val position = p.currentPosition
        val duration = p.duration
        if (p.playbackState == Player.STATE_ENDED || (duration > 0 && position >= duration - 15_000)) {
            markProgressCompleted()
            return
        }
        val localNow = System.currentTimeMillis()
        if (position > 0) prefs.edit().putLong(progressKey, position).putLong("${progressKey}:updated", localNow).apply()
        val now = System.currentTimeMillis()
        if ((forceCloud || now - lastCloudSave >= 8_000) && position > 0 && Session.isLoggedIn(this)) {
            lastCloudSave = now
            val profileId = ProfileStore.activeId(this)
            val contentId = "$realid:$episode".take(240)
            executeInBackground {
                runCatching {
                    val freshToken = SupabaseClient.ensureSession(this)
                    val userId = CloudDataSync.currentUserId(freshToken)
                    CloudDataSync.saveProgress(
                        userId, profileId, contentId, contentType(), title,
                        intent.getStringExtra("thumb"), position, duration.coerceAtLeast(0L), freshToken
                    )
                }
            }
        }
    }

    private fun contentType(): String = intent.getStringExtra("content_type")
        ?.takeIf { it == "movie" || it == "episode" || it == "series" }
        ?: if (episode.isBlank()) "movie" else "episode"

    private fun markProgressCompleted() {
        if (completed || realid.startsWith("offline:")) return
        completed = true
        prefs.edit().remove(progressKey).remove("${progressKey}:updated").apply()
        if (!Session.isLoggedIn(this)) return
        val profileId = ProfileStore.activeId(this)
        val contentId = "$realid:$episode".take(240)
        val type = contentType()
        val poster = intent.getStringExtra("thumb")
        executeInBackground {
            runCatching {
                val freshToken = SupabaseClient.ensureSession(this)
                val userId = CloudDataSync.currentUserId(freshToken)
                CloudDataSync.deleteProgress(userId, profileId, contentId, type, title, poster, freshToken)
            }
        }
    }

    private fun playNextIfAvailable() {
        if (destroyed || isFinishing) return
        val queue = runCatching { JSONArray(intent.getStringExtra("episode_queue").orEmpty()) }.getOrDefault(JSONArray())
        val nextEpisode = queue.optJSONObject(0)
        val nextId = nextEpisode?.optString("realid").orEmpty()
        if (nextId.isBlank()) {
            saveProgress()
            Toast.makeText(this, "انتهت الحلقة", Toast.LENGTH_SHORT).show()
            return
        }
        saveProgress()
        val remaining = JSONArray()
        for (i in 1 until queue.length()) queue.optJSONObject(i)?.let(remaining::put)
        val next = Intent(this, PlayerActivity::class.java)
            .putExtra("realid", nextId)
            .putExtra("title", nextEpisode.optString("title", title))
            .putExtra("ep", nextEpisode.optString("ep"))
            .putExtra("thumb", nextEpisode.optString("thumb"))
            .putExtra("content_type", if (nextEpisode.optString("ep").isBlank()) "movie" else "episode")
            .putExtra("auto_next_enabled", autoNextEnabled)
            .putExtra("episode_queue", remaining.toString())
        startActivity(next)
        finish()
    }

    private fun enterPipIfSupported() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
            !packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            Toast.makeText(this, "PiP غير مدعوم على هذا الجهاز", Toast.LENGTH_SHORT).show()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val params = PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()
                enterPictureInPictureMode(params)
            } catch (_: Exception) {
                Toast.makeText(this, "تعذر تفعيل PiP", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // PiP is user-initiated through the visible control to avoid unexpectedly shrinking playback.
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (!destroyed && !isDestroyed) {
            findViewById<android.view.View>(R.id.playerTopBar).visibility =
                if (isInPictureInPictureMode) android.view.View.GONE else android.view.View.VISIBLE
        }
    }

    override fun onPause() {
        saveProgress(forceCloud = true)
        super.onPause()
    }

    override fun onStop() {
        saveProgress(forceCloud = true)
        if (!isInPictureInPictureMode) player?.pause()
        super.onStop()
    }

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacksAndMessages(null)
        // Let progress/tombstone requests queued by onPause/onStop finish before releasing the executor.
        background.shutdown()
        val view = findViewById<PlayerView>(R.id.playerView)
        view.player = null
        progressListener?.let { listener -> player?.removeListener(listener) }
        progressListener = null
        player?.release()
        player = null
        super.onDestroy()
    }
}
