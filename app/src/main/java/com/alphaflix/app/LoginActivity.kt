package com.alphaflix.app

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import java.util.concurrent.Executors

class LoginActivity : AppCompatActivity() {
    private val executor = Executors.newSingleThreadExecutor()

    private fun openMainActivity() {
        val next = Intent(this, MainActivity::class.java)
        listOf("notification_content_id", "notification_content_type", "content_id", "content_type").forEach { key ->
            intent.getStringExtra(key)?.let { next.putExtra(key, it) }
        }
        intent.data?.takeIf { it.scheme == "alphaflix" && it.host in setOf("content", "home") }?.let(next::setData)
        startActivity(next)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)
        val email = findViewById<TextInputEditText>(R.id.username)
        val password = findViewById<TextInputEditText>(R.id.password)
        email.setText(Session.username(this))
        findViewById<MaterialButton>(R.id.btnSignup).setOnClickListener {
            val e = email.text?.toString()?.trim().orEmpty(); val p = password.text?.toString().orEmpty()
            if (!android.util.Patterns.EMAIL_ADDRESS.matcher(e).matches() || p.length < 8) {
                Toast.makeText(this, "أدخل بريداً صحيحاً وكلمة مرور من 8 أحرف على الأقل", Toast.LENGTH_LONG).show(); return@setOnClickListener
            }
            findViewById<MaterialButton>(R.id.btnSignup).isEnabled = false
            executor.execute {
                try {
                    val result = SupabaseClient.signUp(e, p)
                    runOnUiThread {
                        findViewById<MaterialButton>(R.id.btnSignup).isEnabled = true
                        if (result.has("access_token")) {
                            Session.saveAuth(this, e, result.getString("access_token"), result.optString("refresh_token"))
                            CloudSyncClient.syncCurrentPushToken(this)
                            openMainActivity()
                        } else Toast.makeText(this, "تم إنشاء الحساب. تحقق من بريدك لتأكيده ثم سجّل الدخول.", Toast.LENGTH_LONG).show()
                    }
                } catch (_: Exception) { runOnUiThread {
                    findViewById<MaterialButton>(R.id.btnSignup).isEnabled = true
                    Toast.makeText(this, "تعذر إنشاء الحساب. تحقق من الاتصال والإعدادات ثم أعد المحاولة.", Toast.LENGTH_LONG).show()
                } }
            }
        }
        findViewById<MaterialButton>(R.id.btnLogin).setOnClickListener {
            val e = email.text?.toString()?.trim().orEmpty(); val p = password.text?.toString().orEmpty()
            if (!android.util.Patterns.EMAIL_ADDRESS.matcher(e).matches() || p.length < 8) {
                Toast.makeText(this, "أدخل بريداً صحيحاً وكلمة مرور من 8 أحرف على الأقل", Toast.LENGTH_LONG).show(); return@setOnClickListener
            }
            findViewById<MaterialButton>(R.id.btnLogin).isEnabled = false
            executor.execute {
                try {
                    SupabaseClient.signIn(this, e, p)
                    val profilesRestored = runCatching {
                        CloudDataSync.restoreProfiles(this@LoginActivity, SupabaseClient.ensureSession(this@LoginActivity))
                    }.isSuccess
                    runOnUiThread {
                        findViewById<MaterialButton>(R.id.btnLogin).isEnabled = true
                        if (profilesRestored) {
                            CloudSyncClient.syncCurrentPushToken(this)
                            openMainActivity()
                        } else {
                            Toast.makeText(this, "تم تسجيل الدخول، لكن تعذر استرجاع ملفاتك السحابية. تحقق من الاتصال وإعداد Supabase ثم أعد المحاولة؛ لم يتم إنشاء ملف بديل.", Toast.LENGTH_LONG).show()
                        }
                    }
                } catch (_: Exception) { runOnUiThread {
                    findViewById<MaterialButton>(R.id.btnLogin).isEnabled = true
                    Toast.makeText(this, "تعذر تسجيل الدخول. تحقق من بياناتك والاتصال ثم أعد المحاولة.", Toast.LENGTH_LONG).show()
                } }
            }
        }
    }
    override fun onDestroy() { executor.shutdown(); super.onDestroy() }
}
