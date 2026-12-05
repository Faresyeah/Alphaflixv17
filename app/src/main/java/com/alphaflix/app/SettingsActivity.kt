package com.alphaflix.app

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton

class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        findViewById<MaterialButton>(R.id.btnShare).setOnClickListener {
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(
                    Intent.EXTRA_TEXT,
                    "جرّب AlphaFlix 🎬\nتطبيق أفلام ومسلسلات مع غرف مشاهدة جماعية.\nhttps://github.com/YOUR_USER/AlphaFlix"
                )
            }
            startActivity(Intent.createChooser(send, getString(R.string.share_app)))
        }
    }
}
