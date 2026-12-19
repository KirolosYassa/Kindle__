package com.medium2kindle.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import java.util.UUID

class BookConversionWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        const val KEY_FILE_PATH = "file_path"
        const val KEY_DISPLAY_NAME = "display_name"
        const val KEY_FILE_EXT = "file_ext"
        const val KEY_PDF_MODE = "pdf_mode"

        const val KEY_STATUS = "progress_status"
        const val KEY_EPUB_PATH = "output_epub_path"
        const val KEY_TITLE = "output_title"

        const val MODE_RAW_PDF = "RAW_PDF"
        const val MODE_RAW_PDF_CONVERT = "RAW_PDF_CONVERT"

        private const val CHANNEL_ID = "book_ocr_channel"
        private const val NOTIFICATION_ID = 4102
    }

    override suspend fun doWork(): Result {
        val filePath = inputData.getString(KEY_FILE_PATH).orEmpty()
        val displayName = inputData.getString(KEY_DISPLAY_NAME).orEmpty().ifBlank { "Imported Book" }
        val ext = inputData.getString(KEY_FILE_EXT).orEmpty().lowercase()
        val pdfMode = inputData.getString(KEY_PDF_MODE).orEmpty().ifBlank { PdfBookProcessor.MODE_AUTO }

        val inputFile = File(filePath)
        if (!inputFile.exists()) {
            return Result.failure(workDataOf(KEY_STATUS to "Import failed: file no longer exists."))
        }

        val cleanTitle = displayName.substringBeforeLast('.').ifBlank { "Imported Book" }
        ensureChannel()
        setForegroundSafely("Preparing \"$cleanTitle\"...")

        val prefs = applicationContext.getSharedPreferences("m2k_prefs", Context.MODE_PRIVATE)
        val config = SmtpConfig(
            kindleEmail = prefs.getString("kindleEmail", "").orEmpty().trim(),
            senderEmail = prefs.getString("senderEmail", "").orEmpty().trim(),
            appPassword = prefs.getString("appPassword", "").orEmpty().trim()
        )
        val autoEmail = config.isConfigured() && prefs.getBoolean("autoEmailEnabled", true)

        try {
            if (ext == "pdf" && (pdfMode == MODE_RAW_PDF || pdfMode == MODE_RAW_PDF_CONVERT)) {
                if (!autoEmail) {
                    return Result.failure(
                        workDataOf(KEY_STATUS to "Enable Auto-Email in Account Settings to email raw PDFs directly.")
                    )
                }
                publishProgress("Emailing PDF \"$cleanTitle\" to ${config.kindleEmail}...")
                val subject = if (pdfMode == MODE_RAW_PDF_CONVERT) "Convert" else cleanTitle
                KindleSender.sendFileViaSmtp(
                    file = inputFile,
                    subjectText = subject,
                    bodyText = "Book PDF sent via Medium2Kindle: $cleanTitle",
                    config = config
                )
                val msg = "Sent raw PDF \"$cleanTitle\" to ${config.kindleEmail}!"
                return Result.success(workDataOf(KEY_STATUS to msg, KEY_TITLE to cleanTitle))
            }

            val epubFile: File
            val historyArticle: ExtractedArticle

            if (ext == "epub") {
                publishProgress("Preparing EPUB \"$cleanTitle\"...")
                val baseDir = File(applicationContext.filesDir, "epubs").apply { mkdirs() }
                val folder = File(baseDir, UUID.randomUUID().toString().take(8)).apply { mkdirs() }
                val safeName = cleanTitle
                    .replace(Regex("[^\\p{L}\\p{N}._-]+"), "_")
                    .trim('_')
                    .take(60)
                    .ifBlank { "book" }
                epubFile = File(folder, "$safeName.epub")
                inputFile.copyTo(epubFile, overwrite = true)
                historyArticle = ExtractedArticle(
                    title = cleanTitle,
                    author = "Imported EPUB",
                    htmlBody = "",
                    sourceUrl = "local://$displayName",
                    wordCount = 0,
                    readingTimeMinutes = 1
                )
            } else {
                val ocrSettings = OcrSettings.load(applicationContext)
                val sourceLabel = "local://$displayName"
                val article = when (ext) {
                    "pdf" -> PdfBookProcessor.processPdfToArticle(
                        context = applicationContext,
                        pdfFile = inputFile,
                        bookTitle = cleanTitle,
                        sourceLabel = sourceLabel,
                        mode = pdfMode,
                        ocrSettings = ocrSettings,
                        onProgress = { msg -> publishProgress(msg) }
                    )
                    "docx" -> {
                        publishProgress("Parsing Word document \"$cleanTitle\"...")
                        LocalDocumentParser.parseDocx(inputFile, cleanTitle, sourceLabel)
                    }
                    "html", "htm" -> {
                        publishProgress("Parsing HTML book \"$cleanTitle\"...")
                        LocalDocumentParser.parseHtml(inputFile, cleanTitle, sourceLabel)
                    }
                    else -> {
                        publishProgress("Parsing text book \"$cleanTitle\"...")
                        LocalDocumentParser.parseTextOrMarkdown(inputFile, cleanTitle, sourceLabel)
                    }
                }

                val stats = article.formattedReadingStats()
                publishProgress("Building EPUB for \"$cleanTitle\" ($stats)...")
                epubFile = EpubBuilder.build(applicationContext, article)
                historyArticle = article
            }

            val stats = if (historyArticle.wordCount > 0) " (${historyArticle.formattedReadingStats()})" else ""
            if (autoEmail) {
                publishProgress("Emailing EPUB to ${config.kindleEmail}...")
                try {
                    KindleSender.sendViaSmtp(epubFile, historyArticle, config)
                    HistoryStore.record(
                        applicationContext,
                        HistoryEntry(
                            title = historyArticle.title,
                            author = historyArticle.author,
                            sourceUrl = historyArticle.sourceUrl,
                            wordCount = historyArticle.wordCount,
                            readingTimeMinutes = historyArticle.readingTimeMinutes,
                            status = HistoryStore.STATUS_SENT_EMAIL,
                            statusDetail = "Sent to ${config.kindleEmail}",
                            epubPath = epubFile.absolutePath
                        )
                    )
                    val doneMsg = "Sent \"${historyArticle.title}\"$stats to ${config.kindleEmail}!"
                    return Result.success(
                        workDataOf(
                            KEY_STATUS to doneMsg,
                            KEY_EPUB_PATH to epubFile.absolutePath,
                            KEY_TITLE to historyArticle.title
                        )
                    )
                } catch (smtpErr: Exception) {
                    ArticleQueueStore.enqueue(
                        applicationContext,
                        QueuedArticle(
                            url = "local://${UUID.randomUUID()}",
                            titleHint = historyArticle.title,
                            cachedEpubPath = epubFile.absolutePath,
                            cachedAuthor = historyArticle.author,
                            cachedWordCount = historyArticle.wordCount,
                            cachedReadingMins = historyArticle.readingTimeMinutes
                        )
                    )
                    SyncScheduler.scheduleQueueProcessing(applicationContext)
                    val queuedMsg = "Built \"${historyArticle.title}\"$stats. Email deferred (${smtpErr.message}) — added to Retry Queue."
                    return Result.success(
                        workDataOf(
                            KEY_STATUS to queuedMsg,
                            KEY_EPUB_PATH to epubFile.absolutePath,
                            KEY_TITLE to historyArticle.title
                        )
                    )
                }
            } else {
                HistoryStore.record(
                    applicationContext,
                    HistoryEntry(
                        title = historyArticle.title,
                        author = historyArticle.author,
                        sourceUrl = historyArticle.sourceUrl,
                        wordCount = historyArticle.wordCount,
                        readingTimeMinutes = historyArticle.readingTimeMinutes,
                        status = HistoryStore.STATUS_READY_LOCAL,
                        statusDetail = "Ready — tap Re-send, Share, or Save",
                        epubPath = epubFile.absolutePath
                    )
                )
                val readyMsg = "EPUB ready: \"${historyArticle.title}\"$stats. Tap Open / Share or Save to Downloads."
                return Result.success(
                    workDataOf(
                        KEY_STATUS to readyMsg,
                        KEY_EPUB_PATH to epubFile.absolutePath,
                        KEY_TITLE to historyArticle.title
                    )
                )
            }
        } catch (e: Exception) {
            return Result.failure(
                workDataOf(KEY_STATUS to "Book conversion error: ${e.message ?: "Failed"}")
            )
        } finally {
            try {
                if (inputFile.exists()) inputFile.delete()
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun publishProgress(message: String) {
        setProgress(workDataOf(KEY_STATUS to message))
        setForegroundSafely(message)
    }

    private suspend fun setForegroundSafely(message: String) {
        try {
            setForeground(createForegroundInfo(message))
        } catch (_: Exception) {
        }
    }

    private fun createForegroundInfo(message: String): ForegroundInfo {
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_book)
            .setContentTitle("Medium2Kindle Book Converter")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                ?: return
            val existing = nm.getNotificationChannel(CHANNEL_ID)
            if (existing == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "Book & PDF OCR Conversion",
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
        }
    }
}
