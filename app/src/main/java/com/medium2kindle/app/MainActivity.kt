package com.medium2kindle.app

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var urlInput: EditText
    private lateinit var kindleEmailInput: EditText
    private lateinit var senderEmailInput: EditText
    private lateinit var appPasswordInput: EditText
    private lateinit var webView: WebView

    private val prefs by lazy { getSharedPreferences("m2k_prefs", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        progressBar = findViewById(R.id.progressBar)
        urlInput = findViewById(R.id.urlInput)
        kindleEmailInput = findViewById(R.id.kindleEmailInput)
        senderEmailInput = findViewById(R.id.senderEmailInput)
        appPasswordInput = findViewById(R.id.appPasswordInput)
        webView = findViewById(R.id.hiddenWebView)

        loadSettings()

        findViewById<Button>(R.id.convertButton).setOnClickListener {
            val url = extractUrl(urlInput.text.toString())
            if (url == null) {
                statusText.text = "Please enter a valid article URL."
            } else {
                processArticleUrl(url)
            }
        }

        findViewById<Button>(R.id.loginMediumButton).setOnClickListener {
            openMediumLogin()
        }

        findViewById<Button>(R.id.saveSettingsButton).setOnClickListener {
            saveSettings()
            statusText.text = "Email settings saved."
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
        webView.visibility = View.GONE
        progressBar.visibility = View.VISIBLE
        statusText.text = "Fetching full article & metadata from Medium..."

        lifecycleScope.launch {
            try {
                val article = MediumExtractor.extract(webView, url)
                statusText.text = "Building EPUB: \"${article.title}\" by ${article.author}..."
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
        webView.visibility = View.VISIBLE
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
        webView.settings.javaScriptEnabled = true
        webView.settings.domStorageEnabled = true
        webView.webViewClient = WebViewClient()
        webView.loadUrl("https://medium.com/m/signin")
        statusText.text = "Use 'Sign in with Email' below (Google blocks OAuth inside embedded WebViews). Your session will be saved."
    }

    private fun extractUrl(text: String): String? {
        val match = Regex("https?://\\S+").find(text.trim())
        return match?.value
    }

    private fun currentConfig(): SmtpConfig = SmtpConfig(
        kindleEmail = kindleEmailInput.text.toString().trim(),
        senderEmail = senderEmailInput.text.toString().trim(),
        appPassword = appPasswordInput.text.toString().trim()
    )

    private fun saveSettings() {
        prefs.edit()
            .putString("kindleEmail", kindleEmailInput.text.toString().trim())
            .putString("senderEmail", senderEmailInput.text.toString().trim())
            .putString("appPassword", appPasswordInput.text.toString().trim())
            .apply()
    }

    private fun loadSettings() {
        kindleEmailInput.setText(prefs.getString("kindleEmail", ""))
        senderEmailInput.setText(prefs.getString("senderEmail", ""))
        appPasswordInput.setText(prefs.getString("appPassword", ""))
    }
}
