package com.medium2kindle.app

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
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
    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var urlInput: TextInputEditText
    private lateinit var kindleEmailInput: TextInputEditText
    private lateinit var senderEmailInput: TextInputEditText
    private lateinit var appPasswordInput: TextInputEditText
    private lateinit var webViewContainer: View
    private lateinit var webView: WebView

    private val prefs by lazy { getSharedPreferences("m2k_prefs", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        drawerLayout = findViewById(R.id.drawerLayout)
        toolbar = findViewById(R.id.toolbar)
        modeBadge = findViewById(R.id.modeBadge)
        statusText = findViewById(R.id.statusText)
        progressBar = findViewById(R.id.progressBar)
        urlInput = findViewById(R.id.urlInput)
        kindleEmailInput = findViewById(R.id.kindleEmailInput)
        senderEmailInput = findViewById(R.id.senderEmailInput)
        appPasswordInput = findViewById(R.id.appPasswordInput)
        webViewContainer = findViewById(R.id.webViewContainer)
        webView = findViewById(R.id.hiddenWebView)

        toolbar.setNavigationOnClickListener {
            drawerLayout.openDrawer(GravityCompat.START)
        }

        loadSettings()
        updateModeBadge()

        findViewById<MaterialButton>(R.id.convertButton).setOnClickListener {
            val url = extractUrl(urlInput.text?.toString().orEmpty())
            if (url == null) {
                statusText.text = "Please enter a valid Medium article URL."
            } else {
                processArticleUrl(url)
            }
        }

        findViewById<MaterialButton>(R.id.loginMediumButton).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            openMediumLogin()
        }

        findViewById<MaterialButton>(R.id.closeWebViewButton).setOnClickListener {
            webViewContainer.visibility = View.GONE
            statusText.text = "Medium sign-in closed. Your session is saved for future articles."
        }

        findViewById<MaterialButton>(R.id.saveSettingsButton).setOnClickListener {
            saveSettings()
            updateModeBadge()
            drawerLayout.closeDrawer(GravityCompat.START)
            statusText.text = if (currentConfig().isConfigured()) {
                "Auto-email enabled for ${currentConfig().kindleEmail}."
            } else {
                "Saved. Leave email fields blank anytime to hand off directly to the Kindle app."
            }
        }

        findViewById<MaterialButton>(R.id.clearSettingsButton).setOnClickListener {
            kindleEmailInput.setText("")
            senderEmailInput.setText("")
            appPasswordInput.setText("")
            saveSettings()
            updateModeBadge()
            drawerLayout.closeDrawer(GravityCompat.START)
            statusText.text = "Email settings cleared. Using Kindle App Mode."
        }

        handleIncomingIntent(intent)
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
        webViewContainer.visibility = View.GONE
        progressBar.visibility = View.VISIBLE
        statusText.text = "Fetching full article & metadata from Medium..."

        lifecycleScope.launch {
            try {
                val article = MediumExtractor.extract(webView, url)
                statusText.text = "Building EPUB & embedding images: \"${article.title}\" by ${article.author}..."
                val epubFile = EpubBuilder.build(this@MainActivity, article)

                val config = currentConfig()
                if (config.isConfigured()) {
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

    @SuppressLint("SetJavaScriptEnabled")
    private fun openMediumLogin() {
        webViewContainer.visibility = View.VISIBLE
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.webViewClient = WebViewClient()
        webView.loadUrl("https://medium.com/m/signin")
        statusText.text = "Use 'Sign in with Email' below, then tap Done when finished."
    }

    private fun updateModeBadge() {
        val config = currentConfig()
        modeBadge.text = if (config.isConfigured()) {
            "Auto-Email: ${config.kindleEmail}"
        } else {
            "Kindle App Mode"
        }
    }

    private fun extractUrl(text: String): String? {
        val match = Regex("https?://\\S+").find(text.trim())
        return match?.value
    }

    private fun currentConfig(): SmtpConfig = SmtpConfig(
        kindleEmail = kindleEmailInput.text?.toString().orEmpty().trim(),
        senderEmail = senderEmailInput.text?.toString().orEmpty().trim(),
        appPassword = appPasswordInput.text?.toString().orEmpty().trim()
    )

    private fun saveSettings() {
        prefs.edit()
            .putString("kindleEmail", kindleEmailInput.text?.toString().orEmpty().trim())
            .putString("senderEmail", senderEmailInput.text?.toString().orEmpty().trim())
            .putString("appPassword", appPasswordInput.text?.toString().orEmpty().trim())
            .apply()
    }

    private fun loadSettings() {
        kindleEmailInput.setText(prefs.getString("kindleEmail", ""))
        senderEmailInput.setText(prefs.getString("senderEmail", ""))
        appPasswordInput.setText(prefs.getString("appPassword", ""))
    }
}
