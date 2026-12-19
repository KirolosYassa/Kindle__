package com.medium2kindle.app

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.webkit.WebView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var drawerLayout: DrawerLayout
    private lateinit var toolbar: MaterialToolbar
    private lateinit var modeBadge: TextView
    private lateinit var sidebarAccountSummary: TextView
    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var urlInput: TextInputEditText
    private lateinit var webView: WebView

    private val prefs by lazy { getSharedPreferences("m2k_prefs", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        drawerLayout = findViewById(R.id.drawerLayout)
        toolbar = findViewById(R.id.toolbar)
        modeBadge = findViewById(R.id.modeBadge)
        sidebarAccountSummary = findViewById(R.id.sidebarAccountSummary)
        statusText = findViewById(R.id.statusText)
        progressBar = findViewById(R.id.progressBar)
        urlInput = findViewById(R.id.urlInput)
        webView = findViewById(R.id.hiddenWebView)

        toolbar.setNavigationOnClickListener {
            drawerLayout.openDrawer(GravityCompat.START)
        }

        findViewById<View>(R.id.accountSettingsRow).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            startActivity(Intent(this, AccountSettingsActivity::class.java))
        }

        findViewById<MaterialButton>(R.id.convertButton).setOnClickListener {
            val url = extractUrl(urlInput.text?.toString().orEmpty())
            if (url == null) {
                statusText.text = "Please enter a valid Medium article URL."
            } else {
                processArticleUrl(url)
            }
        }

        updateModeUi()
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        updateModeUi()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
            val url = extractUrl(sharedText) ?: return
            urlInput.setText(url)
            processArticleUrl(url)
        }
    }

    private fun processArticleUrl(url: String) {
        progressBar.visibility = View.VISIBLE
        statusText.text = "Fetching full article & metadata from Medium..."

        lifecycleScope.launch {
            try {
                val article = MediumExtractor.extract(webView, url)
                statusText.text = "Building EPUB & embedding images: \"${article.title}\" by ${article.author}..."
                val epubFile = EpubBuilder.build(this@MainActivity, article)

                val config = currentConfig()
                val autoEmail = config.isConfigured() && prefs.getBoolean("autoEmailEnabled", true)
                if (autoEmail) {
                    statusText.text = "Emailing EPUB to ${config.kindleEmail}..."
                    KindleSender.sendViaSmtp(epubFile, article, config)
                    statusText.text = "Sent \"${article.title}\" by ${article.author} to your Kindle!"
                } else {
                    statusText.text = "Opening Kindle app with \"${article.title}\" by ${article.author}..."
                    KindleSender.shareToKindleApp(this@MainActivity, epubFile, article)
                }
            } catch (e: Exception) {
                statusText.text = "Error: ${e.message ?: "Failed to convert article."}"
            } finally {
                progressBar.visibility = View.GONE
            }
        }
    }

    private fun updateModeUi() {
        val config = currentConfig()
        val autoEmail = config.isConfigured() && prefs.getBoolean("autoEmailEnabled", true)
        if (autoEmail) {
            modeBadge.text = "Auto-Email: ${config.kindleEmail}"
            sidebarAccountSummary.text = "Auto-Email active (${config.kindleEmail})"
        } else {
            modeBadge.text = "Kindle App Mode"
            sidebarAccountSummary.text = if (config.isConfigured()) {
                "Credentials saved (Auto-Email paused)"
            } else {
                "Medium login & Kindle email credentials"
            }
        }
    }

    private fun extractUrl(text: String): String? {
        val match = Regex("https?://\\S+").find(text.trim())
        return match?.value
    }

    private fun currentConfig(): SmtpConfig = SmtpConfig(
        kindleEmail = prefs.getString("kindleEmail", "").orEmpty().trim(),
        senderEmail = prefs.getString("senderEmail", "").orEmpty().trim(),
        appPassword = prefs.getString("appPassword", "").orEmpty().trim()
    )
}
