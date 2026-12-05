package com.alphaflix.app

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class SplashActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_splash)
        val logo = findViewById<ImageView>(R.id.logoA)
        val title = findViewById<TextView>(R.id.title)

        // Fade in
        val inA = ObjectAnimator.ofFloat(logo, View.ALPHA, 0f, 1f).setDuration(900)
        val inT = ObjectAnimator.ofFloat(title, View.ALPHA, 0f, 1f).setDuration(1100)
        val scaleX = ObjectAnimator.ofFloat(title, View.SCALE_X, 0.85f, 1f).setDuration(1100)
        val scaleY = ObjectAnimator.ofFloat(title, View.SCALE_Y, 0.85f, 1f).setDuration(1100)
        AnimatorSet().apply {
            playTogether(inA, inT, scaleX, scaleY)
            interpolator = AccelerateDecelerateInterpolator()
            start()
        }

        Handler(Looper.getMainLooper()).postDelayed({
            // Fade out
            val outA = ObjectAnimator.ofFloat(logo, View.ALPHA, 1f, 0f).setDuration(700)
            val outT = ObjectAnimator.ofFloat(title, View.ALPHA, 1f, 0f).setDuration(700)
            AnimatorSet().apply {
                playTogether(outA, outT)
                start()
            }
            Thread {
                val valid = runCatching {
                    val token = SupabaseClient.ensureSession(this@SplashActivity)
                    runCatching { CloudDataSync.restoreProfiles(this@SplashActivity, token) }
                    true
                }.getOrDefault(false)
                runOnUiThread {
                    if (valid) CloudSyncClient.syncCurrentPushToken(this)
                    val next = if (valid) MainActivity::class.java else LoginActivity::class.java
                    startActivity(Intent(this, next))
                    finish()
                    overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
                }
            }.start()
        }, 2200)
    }
}
