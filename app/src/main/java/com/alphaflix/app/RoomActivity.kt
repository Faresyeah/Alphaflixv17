package com.alphaflix.app

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

class RoomActivity : AppCompatActivity() {
    private var player: ExoPlayer? = null
    private lateinit var relay: RoomRelay
    @Volatile private var code = ""
    @Volatile private var clientId = ""
    @Volatile private var memberId = ""
    @Volatile private var role = "guest"
    private var name = ""
    private var since = 0L
    @Volatile private var currentRealid = ""
    @Volatile private var playRequestVersion = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val background = Executors.newFixedThreadPool(3)
    private val hostCommandInFlight = AtomicBoolean(false)
    @Volatile private var destroyed = false
    private val chatLines = mutableListOf<String>()
    private lateinit var chatAdapter: SimpleAdapter
    private lateinit var membersAdapter: SimpleAdapter

    private fun runInBackground(block: () -> Unit) {
        if (destroyed) return
        try {
            background.execute {
                if (!destroyed) block()
            }
        } catch (_: RejectedExecutionException) {
            // The Activity is shutting down; discard work that can no longer be used.
        }
    }

    private fun postToUiIfActive(block: () -> Unit) {
        if (destroyed) return
        runOnUiThread {
            if (!destroyed && !isFinishing && !isDestroyed) block()
        }
    }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (destroyed || code.isBlank() || clientId.isBlank()) return
            runInBackground {
                try {
                    val data = relay.poll(code, clientId, since)
                    if (!destroyed) {
                        if (data.has("error")) {
                            val status = data.optInt("status", 0)
                            if (status == 401 || status == 404) {
                                postToUiIfActive {
                                    Toast.makeText(this@RoomActivity, if (status == 401) "انتهت عضوية الغرفة أو تم طردك" else "انتهت الغرفة", Toast.LENGTH_LONG).show()
                                    finish()
                                }
                            } else {
                                postToUiIfActive { findViewById<TextView>(R.id.syncInfo).text = "انقطع الاتصال — يعاد المحاولة تلقائياً" }
                            }
                        } else {
                            since = data.optLong("now", System.currentTimeMillis())
                            postToUiIfActive { applyPoll(data) }
                        }
                    }
                } catch (_: Exception) {
                    postToUiIfActive { findViewById<TextView>(R.id.syncInfo).text = "انقطع الاتصال — يعاد المحاولة تلقائياً" }
                } finally {
                    if (!destroyed) {
                        handler.post {
                            if (!destroyed) handler.postDelayed(this, 900)
                        }
                    }
                }
            }
        }
    }

    private val hostSyncRunnable = object : Runnable {
        override fun run() {
            if (destroyed) return
            if (role == "host") {
                val activePlayer = player
                if (activePlayer != null && code.isNotBlank() && clientId.isNotBlank()) {
                    val state = JSONObject()
                        .put("realid", currentRealid)
                        .put("title", findViewById<TextView>(R.id.roomTitle).text.toString())
                        .put("pos", activePlayer.currentPosition / 1000.0)
                        .put("playing", activePlayer.isPlaying)
                        .put("rate", activePlayer.playbackParameters.speed.toDouble())
                        .put("ts", System.currentTimeMillis())
                    if (hostCommandInFlight.compareAndSet(false, true)) {
                        runInBackground {
                            try {
                                relay.command(code, clientId, state)
                            } catch (_: Exception) {
                            } finally {
                                hostCommandInFlight.set(false)
                            }
                        }
                    }
                }
            }
            if (!destroyed) handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_room)
        name = intent.getStringExtra("name") ?: Session.username(this)
        relay = RoomRelay(BuildConfig.ROOM_RELAY_URL)

        chatAdapter = SimpleAdapter(chatLines)
        membersAdapter = SimpleAdapter(mutableListOf())
        findViewById<RecyclerView>(R.id.chatList).apply {
            layoutManager = LinearLayoutManager(this@RoomActivity)
            adapter = chatAdapter
        }
        findViewById<RecyclerView>(R.id.members).apply {
            layoutManager = LinearLayoutManager(this@RoomActivity, LinearLayoutManager.HORIZONTAL, false)
            adapter = membersAdapter
        }

        findViewById<ImageButton>(R.id.btnClose).setOnClickListener { finish() }
        findViewById<MaterialButton>(R.id.btnSend).setOnClickListener { sendChat() }

        val mode = intent.getStringExtra("mode") ?: "join"
        runInBackground {
            try {
                val res = if (mode == "create") {
                    relay.create(name)
                } else {
                    relay.join(intent.getStringExtra("code")!!.uppercase(), name)
                }
                if (destroyed) return@runInBackground
                if (res.has("error")) {
                    postToUiIfActive {
                        Toast.makeText(this, res.optString("error"), Toast.LENGTH_LONG).show()
                        finish()
                    }
                    return@runInBackground
                }
                code = res.optString("code")
                clientId = res.optString("client_id")
                memberId = res.optString("member_id")
                role = res.optString("role", if (mode == "create") "host" else "guest")
                postToUiIfActive {
                    findViewById<TextView>(R.id.roomCode).text = code
                    findViewById<TextView>(R.id.roomTitle).text =
                        if (role == "host") "غرفة (مضيف)" else "غرفة (مشاهد)"
                    Toast.makeText(this, "الكود: $code", Toast.LENGTH_LONG).show()
                }

                // Host may start with content.
                val rid = intent.getStringExtra("realid").orEmpty()
                if (role == "host" && rid.isNotEmpty()) {
                    currentRealid = rid
                    postToUiIfActive { playRealid(rid) }
                    val state = JSONObject()
                        .put("realid", rid)
                        .put("title", intent.getStringExtra("title") ?: "")
                        .put("pos", 0)
                        .put("playing", true)
                        .put("rate", 1.0)
                        .put("ts", System.currentTimeMillis())
                    runInBackground {
                        try {
                            relay.command(code, clientId, state)
                        } catch (_: Exception) {
                        }
                    }
                }
                if (!destroyed) {
                    handler.post {
                        if (!destroyed) {
                            handler.post(pollRunnable)
                            handler.post(hostSyncRunnable)
                        }
                    }
                }
            } catch (e: Exception) {
                postToUiIfActive {
                    Toast.makeText(
                        this,
                        "تعذر الاتصال بسيرفر الغرف. انشر worker/room-durable.js واضبط ROOM_RELAY_URL\n${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                    finish()
                }
            }
        }
    }

    private fun applyPoll(data: JSONObject) {
        if (destroyed || isFinishing || isDestroyed) return
        val members = data.optJSONArray("members")
        if (members != null) {
            val labels = mutableListOf<String>()
            var ownRole: String? = null
            for (i in 0 until members.length()) {
                val member = runCatching { members.getJSONObject(i) }.getOrNull() ?: continue
                labels.add(member.optString("name") + if (member.optString("role") == "host") " 👑" else "")
                if (memberId.isNotBlank() && member.optString("member_id") == memberId) {
                    ownRole = if (member.optString("role") == "host") "host" else "guest"
                }
            }
            membersAdapter.setItems(labels)
            if (ownRole != null && ownRole != role) {
                role = ownRole!!
                findViewById<TextView>(R.id.roomTitle).text = if (role == "host") "غرفة (مضيف)" else "غرفة (مشاهد)"
                findViewById<TextView>(R.id.syncInfo).text = if (role == "host") "أصبحت مضيف الغرفة" else "تم نقل الاستضافة"
            }
        }
        val chats = data.optJSONArray("chat")
        if (chats != null) {
            val lines = mutableListOf<String>()
            for (i in 0 until chats.length()) {
                val chat = runCatching { chats.getJSONObject(i) }.getOrNull() ?: continue
                lines.add("${chat.optString("name")}: ${chat.optString("text")}")
            }
            if (lines != chatLines) {
                chatLines.clear()
                chatLines.addAll(lines)
                chatAdapter.notifyDataSetChanged()
                if (chatLines.isNotEmpty()) {
                    findViewById<RecyclerView>(R.id.chatList).scrollToPosition(chatLines.size - 1)
                }
            }
        }
        val video = data.optJSONObject("video") ?: return
        if (role == "host") return
        val rid = video.optString("realid")
        if (rid.isNotEmpty() && rid != currentRealid) {
            currentRealid = rid
            playRealid(rid)
        }
        val activePlayer = player ?: return
        val targetSec = video.optDouble("pos", 0.0)
        val sentAt = video.optLong("ts", System.currentTimeMillis())
        val elapsedSec = ((System.currentTimeMillis() - sentAt).coerceAtLeast(0L) / 1000.0)
            .coerceAtMost(5.0)
        val adjustedSec = if (video.optBoolean("playing", true)) targetSec + elapsedSec else targetSec
        val targetMs = (adjustedSec * 1000).toLong()
        val drift = targetMs - activePlayer.currentPosition
        // Avoid constant seeks for normal network jitter; correct only visible drift.
        if (abs(drift) > 1_800) activePlayer.seekTo(targetMs.coerceAtLeast(0))
        val shouldPlay = video.optBoolean("playing", true)
        if (shouldPlay && !activePlayer.isPlaying) activePlayer.play()
        if (!shouldPlay && activePlayer.isPlaying) activePlayer.pause()
        val rate = video.optDouble("rate", 1.0).toFloat()
        if (abs(activePlayer.playbackParameters.speed - rate) > 0.05f) {
            activePlayer.setPlaybackSpeed(rate)
        }
        findViewById<TextView>(R.id.syncInfo).text =
            "مزامنة · انحراف ${drift}ms · ${if (shouldPlay) "▶" else "⏸"}"
    }

    private fun releasePlayer() {
        val oldPlayer = player
        player = null
        if (oldPlayer != null) {
            findViewById<PlayerView>(R.id.playerView).player = null
            oldPlayer.release()
        }
    }

    private fun playRealid(rid: String) {
        if (destroyed || isFinishing || isDestroyed || rid != currentRealid) return
        val requestVersion = ++playRequestVersion
        runInBackground {
            try {
                if (ProfileStore.isActiveKids(this)) {
                    val catalog = ApiClient.get(mapOf("action" to "posts", "id" to rid))
                    val items = catalog.optJSONArray("posts") ?: org.json.JSONArray()
                    val content = items.optJSONObject(0)
                    if (content == null || !KidsContentPolicy.isAllowed(this, content)) {
                        postToUiIfActive {
                            Toast.makeText(this, "هذا المحتوى غير مسموح به في ملف الأطفال أو لا يحمل تصنيفاً معروفاً", Toast.LENGTH_LONG).show()
                        }
                        return@runInBackground
                    }
                }
                val (url, ua) = ApiClient.streamUrl(rid)
                if (destroyed || requestVersion != playRequestVersion || rid != currentRealid || url.isBlank()) return@runInBackground
                postToUiIfActive {
                    if (requestVersion != playRequestVersion || rid != currentRealid) return@postToUiIfActive
                    releasePlayer()
                    val view = findViewById<PlayerView>(R.id.playerView)
                    val factory = DefaultHttpDataSource.Factory()
                        .setUserAgent(ua.ifBlank { "okhttp/4.12.0" })
                        .setDefaultRequestProperties(mapOf("Referer" to "https://wecima.bar/"))
                    val createdPlayer = try {
                        ExoPlayer.Builder(this).build()
                    } catch (e: Exception) {
                        Toast.makeText(this, "تعذر تشغيل الفيديو: ${e.message}", Toast.LENGTH_LONG).show()
                        return@postToUiIfActive
                    }
                    try {
                        val item = MediaItem.fromUri(url)
                        val source = if (url.contains(".m3u8", true)) {
                            HlsMediaSource.Factory(factory).createMediaSource(item)
                        } else {
                            ProgressiveMediaSource.Factory(factory).createMediaSource(item)
                        }
                        createdPlayer.setMediaSource(source)
                        createdPlayer.prepare()
                        createdPlayer.playWhenReady = role == "host"
                        view.player = createdPlayer
                    } catch (e: Exception) {
                        view.player = null
                        createdPlayer.release()
                        Toast.makeText(this, "تعذر تشغيل الفيديو: ${e.message}", Toast.LENGTH_LONG).show()
                        return@postToUiIfActive
                    }
                    player = createdPlayer
                }
            } catch (_: Exception) {
                // A failed or canceled lookup must not update a destroyed Activity.
            }
        }
    }

    private fun sendChat() {
        if (destroyed || code.isBlank() || clientId.isBlank()) return
        val input = findViewById<EditText>(R.id.chatInput)
        val text = input.text.toString().trim()
        if (text.isEmpty()) return
        input.setText("")
        runInBackground {
            try {
                relay.chat(code, clientId, name, text)
            } catch (_: Exception) {
            }
        }
    }

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacksAndMessages(null)
        if (::relay.isInitialized && code.isNotBlank() && clientId.isNotBlank()) {
            // Queue leave before shutting down the Activity executor; relay delivery is best-effort.
            relay.leaveAsync(code, clientId)
        }
        background.shutdownNow()
        if (::relay.isInitialized) relay.cancelAll()
        releasePlayer()
        super.onDestroy()
    }

    class SimpleAdapter(private val items: MutableList<String>) :
        RecyclerView.Adapter<SimpleAdapter.VH>() {
        class VH(val tv: TextView) : RecyclerView.ViewHolder(tv)
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val tv = TextView(parent.context).apply {
                setPadding(16, 10, 16, 10)
                setTextColor(0xFFF0F4F8.toInt())
                textSize = 13f
            }
            return VH(tv)
        }
        override fun getItemCount() = items.size
        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.tv.text = items[position]
        }
        fun setItems(newItems: List<String>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }
    }
}
