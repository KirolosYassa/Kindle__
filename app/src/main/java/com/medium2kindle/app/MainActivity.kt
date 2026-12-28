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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private lateinit var sidebarTasksSummary: TextView
    private lateinit var statusText: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var urlInput: TextInputEditText
    private lateinit var webView: WebView
    private lateinit var latestActionsRow: View
    private lateinit var latestEditCoverButton: MaterialButton
    private lateinit var latestShareButton: MaterialButton
    private lateinit var latestSaveButton: MaterialButton
    private lateinit var tasksCard: View
    private lateinit var tasksHeaderText: TextView
    private lateinit var tasksIdleSummaryText: TextView
    private lateinit var runQueueButton: MaterialButton
    private lateinit var viewAllTasksButton: MaterialButton
    private lateinit var tasksContainer: LinearLayout
    private lateinit var clearHistoryButton: MaterialButton
    private lateinit var historyEmptyText: TextView
    private lateinit var historyContainer: LinearLayout

    private var latestEpubFile: File? = null
    private var latestArticleTitle: String = ""
    private var pendingSafExportFile: File? = null
    private val trackedRunningTaskIds = mutableSetOf<String>()
    private val webViewExtractMutex = Mutex()

    private val taskCallbacks by lazy {
        TaskCardCallbacks(
            onCancel = { task ->
                TaskTrackerStore.cancelTask(this, task.id)
                Toast.makeText(this, "Cancelled \"${task.title}\".", Toast.LENGTH_SHORT).show()
            },
            onRetry = { task ->
                val ok = TaskTrackerStore.retryTask(this, task.id)
                if (ok) {
                    Toast.makeText(this, "Retrying \"${task.title}\"...", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Original source is no longer available to retry.", Toast.LENGTH_SHORT).show()
                }
            },
            onRemove = { task ->
                TaskTrackerStore.removeTask(this, task.id)
            },
            onShare = { task ->
                val file = File(task.outputEpubPath)
                if (file.exists()) {
                    KindleSender.shareEpubChooser(this, file, task.title)
                } else {
                    Toast.makeText(this, "EPUB file not found.", Toast.LENGTH_SHORT).show()
                }
            },
            onSave = { task ->
                exportEpubToDownloads(File(task.outputEpubPath), task.title)
            }
        )
    }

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
        sidebarTasksSummary = findViewById(R.id.sidebarTasksSummary)
        statusText = findViewById(R.id.statusText)
        progressBar = findViewById(R.id.progressBar)
        urlInput = findViewById(R.id.urlInput)
        webView = findViewById(R.id.hiddenWebView)
        latestActionsRow = findViewById(R.id.latestActionsRow)
        latestEditCoverButton = findViewById(R.id.latestEditCoverButton)
        latestShareButton = findViewById(R.id.latestShareButton)
        latestSaveButton = findViewById(R.id.latestSaveButton)
        tasksCard = findViewById(R.id.tasksCard)
        tasksHeaderText = findViewById(R.id.tasksHeaderText)
        tasksIdleSummaryText = findViewById(R.id.tasksIdleSummaryText)
        runQueueButton = findViewById(R.id.runQueueButton)
        viewAllTasksButton = findViewById(R.id.viewAllTasksButton)
        tasksContainer = findViewById(R.id.tasksContainer)
        clearHistoryButton = findViewById(R.id.clearHistoryButton)
        historyEmptyText = findViewById(R.id.historyEmptyText)
        historyContainer = findViewById(R.id.historyContainer)

        toolbar.setNavigationOnClickListener {
            drawerLayout.openDrawer(GravityCompat.START)
        }
        toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.action_tasks) {
                startActivity(Intent(this, TasksActivity::class.java))
                true
            } else {
                false
            }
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

        findViewById<View>(R.id.tasksHistoryRow).setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.START)
            startActivity(Intent(this, TasksActivity::class.java))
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
                    "application/epub",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "text/plain",
                    "text/html",
                    "application/octet-stream"
                )
            )
        }

        runQueueButton.setOnClickListener {
            ArticleQueueStore.resetAllFailedToPending(this)
            ArticleQueueStore.getQueue(this).forEach {
                TaskTrackerStore.ensureTaskForQueueItem(this, it)
            }
            SyncScheduler.scheduleQueueProcessing(this)
            Toast.makeText(this, "Processing queue in background...", Toast.LENGTH_SHORT).show()
        }

        viewAllTasksButton.setOnClickListener {
            startActivity(Intent(this, TasksActivity::class.java))
        }

        latestEditCoverButton.setOnClickListener {
            val file = latestEpubFile
            if (file != null && file.exists()) {
                val matchEntry = HistoryStore.getHistory(this).firstOrNull { it.epubPath == file.absolutePath }
                openEditBookMetadataDialog(
                    epubFile = file,
                    initialTitle = matchEntry?.title ?: latestArticleTitle,
                    initialAuthor = matchEntry?.author.orEmpty(),
                    historyId = matchEntry?.id
                )
            } else {
                Toast.makeText(this, "EPUB file not found.", Toast.LENGTH_SHORT).show()
            }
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

        lifecycleScope.launch {
            TaskTrackerStore.reconcileWithWorkManager(this@MainActivity)
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                TaskTrackerStore.observeTasks(this@MainActivity).collect { tasks ->
                    renderTasksSection(tasks)
                    updateSidebarTasksSummary(tasks)
                    syncStatusWithTasks(tasks)
                }
            }
        }

        updateModeUi()
        renderHistory()
        SyncScheduler.reschedule(this)
        SyncScheduler.scheduleQueueProcessing(this)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        updateModeUi()
        TaskTrackerStore.refresh(this)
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
        progressBar.visibility = View.VISIBLE
        latestActionsRow.visibility = View.GONE
        statusText.text = "Queued \"$displayName\" for conversion in background..."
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
        val (added, queued) = ArticleQueueStore.enqueueAndGet(this, QueuedArticle(url = url))
        TaskTrackerStore.ensureTaskForQueueItem(this, queued)
        SyncScheduler.scheduleQueueProcessing(this)
        urlInput.setText("")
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
            val (_, queued) = ArticleQueueStore.enqueueAndGet(this, QueuedArticle(url = url))
            TaskTrackerStore.ensureTaskForQueueItem(this, queued)
            SyncScheduler.scheduleQueueProcessing(this)
            statusText.text = "You appear offline. Added to Offline Retry Queue — will convert and send automatically once back online."
            return
        }

        val initialStage = if (webViewExtractMutex.isLocked) {
            "Waiting for active extraction..."
        } else {
            "Fetching full article & metadata..."
        }
        val task = TaskTrackerStore.createTask(
            this,
            ConversionTask(
                kind = TaskTrackerStore.KIND_ARTICLE,
                title = url,
                subtitle = "Web Article",
                sourceLabel = url,
                status = if (webViewExtractMutex.isLocked) {
                    TaskTrackerStore.STATUS_PENDING
                } else {
                    TaskTrackerStore.STATUS_RUNNING
                },
                stage = initialStage,
                progress = if (webViewExtractMutex.isLocked) 0 else 15,
                currentStep = if (webViewExtractMutex.isLocked) 0 else 1,
                totalSteps = 4
            )
        )

        progressBar.visibility = View.VISIBLE
        latestActionsRow.visibility = View.GONE
        statusText.text = initialStage

        val job = lifecycleScope.launch {
            var builtArticle: ExtractedArticle? = null
            var builtEpub: File? = null
            try {
                val article = webViewExtractMutex.withLock {
                    TaskTrackerStore.updateProgress(
                        this@MainActivity,
                        task.id,
                        stage = "Fetching full article & metadata...",
                        progress = 20,
                        currentStep = 1,
                        totalSteps = 4
                    )
                    statusText.text = "Fetching full article & metadata..."
                    MediumExtractor.extract(webView, url)
                }
                builtArticle = article
                val stats = article.formattedReadingStats()
                val subtitle = "${article.author} • $stats"
                TaskTrackerStore.updateProgress(
                    this@MainActivity,
                    task.id,
                    stage = "Building EPUB...",
                    progress = 55,
                    currentStep = 2,
                    totalSteps = 4,
                    title = article.title,
                    subtitle = subtitle
                )
                statusText.text = "Building EPUB: \"${article.title}\" ($stats)..."
                val epubFile = EpubBuilder.build(this@MainActivity, article)
                builtEpub = epubFile

                latestEpubFile = epubFile
                latestArticleTitle = article.title
                latestActionsRow.visibility = View.VISIBLE

                val config = currentConfig()
                val autoEmail = config.isConfigured() && prefs.getBoolean("autoEmailEnabled", true)
                if (autoEmail) {
                    TaskTrackerStore.updateProgress(
                        this@MainActivity,
                        task.id,
                        stage = "Emailing EPUB to ${config.kindleEmail}...",
                        progress = 80,
                        currentStep = 3,
                        totalSteps = 4,
                        outputEpubPath = epubFile.absolutePath
                    )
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
                    TaskTrackerStore.markCompleted(
                        this@MainActivity,
                        task.id,
                        stage = "Sent to ${config.kindleEmail}",
                        outputEpubPath = epubFile.absolutePath,
                        title = article.title,
                        subtitle = subtitle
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
                    TaskTrackerStore.markCompleted(
                        this@MainActivity,
                        task.id,
                        stage = "EPUB ready — opened in Kindle app",
                        outputEpubPath = epubFile.absolutePath,
                        title = article.title,
                        subtitle = subtitle
                    )
                    statusText.text = "Built \"${article.title}\" ($stats). Opening Kindle app..."
                    KindleSender.shareToKindleApp(this@MainActivity, epubFile, article)
                }
                renderHistory()
            } catch (ce: CancellationException) {
                TaskTrackerStore.markCancelled(this@MainActivity, task.id, "Cancelled")
                statusText.text = "Conversion cancelled."
                throw ce
            } catch (e: Exception) {
                if (isRetryableError(e)) {
                    val (_, queued) = ArticleQueueStore.enqueueAndGet(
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
                    TaskTrackerStore.linkQueueItem(
                        this@MainActivity,
                        task.id,
                        queueItemId = queued.id,
                        stage = "Queued for retry (${e.message ?: "offline"})",
                        progress = if (builtEpub != null) 75 else 0,
                        outputEpubPath = builtEpub?.absolutePath
                    )
                    SyncScheduler.scheduleQueueProcessing(this@MainActivity)
                    statusText.text = "Connection error (${e.message ?: "offline"}). Saved to Offline Retry Queue — will retry automatically when connected."
                } else {
                    val err = e.message ?: "Failed to convert article."
                    TaskTrackerStore.markFailed(this@MainActivity, task.id, err, "Failed: $err")
                    statusText.text = "Error: $err"
                }
            } finally {
                TaskTrackerStore.unregisterDirectExecution(task.id)
                if (TaskTrackerStore.getTasks(this@MainActivity).none { it.status == TaskTrackerStore.STATUS_RUNNING }) {
                    progressBar.visibility = View.GONE
                }
            }
        }
        TaskTrackerStore.registerDirectExecution(task.id) {
            job.cancel()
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
                val (_, queued) = ArticleQueueStore.enqueueAndGet(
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
                TaskTrackerStore.ensureTaskForQueueItem(this, queued)
                SyncScheduler.scheduleQueueProcessing(this)
                statusText.text = "Offline — queued \"${entry.title}\" to re-send automatically when connected."
                return
            }

            val task = TaskTrackerStore.createTask(
                this,
                ConversionTask(
                    kind = TaskTrackerStore.KIND_ARTICLE,
                    title = entry.title,
                    subtitle = "${entry.author} • Re-send",
                    sourceLabel = entry.sourceUrl,
                    status = TaskTrackerStore.STATUS_RUNNING,
                    stage = "Emailing EPUB to ${config.kindleEmail}...",
                    progress = 75,
                    currentStep = 3,
                    totalSteps = 4,
                    outputEpubPath = epubFile.absolutePath
                )
            )
            progressBar.visibility = View.VISIBLE
            statusText.text = "Re-sending \"${entry.title}\" to ${config.kindleEmail}..."
            val job = lifecycleScope.launch {
                try {
                    KindleSender.sendViaSmtp(epubFile, article, config)
                    HistoryStore.updateAfterResend(
                        this@MainActivity,
                        entry.id,
                        HistoryStore.STATUS_SENT_EMAIL,
                        "Re-sent to ${config.kindleEmail}"
                    )
                    TaskTrackerStore.markCompleted(
                        this@MainActivity,
                        task.id,
                        stage = "Re-sent to ${config.kindleEmail}",
                        outputEpubPath = epubFile.absolutePath
                    )
                    latestEpubFile = epubFile
                    latestArticleTitle = entry.title
                    latestActionsRow.visibility = View.VISIBLE
                    statusText.text = "Re-sent \"${entry.title}\" to your Kindle!"
                    renderHistory()
                } catch (ce: CancellationException) {
                    TaskTrackerStore.markCancelled(this@MainActivity, task.id, "Cancelled")
                    throw ce
                } catch (e: Exception) {
                    if (isRetryableError(e)) {
                        val (_, queued) = ArticleQueueStore.enqueueAndGet(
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
                        TaskTrackerStore.linkQueueItem(
                            this@MainActivity,
                            task.id,
                            queueItemId = queued.id,
                            stage = "Queued for retry (${e.message ?: "error"})",
                            progress = 75,
                            outputEpubPath = epubFile.absolutePath
                        )
                        SyncScheduler.scheduleQueueProcessing(this@MainActivity)
                        statusText.text = "Delivery error — queued \"${entry.title}\" for automatic retry."
                    } else {
                        val err = e.message ?: "Error"
                        TaskTrackerStore.markFailed(this@MainActivity, task.id, err, "Re-send failed: $err")
                        statusText.text = "Re-send failed: $err"
                    }
                } finally {
                    TaskTrackerStore.unregisterDirectExecution(task.id)
                    if (TaskTrackerStore.getTasks(this@MainActivity).none { it.status == TaskTrackerStore.STATUS_RUNNING }) {
                        progressBar.visibility = View.GONE
                    }
                }
            }
            TaskTrackerStore.registerDirectExecution(task.id) {
                job.cancel()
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

    private fun openEditBookMetadataDialog(
        epubFile: File,
        initialTitle: String,
        initialAuthor: String,
        historyId: String?
    ) {
        val config = currentConfig()
        val autoEmail = config.isConfigured() && prefs.getBoolean("autoEmailEnabled", true)
        BookMetadataDialog.show(
            activity = this,
            currentTitle = initialTitle,
            currentAuthor = initialAuthor,
            autoEmailEnabled = autoEmail
        ) { chosenTitle, chosenAuthor, coverUrl, sendToKindle ->
            val task = TaskTrackerStore.createTask(
                this,
                ConversionTask(
                    kind = TaskTrackerStore.KIND_BOOK,
                    title = chosenTitle,
                    subtitle = "$chosenAuthor • Updating cover & metadata",
                    sourceLabel = epubFile.name,
                    status = TaskTrackerStore.STATUS_RUNNING,
                    stage = "Applying cover & metadata...",
                    progress = 20
                )
            )
            progressBar.visibility = View.VISIBLE
            statusText.text = "Updating cover & metadata for \"$chosenTitle\"..."

            lifecycleScope.launch {
                try {
                    val rawCover = if (coverUrl.isNotBlank()) {
                        withContext(Dispatchers.IO) {
                            EpubBuilder.downloadAsKindleJpeg(coverUrl)
                        }
                    } else {
                        null
                    }
                    val isRtl = ArticleTextUtils.containsArabic(chosenTitle)
                    val coverBytes = EpubBuilder.renderFullBleedBookCover(
                        rawCoverBytes = rawCover,
                        title = chosenTitle,
                        author = chosenAuthor,
                        subtitleStats = "EPUB Book",
                        isRtl = isRtl
                    )
                    TaskTrackerStore.updateProgress(
                        this@MainActivity,
                        task.id,
                        stage = "Patching EPUB metadata...",
                        progress = 60
                    )
                    val patchedFile = EpubMetadataPatcher.patchEpub(
                        context = this@MainActivity,
                        sourceEpubFile = epubFile,
                        officialTitle = chosenTitle,
                        officialAuthor = chosenAuthor,
                        coverJpegBytes = coverBytes,
                        isRtlBook = isRtl
                    )

                    latestEpubFile = patchedFile
                    latestArticleTitle = chosenTitle
                    latestActionsRow.visibility = View.VISIBLE

                    val extractedMeta = ExtractedArticle(
                        title = chosenTitle,
                        author = chosenAuthor,
                        htmlBody = "",
                        sourceUrl = "epub://${patchedFile.name}",
                        wordCount = 0,
                        readingTimeMinutes = 1,
                        isRtl = isRtl
                    )

                    var finalStatus = HistoryStore.STATUS_READY_LOCAL
                    var finalDetail = "Cover & metadata updated"

                    if (sendToKindle) {
                        if (autoEmail) {
                            TaskTrackerStore.updateProgress(
                                this@MainActivity,
                                task.id,
                                stage = "Emailing updated EPUB to ${config.kindleEmail}...",
                                progress = 85,
                                outputEpubPath = patchedFile.absolutePath
                            )
                            KindleSender.sendViaSmtp(patchedFile, extractedMeta, config)
                            finalStatus = HistoryStore.STATUS_SENT_EMAIL
                            finalDetail = "Sent updated EPUB to ${config.kindleEmail}"
                            statusText.text = "Sent updated \"$chosenTitle\" to your Kindle!"
                        } else {
                            finalStatus = HistoryStore.STATUS_SHARED_KINDLE
                            finalDetail = "Updated & opened in Kindle app"
                            statusText.text = "Updated \"$chosenTitle\". Opening Kindle app..."
                            KindleSender.shareToKindleApp(this@MainActivity, patchedFile, extractedMeta)
                        }
                    } else {
                        statusText.text = "Updated cover & metadata for \"$chosenTitle\"!"
                    }

                    if (historyId != null) {
                        HistoryStore.updateEntryMetadataAndFile(
                            context = this@MainActivity,
                            id = historyId,
                            title = chosenTitle,
                            author = chosenAuthor,
                            newEpubPath = patchedFile.absolutePath,
                            status = finalStatus,
                            statusDetail = finalDetail
                        )
                    } else {
                        HistoryStore.record(
                            this@MainActivity,
                            HistoryEntry(
                                title = chosenTitle,
                                author = chosenAuthor,
                                sourceUrl = "epub://${patchedFile.name}",
                                status = finalStatus,
                                statusDetail = finalDetail,
                                epubPath = patchedFile.absolutePath
                            )
                        )
                    }

                    TaskTrackerStore.markCompleted(
                        this@MainActivity,
                        task.id,
                        stage = finalDetail,
                        outputEpubPath = patchedFile.absolutePath,
                        title = chosenTitle,
                        subtitle = "$chosenAuthor • EPUB"
                    )
                    renderHistory()
                } catch (e: Exception) {
                    val err = e.message ?: "Failed to update cover & metadata."
                    TaskTrackerStore.markFailed(this@MainActivity, task.id, err, "Failed: $err")
                    statusText.text = "Error: $err"
                } finally {
                    if (TaskTrackerStore.getTasks(this@MainActivity).none { it.status == TaskTrackerStore.STATUS_RUNNING }) {
                        progressBar.visibility = View.GONE
                    }
                }
            }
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

    private fun renderTasksSection(tasks: List<ConversionTask>) {
        if (tasks.isEmpty()) {
            tasksCard.visibility = View.GONE
            tasksContainer.removeAllViews()
            return
        }

        tasksCard.visibility = View.VISIBLE
        val now = System.currentTimeMillis()
        val recentWindowMs = 10 * 60 * 1000L
        val activeOrFailed = tasks.filter { it.isActive() || it.status == TaskTrackerStore.STATUS_FAILED }
        val recentFinished = tasks.filter {
            it.isFinished() &&
                it.status != TaskTrackerStore.STATUS_FAILED &&
                (now - (if (it.completedAtMillis > 0L) it.completedAtMillis else it.updatedAtMillis)) <= recentWindowMs
        }.take(3)
        val visibleTasks = activeOrFailed + recentFinished

        val activeCount = tasks.count { it.isActive() }
        val queueCount = ArticleQueueStore.getQueue(this).size
        runQueueButton.visibility = if (queueCount > 0) View.VISIBLE else View.GONE

        if (visibleTasks.isEmpty()) {
            val completedCount = tasks.count { it.status == TaskTrackerStore.STATUS_COMPLETED }
            tasksHeaderText.text = "DOWNLOAD & TASK HISTORY (${tasks.size})"
            tasksIdleSummaryText.visibility = View.VISIBLE
            tasksIdleSummaryText.text = "$completedCount completed conversion(s). Tap History to view all."
            tasksContainer.visibility = View.GONE
            tasksContainer.removeAllViews()
        } else {
            tasksHeaderText.text = if (activeCount > 0) {
                "TASKS & CONVERSIONS ($activeCount ACTIVE)"
            } else {
                "RECENT CONVERSIONS"
            }
            tasksIdleSummaryText.visibility = View.GONE
            tasksContainer.visibility = View.VISIBLE
            TaskCardRenderer.render(
                context = this,
                container = tasksContainer,
                tasks = visibleTasks,
                callbacks = taskCallbacks,
                useCardElevation = false
            )
        }
    }

    private fun updateSidebarTasksSummary(tasks: List<ConversionTask>) {
        val running = tasks.count { it.status == TaskTrackerStore.STATUS_RUNNING }
        val pending = tasks.count { it.status == TaskTrackerStore.STATUS_PENDING }
        val completed = tasks.count { it.status == TaskTrackerStore.STATUS_COMPLETED }
        val failed = tasks.count { it.status == TaskTrackerStore.STATUS_FAILED }
        val parts = mutableListOf<String>()
        if (running > 0) parts.add("$running working")
        if (pending > 0) parts.add("$pending pending")
        if (completed > 0) parts.add("$completed done")
        if (failed > 0) parts.add("$failed failed")
        sidebarTasksSummary.text = if (parts.isEmpty()) {
            "View pending & active conversions"
        } else {
            parts.joinToString(" • ")
        }
    }

    private fun syncStatusWithTasks(tasks: List<ConversionTask>) {
        val anyRunning = tasks.any { it.status == TaskTrackerStore.STATUS_RUNNING }
        progressBar.visibility = if (anyRunning) View.VISIBLE else View.GONE

        val runningBook = tasks.firstOrNull {
            it.status == TaskTrackerStore.STATUS_RUNNING &&
                (it.kind == TaskTrackerStore.KIND_PDF || it.kind == TaskTrackerStore.KIND_BOOK)
        }
        if (runningBook != null) {
            val pctPart = if (runningBook.progress > 0) " (${runningBook.progress}%)" else ""
            statusText.text = "${runningBook.stage}$pctPart"
        }

        val currentRunning = tasks.filter { it.status == TaskTrackerStore.STATUS_RUNNING }.map { it.id }.toSet()
        trackedRunningTaskIds.addAll(currentRunning)

        val finishedJustNow = trackedRunningTaskIds.filter { id ->
            val task = tasks.firstOrNull { it.id == id }
            task != null && !task.isActive()
        }
        if (finishedJustNow.isNotEmpty()) {
            trackedRunningTaskIds.removeAll(finishedJustNow.toSet())
            renderHistory()

            val latestDone = tasks.firstOrNull { it.id in finishedJustNow }
            if (latestDone != null && (latestDone.workId.isNotBlank() || latestDone.queueItemId.isNotBlank())) {
                statusText.text = if (latestDone.status == TaskTrackerStore.STATUS_FAILED) {
                    "Error: ${latestDone.errorMessage.ifBlank { latestDone.stage }}"
                } else {
                    "${latestDone.title}: ${latestDone.stage}"
                }
                if (latestDone.status == TaskTrackerStore.STATUS_COMPLETED && latestDone.hasOutputEpub()) {
                    latestEpubFile = File(latestDone.outputEpubPath)
                    latestArticleTitle = latestDone.title
                    latestActionsRow.visibility = View.VISIBLE
                }
            }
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

            val actionsRow1 = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            val resendBtn = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "Re-send"
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.brand_green_text))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (6f * density).toInt()
                }
                setOnClickListener { resendHistoryEntry(entry) }
            }

            val editCoverBtn = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "Edit Cover"
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.brand_green_text))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    val file = File(entry.epubPath)
                    if (file.exists()) {
                        openEditBookMetadataDialog(file, entry.title, entry.author, entry.id)
                    } else {
                        Toast.makeText(this@MainActivity, "Cached EPUB missing — tap Re-send to rebuild.", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            actionsRow1.addView(resendBtn)
            actionsRow1.addView(editCoverBtn)

            val actionsRow2 = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (2f * density).toInt()
                }
            }

            val shareBtn = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "Share"
                textSize = 12f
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
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener {
                    exportEpubToDownloads(File(entry.epubPath), entry.title)
                }
            }

            actionsRow2.addView(shareBtn)
            actionsRow2.addView(saveBtn)

            inner.addView(headerRow)
            inner.addView(subtitleView)
            inner.addView(metaRow)
            inner.addView(actionsRow1)
            inner.addView(actionsRow2)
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
