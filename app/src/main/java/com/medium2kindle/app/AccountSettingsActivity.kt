package com.medium2kindle.app

import android.annotation.SuppressLint
import android.os.Bundle
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText

class AccountSettingsActivity : AppCompatActivity() {

    private lateinit var autoEmailSwitch: MaterialSwitch
    private lateinit var savedCredsSummary: TextView
    private lateinit var unlockEditButton: MaterialButton
    private lateinit var credentialsEditGroup: View
    private lateinit var kindleEmailInput: TextInputEditText
    private lateinit var senderEmailInput: TextInputEditText
    private lateinit var appPasswordInput: TextInputEditText
    private lateinit var webViewContainer: View
    private lateinit var loginWebView: WebView

    private val prefs by lazy { getSharedPreferences("m2k_prefs", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_account_settings)

        findViewById<MaterialToolbar>(R.id.accountToolbar).setNavigationOnClickListener {
            finish()
        }

        autoEmailSwitch = findViewById(R.id.autoEmailSwitch)
        savedCredsSummary = findViewById(R.id.savedCredsSummary)
        unlockEditButton = findViewById(R.id.unlockEditButton)
        credentialsEditGroup = findViewById(R.id.credentialsEditGroup)
        kindleEmailInput = findViewById(R.id.kindleEmailInput)
        senderEmailInput = findViewById(R.id.senderEmailInput)
        appPasswordInput = findViewById(R.id.appPasswordInput)
        webViewContainer = findViewById(R.id.webViewContainer)
        loginWebView = findViewById(R.id.loginWebView)

        loadSettings()
        refreshSummaryAndLockState(lockFields = true)

        autoEmailSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked && !hasCompleteCredentials()) {
                autoEmailSwitch.isChecked = false
                refreshSummaryAndLockState(lockFields = false)
                Toast.makeText(this, "Enter & save your email credentials first.", Toast.LENGTH_SHORT).show()
            } else {
                prefs.edit().putBoolean("autoEmailEnabled", isChecked).apply()
                refreshSummaryAndLockState(lockFields = true)
            }
        }

        unlockEditButton.setOnClickListener {
            val unlocked = credentialsEditGroup.visibility == View.VISIBLE
            refreshSummaryAndLockState(lockFields = unlocked)
        }

        findViewById<MaterialButton>(R.id.saveSettingsButton).setOnClickListener {
            val kindle = kindleEmailInput.text?.toString().orEmpty().trim()
            val sender = senderEmailInput.text?.toString().orEmpty().trim()
            val pass = appPasswordInput.text?.toString().orEmpty().trim()

            val complete = kindle.isNotBlank() && sender.isNotBlank() && pass.isNotBlank()
            prefs.edit()
                .putString("kindleEmail", kindle)
                .putString("senderEmail", sender)
                .putString("appPassword", pass)
                .putBoolean("autoEmailEnabled", complete)
                .apply()
            autoEmailSwitch.isChecked = complete
            refreshSummaryAndLockState(lockFields = true)
            Toast.makeText(
                this,
                if (complete) "Credentials saved & locked." else "Saved (incomplete credentials).",
                Toast.LENGTH_SHORT
            ).show()
        }

        findViewById<MaterialButton>(R.id.clearSettingsButton).setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("Reset Stored Credentials?")
                .setMessage("This will delete your saved Kindle email, Gmail sender, and 16-character App Password. You will need to re-enter them to use Auto-Email.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Reset") { _, _ ->
                    kindleEmailInput.setText("")
                    senderEmailInput.setText("")
                    appPasswordInput.setText("")
                    autoEmailSwitch.isChecked = false
                    prefs.edit()
                        .remove("kindleEmail")
                        .remove("senderEmail")
                        .remove("appPassword")
                        .putBoolean("autoEmailEnabled", false)
                        .apply()
                    refreshSummaryAndLockState(lockFields = true)
                    Toast.makeText(this, "Credentials reset.", Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        findViewById<MaterialButton>(R.id.loginMediumButton).setOnClickListener {
            openMediumLogin()
        }

        findViewById<MaterialButton>(R.id.closeWebViewButton).setOnClickListener {
            webViewContainer.visibility = View.GONE
            Toast.makeText(this, "Medium session saved.", Toast.LENGTH_SHORT).show()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun openMediumLogin() {
        webViewContainer.visibility = View.VISIBLE
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(loginWebView, true)
        loginWebView.settings.javaScriptEnabled = true
        loginWebView.settings.domStorageEnabled = true
        loginWebView.webViewClient = WebViewClient()
        loginWebView.loadUrl("https://medium.com/m/signin")
    }

    private fun refreshSummaryAndLockState(lockFields: Boolean) {
        val kindle = prefs.getString("kindleEmail", "").orEmpty()
        val sender = prefs.getString("senderEmail", "").orEmpty()
        val hasPass = !prefs.getString("appPassword", "").isNullOrBlank()

        savedCredsSummary.text = if (kindle.isNotBlank() && sender.isNotBlank() && hasPass) {
            "Kindle: $kindle\nSender: $sender\nApp Password: ••••••••••••••••"
        } else {
            "No complete credentials saved. Leave Auto-Email off to send via the Kindle app."
        }

        credentialsEditGroup.visibility = if (lockFields) View.GONE else View.VISIBLE
        unlockEditButton.text = if (lockFields) {
            "Unlock & Edit Email Credentials"
        } else {
            "Lock Credentials View"
        }
    }

    private fun hasCompleteCredentials(): Boolean {
        val kindle = prefs.getString("kindleEmail", "").orEmpty()
        val sender = prefs.getString("senderEmail", "").orEmpty()
        val pass = prefs.getString("appPassword", "").orEmpty()
        return kindle.isNotBlank() && sender.isNotBlank() && pass.isNotBlank()
    }

    private fun loadSettings() {
        kindleEmailInput.setText(prefs.getString("kindleEmail", ""))
        senderEmailInput.setText(prefs.getString("senderEmail", ""))
        appPasswordInput.setText(prefs.getString("appPassword", ""))
        val complete = hasCompleteCredentials()
        val enabled = prefs.getBoolean("autoEmailEnabled", complete)
        autoEmailSwitch.isChecked = enabled && complete
    }
}
