package com.alphaflix.app

import android.annotation.SuppressLint
import android.content.Intent
import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.floatingactionbutton.FloatingActionButton

class MainActivity : AppCompatActivity() {
    private lateinit var webView: WebView
    private var shouldLockOnResume = false
    private var lockDialogShowing = false
    private var appContentLoaded = false
    private var webPageReady = false
    private var notificationDispatchInFlight = false
    private var notificationRetryCount = 0
    private var appUnlocked = false
    private var pendingJoinIntent: Intent? = null
    private var pendingNotificationContentId: String = ""
    private var pendingNotificationContentType: String = ""

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        captureNotificationIntent(intent)
        if (!Session.isLoggedIn(this)) {
            val login = Intent(this, LoginActivity::class.java)
                .putExtra("notification_content_id", pendingNotificationContentId)
                .putExtra("notification_content_type", pendingNotificationContentType)
            intent.data?.let(login::setData)
            startActivity(login); finish(); return
        }
        if (ProfileStore.all(this).isEmpty()) ProfileStore.create(this, Session.username(this).ifBlank { "المستخدم" }, "🎬", false)
        setContentView(R.layout.activity_main)
        NotificationChannels.create(this)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1601)
        }
        val progress = findViewById<ProgressBar>(R.id.progress)
        webView = findViewById(R.id.webView)
        webView.setBackgroundColor(Color.parseColor("#070B10"))
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.settings.mediaPlaybackRequiresUserGesture = false
        webView.settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        // Android assets require file access; do not let file-origin pages read other files or origins.
        webView.settings.allowFileAccess = true
        webView.settings.allowContentAccess = false
        webView.settings.allowFileAccessFromFileURLs = false
        webView.settings.allowUniversalAccessFromFileURLs = false
        webView.settings.userAgentString = webView.settings.userAgentString + " AlphaFlix/17"
        webView.addJavascriptInterface(AlphaBridge(this), "AlphaBridge")
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: android.webkit.WebResourceRequest): Boolean {
                val uri = request.url
                if (isTrustedLocalUrl(uri)) return false
                // Only top-level web links are handed to the system browser; other schemes and
                // non-local frame navigations are blocked rather than loaded with the JS bridge.
                if (request.isForMainFrame && isExternalWebUrl(uri)) openExternalUrl(uri)
                return true
            }

            @Suppress("DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                val uri = Uri.parse(url.orEmpty())
                if (isTrustedLocalUrl(uri)) return false
                if (isExternalWebUrl(uri)) openExternalUrl(uri)
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                progress.visibility = View.GONE
                webPageReady = isTrustedLocalUrl(Uri.parse(url.orEmpty()))
                webView.evaluateJavascript("(function(){try{var w=document.getElementById('welcomeView');if(w)w.style.display='none';var m=document.getElementById('mainApp');if(m)m.style.display='block';if(typeof enterApp==='function')enterApp(true);if(typeof syncCloudAccountData==='function')setTimeout(function(){syncCloudAccountData(false);},900);}catch(e){}})();", null)
                consumePendingNotification()
            }
        }
        webView.webChromeClient = WebChromeClient()
        val hasAppPin = ProfileStore.hasAppPin(this)
        if (hasAppPin) {
            pendingJoinIntent = intent
            webView.visibility = View.INVISIBLE
            webView.post { showAppLock() }
        } else {
            showAppContent()
        }
        findViewById<FloatingActionButton>(R.id.fabSettings).setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        findViewById<FloatingActionButton>(R.id.fabSettings).setOnLongClickListener { showProfiles(); true }
        findViewById<FloatingActionButton>(R.id.fabRoom).setOnClickListener { showRoomDialog() }
        if (!hasAppPin) handleJoin(intent)
    }

    override fun onStop() {
        super.onStop()
        shouldLockOnResume = ProfileStore.hasAppPin(this)
        if (shouldLockOnResume && ::webView.isInitialized) {
            appUnlocked = false
            webView.visibility = View.INVISIBLE
        }
    }

    override fun onResume() {
        super.onResume()
        if (shouldLockOnResume) {
            shouldLockOnResume = false
            if (ProfileStore.hasAppPin(this)) showAppLock() else {
                showAppContent()
                consumePendingJoin()
                consumePendingNotification()
            }
        }
    }

    private fun showAppContent() {
        if (isFinishing || !::webView.isInitialized) return
        appUnlocked = true
        webView.visibility = View.VISIBLE
        if (!appContentLoaded) {
            appContentLoaded = true
            webPageReady = false
            webView.loadUrl("file:///android_asset/www/index.html")
        }
    }

    private fun isTrustedLocalUrl(uri: Uri): Boolean {
        if (uri.scheme != "file" || !uri.authority.isNullOrEmpty()) return false
        val segments = uri.pathSegments
        return segments.size >= 3 && segments[0] == "android_asset" && segments[1] == "www" &&
            segments.none { it == "." || it == ".." }
    }

    private fun isExternalWebUrl(uri: Uri): Boolean =
        (uri.scheme == "http" || uri.scheme == "https") && !uri.host.isNullOrBlank()

    private fun openExternalUrl(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Exception) {
            Toast.makeText(this, "تعذر فتح الرابط", Toast.LENGTH_SHORT).show()
        }
    }

    private fun pinInput(hintText: String) = EditText(this).apply {
        hint = hintText
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        setPadding(40, 28, 40, 28)
    }

    private fun showAppLock() {
        if (lockDialogShowing || isFinishing) return
        lockDialogShowing = true
        val input = pinInput("رمز قفل التطبيق")
        val dialog = AlertDialog.Builder(this).setTitle("AlphaFlix مقفل").setMessage("أدخل رمز PIN للمتابعة")
            .setView(input).setCancelable(false).setPositiveButton("فتح", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (ProfileStore.verifyAppPin(this, input.text.toString())) {
                    lockDialogShowing = false
                    dialog.dismiss()
                    showAppContent()
                    consumePendingJoin()
                    consumePendingNotification()
                }
                else { input.error = "رمز غير صحيح"; input.text?.clear() }
            }
        }
        dialog.show()
    }

    private fun showProfiles() {
        val profiles = ProfileStore.all(this)
        val labels = (profiles.map { "${it.avatar}  ${it.name}${if (it.kids) " · أطفال" else ""}" } + listOf("＋ إضافة ملف شخصي", "حذف ملف شخصي", "⚙ إعداد قفل التطبيق")).toTypedArray()
        AlertDialog.Builder(this).setTitle("من يشاهد الآن؟").setItems(labels) { _, which ->
            when {
                which < profiles.size -> verifyAndSelectProfile(profiles[which])
                which == profiles.size -> createProfileDialog()
                which == profiles.size + 1 -> deleteProfileDialog()
                else -> setAppPinDialog()
            }
        }.setNegativeButton("إغلاق", null).show()
    }

    fun showProfileManagerFromWeb() {
        runOnUiThread { if (!isFinishing) showProfiles() }
    }

    fun reloadActiveProfileFromBridge() {
        runOnUiThread { if (!isFinishing && ::webView.isInitialized) webView.reload() }
    }

    private fun verifyAndSelectProfile(profile: ProfileStore.Profile) {
        if (ProfileStore.isActiveKids(this) && !profile.kids) {
            if (!ProfileStore.hasAppPin(this)) {
                AlertDialog.Builder(this).setTitle("حماية وضع الأطفال")
                    .setMessage("أنشئ PIN للأهل قبل الخروج من ملف الأطفال.")
                    .setPositiveButton("إعداد PIN") { _, _ -> setAppPinDialog() }
                    .setNegativeButton("إلغاء", null).show()
                return
            }
            val parentPin = pinInput("PIN الأهل للخروج من وضع الأطفال")
            AlertDialog.Builder(this).setTitle("الخروج من وضع الأطفال").setView(parentPin)
                .setPositiveButton("متابعة") { _, _ ->
                    if (ProfileStore.verifyAppPin(this, parentPin.text.toString())) {
                        selectProfileAfterPin(profile)
                    } else Toast.makeText(this, "PIN الأهل غير صحيح", Toast.LENGTH_SHORT).show()
                }.setNegativeButton("إلغاء", null).show()
            return
        }
        selectProfileAfterPin(profile)
    }

    private fun selectProfileAfterPin(profile: ProfileStore.Profile) {
        if (profile.pinHash.isBlank()) { ProfileStore.select(this, profile.id); webView.reload(); return }
        val pin = pinInput("PIN الملف الشخصي")
        AlertDialog.Builder(this).setTitle(profile.name).setView(pin).setPositiveButton("دخول") { _, _ ->
            if (ProfileStore.verifyProfilePin(profile, pin.text.toString())) { ProfileStore.select(this, profile.id); webView.reload() }
            else Toast.makeText(this, "PIN غير صحيح", Toast.LENGTH_SHORT).show()
        }.setNegativeButton("إلغاء", null).show()
    }

    private fun createProfileDialog() {
        val name = EditText(this).apply { hint = "اسم الملف الشخصي" }
        val pin = pinInput("PIN اختياري (4 أرقام أو أكثر)")
        val kids = CheckBox(this).apply { text = "ملف أطفال" }
        val avatar = Spinner(this)
        val avatarChoices = listOf("🎬", "🍿", "🚀", "🐼", "🦊", "🐯", "🧸", "🐸")
        avatar.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, avatarChoices)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 12, 40, 4); addView(name); addView(avatar); addView(pin); addView(kids) }
        AlertDialog.Builder(this).setTitle("إضافة ملف شخصي").setView(box).setPositiveButton("إنشاء") { _, _ ->
            val n = name.text.toString().trim(); val code = pin.text.toString()
            if (kids.isChecked && !ProfileStore.hasAppPin(this)) Toast.makeText(this, "اضبط PIN الأهل أولاً من إدارة الملفات الشخصية", Toast.LENGTH_LONG).show()
            else if (n.length < 2 || (code.isNotBlank() && code.length < 4)) Toast.makeText(this, "تحقق من الاسم أو PIN", Toast.LENGTH_SHORT).show()
            else { ProfileStore.create(this, n, avatar.selectedItem?.toString() ?: "🎬", kids.isChecked, code); webView.reload() }
        }.setNegativeButton("إلغاء", null).show()
    }

    private fun deleteProfileDialog() {
        val profiles = ProfileStore.all(this)
        if (profiles.isEmpty()) return
        AlertDialog.Builder(this).setTitle("اختر الملف المراد حذفه").setItems(profiles.map { "${it.avatar} ${it.name}" }.toTypedArray()) { _, which ->
            val selected = profiles[which]
            AlertDialog.Builder(this).setTitle("حذف ${selected.name}؟").setMessage("سيتم حذف الملف وبياناته المحلية.")
                .setPositiveButton("حذف") { _, _ ->
                    ProfileStore.delete(this, selected.id)
                    val remaining = ProfileStore.all(this)
                    if (ProfileStore.active(this) == null && remaining.isNotEmpty()) ProfileStore.select(this, remaining.first().id)
                    if (remaining.isEmpty()) ProfileStore.create(this, Session.username(this).ifBlank { "المستخدم" }, "🎬", false)
                    webView.reload()
                }.setNegativeButton("إلغاء", null).show()
        }.setNegativeButton("إلغاء", null).show()
    }

    private fun setAppPinDialog() {
        val pin = pinInput("رمز PIN جديد")
        AlertDialog.Builder(this).setTitle("قفل التطبيق").setMessage("ضع رمزاً من 4 أرقام أو أكثر").setView(pin)
            .setPositiveButton("حفظ") { _, _ ->
                val value = pin.text.toString()
                if (value.length >= 4) ProfileStore.setAppPin(this, value) else Toast.makeText(this, "الرمز قصير", Toast.LENGTH_SHORT).show()
            }.setNegativeButton("إلغاء", null).show()
    }

    private fun showRoomDialog() {
        val opts = arrayOf("إنشاء غرفة", "دخول بكود")
        AlertDialog.Builder(this).setTitle("غرفة مشاهدة جماعية").setItems(opts) { _, which ->
            if (which == 0) startActivity(Intent(this, RoomActivity::class.java).putExtra("mode", "create").putExtra("name", Session.username(this)))
            else {
                val input = EditText(this).apply { hint = "كود الغرفة"; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY); setBackgroundColor(Color.parseColor("#181F28")); setPadding(32, 24, 32, 24) }
                AlertDialog.Builder(this).setTitle("دخول غرفة").setView(input).setPositiveButton("دخول") { _, _ ->
                    val code = input.text.toString().trim().uppercase()
                    if (code.length < 4) Toast.makeText(this, "كود غير صالح", Toast.LENGTH_SHORT).show()
                    else startActivity(Intent(this, RoomActivity::class.java).putExtra("mode", "join").putExtra("code", code).putExtra("name", Session.username(this)))
                }.setNegativeButton("إلغاء", null).show()
            }
        }.show()
    }

    private fun handleJoin(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme == "alphaflix" && data.host == "join") {
            val code = data.pathSegments?.firstOrNull()?.uppercase().orEmpty()
            if (code.isNotEmpty()) startActivity(Intent(this, RoomActivity::class.java).putExtra("mode", "join").putExtra("code", code).putExtra("name", Session.username(this)))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureNotificationIntent(intent)
        if (appUnlocked) consumePendingNotification()
        if (appUnlocked) handleJoin(intent) else pendingJoinIntent = intent
    }

    private fun captureNotificationIntent(intent: Intent?) {
        val link = intent?.data
        val linkedId = if (link?.scheme == "alphaflix" && link.host == "content") link.pathSegments.firstOrNull().orEmpty() else ""
        val extraId = intent?.getStringExtra("notification_content_id")?.takeIf { it.isNotBlank() }
            ?: intent?.getStringExtra("content_id")?.takeIf { it.isNotBlank() }
        pendingNotificationContentId = (extraId ?: linkedId).take(200)
        pendingNotificationContentType = intent?.getStringExtra("notification_content_type")?.takeIf { it.isNotBlank() }
            ?: intent?.getStringExtra("content_type").orEmpty()
        pendingNotificationContentType = pendingNotificationContentType.take(40)
        notificationRetryCount = 0
    }

    private fun consumePendingNotification() {
        val id = pendingNotificationContentId
        if (id.isBlank() || !::webView.isInitialized || !appUnlocked || !webPageReady || notificationDispatchInFlight) return
        val type = pendingNotificationContentType
        val js = "(function(){if(typeof openContentById!=='function')return false;try{openContentById(${org.json.JSONObject.quote(id)},${org.json.JSONObject.quote(type)});return true;}catch(e){return false;}})()"
        webView.post {
            if (!appUnlocked || isFinishing || !webPageReady || notificationDispatchInFlight) return@post
            notificationDispatchInFlight = true
            webView.evaluateJavascript(js) { result ->
                notificationDispatchInFlight = false
                if (result == "true" && pendingNotificationContentId == id) {
                    pendingNotificationContentId = ""
                    pendingNotificationContentType = ""
                    notificationRetryCount = 0
                } else if (pendingNotificationContentId != id) {
                    consumePendingNotification()
                } else if (notificationRetryCount < 3) {
                    notificationRetryCount++
                    webView.postDelayed({ consumePendingNotification() }, 300)
                }
            }
        }
    }

    private fun consumePendingJoin() {
        val pending = pendingJoinIntent ?: return
        pendingJoinIntent = null
        handleJoin(pending)
    }
}
