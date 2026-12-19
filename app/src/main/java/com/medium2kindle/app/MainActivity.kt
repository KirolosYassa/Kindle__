package com.medium2kindle.app

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.TextUtils
import android.view.View
import android.webkit.MimeTypeMap
import android.webkit.WebView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.lifecycleScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import javax.mail.MessagingException

class MainActivity : AppCompatActivity() {

    private lateinit var drawerLayout: DrawerLayout
    private lateinit var toolbar: MaterialToolbar
    private lateinit var modeBadge: TextView
    private lateinit var sidebarAccountSummary: TextView
    private lateinit var sidebarFormattingSummary: TextView
    private lateinit var sidebarOcrSummary: TextView
    private lateinit var sidebarCollectionsSummary: TextView
    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var urlInput: TextInputEditText
    private lateinit var webView: WebView
    private lateinit var latestActionsRow: View
    private lateinit var latestShareButton: MaterialButton
    private lateinit var latestSaveButton: MaterialButton
    private lateinit var queueCard: View
    private lateinit var queueHeaderText: TextView
    private lateinit var queueContainer: LinearLayout
    private lateinit var clearHistoryButton: MaterialButton
    private lateinit var historyEmptyText: TextView
    private lateinit var historyContainer: LinearLayout

    private var latestEpubFile: File? = null
    private var latestArticleTitle: String = ""
    private var pendingSafExportFile: File? = null
    private var observingBookResult: Boolean = false

    private val prefs by lazy { getSharedPreferences("m2k_prefs", MODE_PRIVATE) }

    private val createDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/epub+zip")
    ) { uri ->
        val source = pendingSafExportFile
        pendingSafExportFile = null
        if (uri != null && source != null) {
            lifecycleScope.launch {
                try {
                    EpubExporter.copyToUri(this@MainActivity, source, uri)
                    statusText.text = "Saved EPUB to selected location."
                    Toast.makeText(this@MainActivity, "EPUB saved.", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    statusText.text = "Export failed: ${e.message ?: "Unable to write file."}"
                }
            }
        }
    }

    private val importDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            handleImportedBookUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        drawerLayout = findViewById(R.id.drawerLayout)
        toolbar = findViewById(R.id.toolbar)
        modeBadge = findViewById(R.id.modeBadge)
        sidebarAccountSummary = findViewById(R.id.sidebarAccountSummary)
        sidebarFormattingSummary = findViewById(R.id.sidebarFormattingSummary)
        sidebarOcrSummary = findViewById(R.id.sidebarOcrSummary)
        sidebarCollectionsSummary = findViewById(R.id.sidebarCollectionsSummary)
        statusText = findViewById(R.id.statusText)
        progressBar = findViewById(R.id.progressBar)
        urlInput = findViewById(R.id.urlInput)
        webView = findViewById(R.id.hiddenWebView)
        latestActionsRow = findViewById(R.id.latestActionsRow)
        latestShareButton = findViewById(R.id.latestShareButton)
        latestSaveButton = findViewById(R.id.latestSaveButton)
        queueCard = findViewById(R.id.queueCard)
        queueHeaderText = findViewById(R.id.queueHeaderText)
        queueContainer = findViewById(R.id.queueContainer)
        clearHistoryButton = findViewById(R.id.clearHistoryButton)
        historyEmptyText = findViewById(R.id.historyEmptyText)
        historyContainer = findViewById(R.id.historyContainer)

        toolbar.setNavigationOnClickListener {
            drawerLayout.openDrawer(GravityCompat.START)
        }

        findViewById<View>(R.id.accountSettingsRow).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            startActivity(Intent(this, AccountSettingsActivity::class.java))
        }

        findViewById<View>(R.id.readerFormattingRow).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            startActivity(
                Intent(this, AccountSettingsActivity::class.java)
                    .putExtra(AccountSettingsActivity.EXTRA_FOCUS_FORMATTING, true)
            )
        }

        findViewById<View>(R.id.ocrSettingsRow).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            startActivity(
                Intent(this, AccountSettingsActivity::class.java)
                    .putExtra(AccountSettingsActivity.EXTRA_FOCUS_OCR, true)
            )
        }

        findViewById<View>(R.id.watchedCollectionsRow).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            startActivity(Intent(this, WatchedCollectionsActivity::class.java))
        }

        findViewById<MaterialButton>(R.id.convertButton).setOnClickListener {
            val url = extractUrl(urlInput.text?.toString().orEmpty())
            if (url == null) {
                statusText.text = "Please enter a valid article URL (https://...)."
            } else if (CollectionStore.isMediumCollectionUrl(url)) {
                promptWatchCollection(url)
            } else {
                processArticleUrl(url)
            }
        }

        findViewById<MaterialButton>(R.id.queueButton).setOnClickListener {
            val url = extractUrl(urlInput.text?.toString().orEmpty())
            if (url == null) {
                statusText.text = "Please enter a valid article URL (https://...)."
            } else if (CollectionStore.isMediumCollectionUrl(url)) {
                promptWatchCollection(url)
            } else {
                enqueueArticleUrl(url)
            }
        }

        findViewById<MaterialButton>(R.id.importBookButton).setOnClickListener {
            importDocumentLauncher.launch(
                arrayOf(
                    "application/pdf",
                    "application/epub+zip",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "text/plain",
                    "text/html",
                    "application/octet-stream"
                )
            )
        }

        findViewById<MaterialButton>(R.id.runQueueButton).setOnClickListener {
            ArticleQueueStore.resetAllFailedToPending(this)
            SyncScheduler.scheduleQueueProcessing(this)
            renderQueue()
            Toast.makeText(this, "Processing queue in background...", Toast.LENGTH_SHORT).show()
        }

        findViewById<MaterialButton>(R.id.clearQueueButton).setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("Clear Article Queue?")
                .setMessage("Remove all pending and failed articles from the queue?")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear") { _, _ ->
                    ArticleQueueStore.clear(this)
                    renderQueue()
                }
                .show()
        }

        latestShareButton.setOnClickListener {
            val file = latestEpubFile
            if (file != null && file.exists()) {
                KindleSender.shareEpubChooser(this, file, latestArticleTitle)
            } else {
                Toast.makeText(this, "EPUB file not found.", Toast.LENGTH_SHORT).show()
            }
        }

        latestSaveButton.setOnClickListener {
            val file = latestEpubFile
            if (file != null && file.exists()) {
                exportEpubToDownloads(file, latestArticleTitle)
            } else {
                Toast.makeText(this, "EPUB file not found.", Toast.LENGTH_SHORT).show()
            }
        }

        clearHistoryButton.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("Clear Send History?")
                .setMessage("This removes all saved history items and their locally cached EPUB files.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear") { _, _ ->
                    HistoryStore.clear(this)
                    renderHistory()
                }
                .show()
        }

        WorkManager.getInstance(this)
            .getWorkInfosForUniqueWorkLiveData(SyncScheduler.QUEUE_WORK_NAME)
            .observe(this) {
                renderQueue()
                renderHistory()
            }

        WorkManager.getInstance(this)
            .getWorkInfosForUniqueWorkLiveData(SyncScheduler.BOOK_WORK_NAME)
            .observe(this) { infos ->
                val info = infos?.firstOrNull() ?: return@observe
                when (info.state) {
                    WorkInfo.State.RUNNING, WorkInfo.State.ENQUEUED -> {
                        observingBookResult = true
                        progressBar.visibility = View.VISIBLE
                        val msg = info.progress.getString(BookConversionWorker.KEY_STATUS)
                        if (!msg.isNullOrBlank()) {
                            statusText.text = msg
                        }
                    }
                    WorkInfo.State.SUCCEEDED -> {
                        if (!observingBookResult) return@observe
                        observingBookResult = false
                        progressBar.visibility = View.GONE
                        val msg = info.outputData.getString(BookConversionWorker.KEY_STATUS)
                        if (!msg.isNullOrBlank()) statusText.text = msg
                        val outPath = info.outputData.getString(BookConversionWorker.KEY_EPUB_PATH)
                        val outTitle = info.outputData.getString(BookConversionWorker.KEY_TITLE).orEmpty()
                        if (!outPath.isNullOrBlank() && File(outPath).exists()) {
                            latestEpubFile = File(outPath)
                            latestArticleTitle = outTitle.ifBlank { File(outPath).nameWithoutExtension }
                            latestActionsRow.visibility = View.VISIBLE
                        }
                        renderQueue()
                        renderHistory()
                    }
                    WorkInfo.State.FAILED -> {
                        if (!observingBookResult) return@observe
                        observingBookResult = false
                        progressBar.visibility = View.GONE
                        val msg = info.outputData.getString(BookConversionWorker.KEY_STATUS)
                        if (!msg.isNullOrBlank()) statusText.text = msg
                    }
                    else -> Unit
                }
            }

        updateModeUi()
        renderQueue()
        renderHistory()
        SyncScheduler.reschedule(this)
        SyncScheduler.scheduleQueueProcessing(this)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        updateModeUi()
        renderQueue()
        renderHistory()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return

        val streamUri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        if (streamUri != null) {
            handleImportedBookUri(streamUri)
            return
        }

        if (intent.type == "text/plain") {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
            val url = extractUrl(sharedText) ?: return
            urlInput.setText(url)
            if (CollectionStore.isMediumCollectionUrl(url)) {
                promptWatchCollection(url)
            } else {
                processArticleUrl(url)
            }
        }
    }

    private fun handleImportedBookUri(uri: Uri) {
        progressBar.visibility = View.VISIBLE
        statusText.text = "Preparing imported book file..."

        lifecycleScope.launch {
            try {
                val (copiedFile, displayName, ext) = withContext(Dispatchers.IO) {
                    val name = resolveDisplayName(uri)
                    val detectedExt = resolveExtension(uri, name)
                    val importDir = File(filesDir, "imports").apply { mkdirs() }
                    val dest = File(importDir, "${UUID.randomUUID().toString().take(8)}.$detectedExt")
                    contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(dest).use { out ->
                            input.copyTo(out)
                        }
                    } ?: throw IOException("Could not read selected file.")
                    Triple(dest, name, detectedExt)
                }

                progressBar.visibility = View.GONE
                if (ext == "pdf") {
                    promptPdfConversionOptions(copiedFile, displayName)
                } else {
                    startBookConversion(copiedFile, displayName, ext, PdfBookProcessor.MODE_AUTO)
                }
            } catch (e: Exception) {
                progressBar.visibility = View.GONE
                statusText.text = "Import failed: ${e.message ?: "Unable to read file."}"
            }
        }
    }

    private fun promptPdfConversionOptions(pdfFile: File, displayName: String) {
        val ocr = OcrSettings.load(this)
        val visionLabel = if (ocr.isVisionConfigured()) {
            "Gemini Vision OCR -> RTL EPUB (${ocr.geminiModel})"
        } else {
            "Gemini Vision OCR -> RTL EPUB (requires free API key)"
        }
        val options = arrayOf(
            "Auto (Text Extract or OCR -> RTL EPUB)",
            "Offline OCR (Tesseract ${ocr.langDisplayName()} -> EPUB)",
            visionLabel,
            "Send Raw PDF to Kindle (Auto-Email)"
        )

        var chosen = false
        MaterialAlertDialogBuilder(this)
            .setTitle("Import PDF: $displayName")
            .setItems(options) { _, which ->
                chosen = true
                when (which) {
                    0 -> startBookConversion(pdfFile, displayName, "pdf", PdfBookProcessor.MODE_AUTO)
                    1 -> startBookConversion(pdfFile, displayName, "pdf", PdfBookProcessor.MODE_OFFLINE_OCR)
                    2 -> {
                        if (!ocr.isVisionConfigured()) {
                            pdfFile.delete()
                            MaterialAlertDialogBuilder(this)
                                .setTitle("Gemini API Key Needed")
                                .setMessage("Add your free Gemini API key in PDF & Book OCR settings to use Vision OCR, or choose Offline Tesseract OCR instead.")
                                .setNegativeButton("Cancel", null)
                                .setPositiveButton("Open OCR Settings") { _, _ ->
                                    startActivity(
                                        Intent(this, AccountSettingsActivity::class.java)
                                            .putExtra(AccountSettingsActivity.EXTRA_FOCUS_OCR, true)
                                    )
                                }
                                .show()
                        } else {
                            startBookConversion(pdfFile, displayName, "pdf", PdfBookProcessor.MODE_VISION_OCR)
                        }
                    }
                    3 -> startBookConversion(pdfFile, displayName, "pdf", BookConversionWorker.MODE_RAW_PDF)
                }
            }
            .setNegativeButton("Cancel") { _, _ ->
                if (!chosen) pdfFile.delete()
            }
            .setOnCancelListener {
                if (!chosen) pdfFile.delete()
            }
            .show()
    }

    private fun startBookConversion(
        copiedFile: File,
        displayName: String,
        ext: String,
        pdfMode: String
    ) {
        observingBookResult = true
        progressBar.visibility = View.VISIBLE
        latestActionsRow.visibility = View.GONE
        statusText.text = "Starting conversion for \"$displayName\" in background..."
        SyncScheduler.enqueueBookConversion(
            context = this,
            filePath = copiedFile.absolutePath,
            displayName = displayName,
            ext = ext,
            pdfMode = pdfMode
        )
    }

    private fun resolveDisplayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val name = cursor.getString(idx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "book" } ?: "book"
    }

    private fun resolveExtension(uri: Uri, displayName: String): String {
        val fromName = displayName.substringAfterLast('.', "").lowercase()
        if (fromName in setOf("pdf", "epub", "docx", "txt", "md", "html", "htm")) {
            return fromName
        }
        val mime = contentResolver.getType(uri).orEmpty().lowercase()
        return when {
            mime == "application/pdf" -> "pdf"
            mime == "application/epub+zip" -> "epub"
            mime.contains("wordprocessingml") -> "docx"
            mime == "text/html" -> "html"
            mime == "text/markdown" -> "md"
            mime == "text/plain" -> "txt"
            else -> MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.lowercase() ?: "txt"
        }
    }

    private fun promptWatchCollection(listUrl: String) {
        val nameField = EditText(this).apply {
            setText(CollectionStore.deriveNameFromUrl(listUrl))
            hint = "Collection prefix (e.g. Reading List)"
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Watch Medium Collection?")
            .setMessage("Medium2Kindle will check this list every ${CollectionStore.getIntervalHours(this)} hours in the background and auto-send new articles with this prefix:")
            .setView(nameField)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Watch & Sync") { _, _ ->
                val name = nameField.text.toString().trim()
                CollectionStore.addCollection(this, name, listUrl)
                SyncScheduler.reschedule(this)
                SyncScheduler.triggerNow(this)
                updateModeUi()
                statusText.text = "Watching collection \"${name.ifBlank { "Medium List" }}\" (checking every ${CollectionStore.getIntervalHours(this)}h, syncing now)."
            }
            .show()
    }

    private fun enqueueArticleUrl(url: String) {
        val added = ArticleQueueStore.enqueue(this, QueuedArticle(url = url))
        SyncScheduler.scheduleQueueProcessing(this)
        urlInput.setText("")
        renderQueue()
        statusText.text = if (added) {
            if (isNetworkAvailable()) {
                "Added to Article Queue. Processing individually in the background..."
            } else {
                "Offline — added to Article Queue. Will convert & send automatically when connected."
            }
        } else {
            "That article is already in the queue."
        }
    }

    private fun processArticleUrl(url: String) {
        if (!isNetworkAvailable()) {
            ArticleQueueStore.enqueue(this, QueuedArticle(url = url))
            SyncScheduler.scheduleQueueProcessing(this)
            renderQueue()
            statusText.text = "You appear offline. Added to Offline Retry Queue — will convert and send automatically once back online."
            return
        }

        progressBar.visibility = View.VISIBLE
        latestActionsRow.visibility = View.GONE
        statusText.text = "Fetching full article & metadata..."

        lifecycleScope.launch {
            var builtArticle: ExtractedArticle? = null
            var builtEpub: File? = null
            try {
                val article = MediumExtractor.extract(webView, url)
                builtArticle = article
                val stats = article.formattedReadingStats()
                statusText.text = "Building EPUB: \"${article.title}\" ($stats)..."
                val epubFile = EpubBuilder.build(this@MainActivity, article)
                builtEpub = epubFile

                latestEpubFile = epubFile
                latestArticleTitle = article.title
                latestActionsRow.visibility = View.VISIBLE

                val config = currentConfig()
                val autoEmail = config.isConfigured() && prefs.getBoolean("autoEmailEnabled", true)
                if (autoEmail) {
                    statusText.text = "Emailing EPUB to ${config.kindleEmail}..."
                    KindleSender.sendViaSmtp(epubFile, article, config)
                    CollectionStore.markUrlSent(this@MainActivity, url)
                    HistoryStore.record(
                        this@MainActivity,
                        HistoryEntry(
                            title = article.title,
                            author = article.author,
                            sourceUrl = url,
                            wordCount = article.effectiveWordCount(),
                            readingTimeMinutes = article.effectiveReadingMinutes(),
                            status = HistoryStore.STATUS_SENT_EMAIL,
                            statusDetail = "Sent to ${config.kindleEmail}",
                            epubPath = epubFile.absolutePath
                        )
                    )
                    statusText.text = "Sent \"${article.title}\" ($stats) to your Kindle!"
                } else {
                    HistoryStore.record(
                        this@MainActivity,
                        HistoryEntry(
                            title = article.title,
                            author = article.author,
                            sourceUrl = url,
                            wordCount = article.effectiveWordCount(),
                            readingTimeMinutes = article.effectiveReadingMinutes(),
                            status = HistoryStore.STATUS_SHARED_KINDLE,
                            statusDetail = "Opened in Kindle app",
                            epubPath = epubFile.absolutePath
                        )
                    )
                    statusText.text = "Built \"${article.title}\" ($stats). Opening Kindle app..."
                    KindleSender.shareToKindleApp(this@MainActivity, epubFile, article)
                }
                renderHistory()
            } catch (e: Exception) {
                if (isRetryableError(e)) {
                    ArticleQueueStore.enqueue(
                        this@MainActivity,
                        QueuedArticle(
                            url = url,
                            titleHint = builtArticle?.title.orEmpty(),
                            cachedEpubPath = builtEpub?.absolutePath.orEmpty(),
                            cachedAuthor = builtArticle?.author.orEmpty(),
                            cachedWordCount = builtArticle?.effectiveWordCount() ?: 0,
                            cachedReadingMins = builtArticle?.effectiveReadingMinutes() ?: 1
                        )
                    )
                    SyncScheduler.scheduleQueueProcessing(this@MainActivity)
                    renderQueue()
                    statusText.text = "Connection error (${e.message ?: "offline"}). Saved to Offline Retry Queue — will retry automatically when connected."
                } else {
                    statusText.text = "Error: ${e.message ?: "Failed to convert article."}"
                }
            } finally {
                progressBar.visibility = View.GONE
            }
        }
    }

    private fun resendHistoryEntry(entry: HistoryEntry) {
        val epubFile = File(entry.epubPath)
        if (!epubFile.exists()) {
            if (entry.sourceUrl.startsWith("http")) {
                Toast.makeText(this, "Cached EPUB missing; re-fetching article...", Toast.LENGTH_SHORT).show()
                urlInput.setText(entry.sourceUrl)
                processArticleUrl(entry.sourceUrl)
            } else {
                Toast.makeText(this, "EPUB file is unavailable.", Toast.LENGTH_SHORT).show()
            }
            return
        }

        val article = entry.toExtractedArticle()
        val config = currentConfig()
        val autoEmail = config.isConfigured() && prefs.getBoolean("autoEmailEnabled", true)
        if (autoEmail) {
            if (!isNetworkAvailable()) {
                ArticleQueueStore.enqueue(
                    this,
                    QueuedArticle(
                        url = entry.sourceUrl.ifBlank { "cached://${entry.id}" },
                        titleHint = entry.title,
                        cachedEpubPath = epubFile.absolutePath,
                        cachedAuthor = entry.author,
                        cachedWordCount = entry.wordCount,
                        cachedReadingMins = entry.readingTimeMinutes,
                        collectionPrefix = entry.collectionPrefix
                    )
                )
                SyncScheduler.scheduleQueueProcessing(this)
                renderQueue()
                statusText.text = "Offline — queued \"${entry.title}\" to re-send automatically when connected."
                return
            }

            progressBar.visibility = View.VISIBLE
            statusText.text = "Re-sending \"${entry.title}\" to ${config.kindleEmail}..."
            lifecycleScope.launch {
                try {
                    KindleSender.sendViaSmtp(epubFile, article, config)
                    HistoryStore.updateAfterResend(
                        this@MainActivity,
                        entry.id,
                        HistoryStore.STATUS_SENT_EMAIL,
                        "Re-sent to ${config.kindleEmail}"
                    )
                    latestEpubFile = epubFile
                    latestArticleTitle = entry.title
                    latestActionsRow.visibility = View.VISIBLE
                    statusText.text = "Re-sent \"${entry.title}\" to your Kindle!"
                    renderHistory()
                } catch (e: Exception) {
                    if (isRetryableError(e)) {
                        ArticleQueueStore.enqueue(
                            this@MainActivity,
                            QueuedArticle(
                                url = entry.sourceUrl.ifBlank { "cached://${entry.id}" },
                                titleHint = entry.title,
                                cachedEpubPath = epubFile.absolutePath,
                                cachedAuthor = entry.author,
                                cachedWordCount = entry.wordCount,
                                cachedReadingMins = entry.readingTimeMinutes,
                                collectionPrefix = entry.collectionPrefix
                            )
                        )
                        SyncScheduler.scheduleQueueProcessing(this@MainActivity)
                        renderQueue()
                        statusText.text = "Delivery error — queued \"${entry.title}\" for automatic retry."
                    } else {
                        statusText.text = "Re-send failed: ${e.message ?: "Error"}"
                    }
                } finally {
                    progressBar.visibility = View.GONE
                }
            }
        } else {
            HistoryStore.updateAfterResend(
                this,
                entry.id,
                HistoryStore.STATUS_SHARED_KINDLE,
                "Re-opened in Kindle app"
            )
            KindleSender.shareToKindleApp(this, epubFile, article)
            renderHistory()
        }
    }

    private fun exportEpubToDownloads(epubFile: File, title: String) {
        if (!epubFile.exists()) {
            Toast.makeText(this, "Cached EPUB missing — tap Re-send to rebuild.", Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            try {
                when (val res = EpubExporter.exportToDownloads(this@MainActivity, epubFile, title)) {
                    is ExportResult.Saved -> {
                        statusText.text = "Saved to ${res.displayLocation}"
                        Toast.makeText(this@MainActivity, "Saved to ${res.displayLocation}", Toast.LENGTH_LONG).show()
                    }
                    is ExportResult.NeedsSafPicker -> {
                        pendingSafExportFile = epubFile
                        createDocumentLauncher.launch(res.suggestedFileName)
                    }
                }
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "Export failed: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun renderQueue() {
        queueContainer.removeAllViews()
        val items = ArticleQueueStore.getQueue(this)
        if (items.isEmpty()) {
            queueCard.visibility = View.GONE
            return
        }
        queueCard.visibility = View.VISIBLE
        queueHeaderText.text = "ARTICLE QUEUE (${items.size})"

        val density = resources.displayMetrics.density
        items.forEach { item ->
            val row = MaterialCardView(this).apply {
                radius = 12f * density
                strokeWidth = (1f * density).toInt()
                strokeColor = ContextCompat.getColor(context, R.color.divider_subtle)
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.paper_bg))
                cardElevation = 0f
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (8f * density).toInt()
                }
            }

            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                val pad = (12f * density).toInt()
                setPadding(pad, pad, pad, pad)
            }

            val titleView = TextView(this).apply {
                text = item.displayTitle()
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            }

            val statusLabel = when (item.status) {
                ArticleQueueStore.STATUS_PROCESSING -> "Processing..."
                ArticleQueueStore.STATUS_FAILED -> "Failed (${item.retryCount}/${ArticleQueueStore.MAX_AUTO_RETRIES}): ${item.lastError.ifBlank { "Error" }}"
                else -> if (item.cachedEpubPath.isNotBlank()) "Pending retry (EPUB cached)" else "Queued for extraction & send"
            }

            val detailView = TextView(this).apply {
                text = statusLabel
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                textSize = 12f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, (3f * density).toInt(), 0, (8f * density).toInt())
            }

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            if (item.status == ArticleQueueStore.STATUS_FAILED) {
                val retryBtn = MaterialButton(
                    this,
                    null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle
                ).apply {
                    text = "Retry"
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(context, R.color.brand_green_text))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = (6f * density).toInt()
                    }
                    setOnClickListener {
                        ArticleQueueStore.resetToPending(this@MainActivity, item.id)
                        SyncScheduler.scheduleQueueProcessing(this@MainActivity)
                        renderQueue()
                    }
                }
                btnRow.addView(retryBtn)
            }

            val removeBtn = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "Remove"
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    ArticleQueueStore.remove(this@MainActivity, item.id)
                    renderQueue()
                }
            }
            btnRow.addView(removeBtn)

            inner.addView(titleView)
            inner.addView(detailView)
            inner.addView(btnRow)
            row.addView(inner)
            queueContainer.addView(row)
        }
    }

    private fun renderHistory() {
        historyContainer.removeAllViews()
        val entries = HistoryStore.getHistory(this)
        if (entries.isEmpty()) {
            historyEmptyText.visibility = View.VISIBLE
            clearHistoryButton.visibility = View.GONE
            return
        }
        historyEmptyText.visibility = View.GONE
        clearHistoryButton.visibility = View.VISIBLE

        val density = resources.displayMetrics.density
        entries.forEach { entry ->
            val card = MaterialCardView(this).apply {
                radius = 16f * density
                strokeWidth = (1f * density).toInt()
                strokeColor = ContextCompat.getColor(context, R.color.divider_subtle)
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.card_surface))
                cardElevation = 1f * density
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (12f * density).toInt()
                }
            }

            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                val pad = (16f * density).toInt()
                setPadding(pad, pad, pad, pad)
            }

            val headerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            val titleView = TextView(this).apply {
                text = entry.title
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                textSize = 15.5f
                setTypeface(null, Typeface.BOLD)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }

            val deleteBtn = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "×"
                textSize = 14f
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = (30f * density).toInt()
                strokeWidth = 0
                setPadding((10f * density).toInt(), 0, (6f * density).toInt(), 0)
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                setOnClickListener {
                    HistoryStore.remove(this@MainActivity, entry.id)
                    renderHistory()
                }
            }

            headerRow.addView(titleView)
            headerRow.addView(deleteBtn)

            val subtitleView = TextView(this).apply {
                val statsPart = if (entry.wordCount > 0) " • ${entry.readingStatsLabel()}" else ""
                text = "By ${entry.author}$statsPart"
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                textSize = 13f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, (4f * density).toInt(), 0, (6f * density).toInt())
            }

            val metaRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 0, 0, (10f * density).toInt())
            }

            val badgeView = TextView(this).apply {
                text = entry.statusBadgeLabel()
                setTextColor(ContextCompat.getColor(context, R.color.brand_green_text))
                setBackgroundColor(ContextCompat.getColor(context, R.color.brand_green_soft))
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                setPadding((8f * density).toInt(), (3f * density).toInt(), (8f * density).toInt(), (3f * density).toInt())
            }

            val timeView = TextView(this).apply {
                text = "  ${entry.formattedTimestamp()}"
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                textSize = 12f
            }

            metaRow.addView(badgeView)
            metaRow.addView(timeView)

            val actionsRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            val resendBtn = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "Re-send"
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(context, R.color.brand_green_text))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (6f * density).toInt()
                }
                setOnClickListener { resendHistoryEntry(entry) }
            }

            val shareBtn = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "Share"
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (6f * density).toInt()
                }
                setOnClickListener {
                    val file = File(entry.epubPath)
                    if (file.exists()) {
                        KindleSender.shareEpubChooser(this@MainActivity, file, entry.title)
                    } else {
                        Toast.makeText(this@MainActivity, "Cached EPUB missing — tap Re-send to rebuild.", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            val saveBtn = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "Save"
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    exportEpubToDownloads(File(entry.epubPath), entry.title)
                }
            }

            actionsRow.addView(resendBtn)
            actionsRow.addView(shareBtn)
            actionsRow.addView(saveBtn)

            inner.addView(headerRow)
            inner.addView(subtitleView)
            inner.addView(metaRow)
            inner.addView(actionsRow)
            card.addView(inner)
            historyContainer.addView(card)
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

        sidebarFormattingSummary.text = ReaderSettings.load(this).summaryLabel()

        val ocr = OcrSettings.load(this)
        sidebarOcrSummary.text = if (ocr.useVisionOcr()) {
            "Gemini Vision OCR (${ocr.geminiModel}) + Offline fallback"
        } else {
            "Offline Tesseract (${ocr.langDisplayName()})"
        }

        val count = CollectionStore.getCollections(this).size
        val hours = CollectionStore.getIntervalHours(this)
        sidebarCollectionsSummary.text = if (count == 0) {
            "No lists watched yet (4h/8h/12h sync)"
        } else {
            "$count collection(s) • Syncing every ${hours}h"
        }
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun isRetryableError(e: Exception): Boolean =
        e is IOException || e is MessagingException || !isNetworkAvailable()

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
