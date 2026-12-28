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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
        const val KEY_TASK_ID = "task_id"

        const val KEY_STATUS = "progress_status"
        const val KEY_EPUB_PATH = "output_epub_path"
        const val KEY_TITLE = "output_title"

        const val MODE_RAW_PDF = "RAW_PDF"
        const val MODE_RAW_PDF_CONVERT = "RAW_PDF_CONVERT"

        private const val CHANNEL_ID = "book_ocr_channel"
        private const val NOTIFICATION_ID = 4102

        private val conversionMutex = Mutex()
    }

    override suspend fun doWork(): Result {
        val filePath = inputData.getString(KEY_FILE_PATH).orEmpty()
        val displayName = inputData.getString(KEY_DISPLAY_NAME).orEmpty().ifBlank { "Imported Book" }
        val ext = inputData.getString(KEY_FILE_EXT).orEmpty().lowercase()
        val pdfMode = inputData.getString(KEY_PDF_MODE).orEmpty().ifBlank { PdfBookProcessor.MODE_AUTO }
        val taskId = inputData.getString(KEY_TASK_ID).orEmpty().ifBlank {
            TaskTrackerStore.createTask(
                applicationContext,
                ConversionTask(
                    kind = if (ext == "pdf") TaskTrackerStore.KIND_PDF else TaskTrackerStore.KIND_BOOK,
                    title = displayName,
                    sourceLabel = displayName,
                    status = TaskTrackerStore.STATUS_PENDING,
                    stage = "Queued for conversion...",
                    retryFilePath = filePath,
                    retryFileExt = ext,
                    retryPdfMode = pdfMode,
                    workId = id.toString()
                )
            ).id
        }

        val inputFile = File(filePath)
        if (!inputFile.exists()) {
            val err = "Import failed: file no longer exists."
            TaskTrackerStore.markFailed(applicationContext, taskId, err)
            return Result.failure(workDataOf(KEY_STATUS to err))
        }

        val cleanTitle = displayName.substringBeforeLast('.').ifBlank { "Imported Book" }
        if (conversionMutex.isLocked) {
            TaskTrackerStore.markPendingRetry(
                applicationContext,
                taskId,
                "Waiting in queue for active conversion..."
            )
        }

        return try {
            conversionMutex.withLock {
                if (isStopped) {
                    deleteInputFileQuietly(inputFile)
                    TaskTrackerStore.markCancelled(applicationContext, taskId, "Cancelled")
                    return@withLock Result.failure()
                }

            ensureChannel()
            TaskTrackerStore.markRunning(
                applicationContext,
                taskId,
                "Preparing \"$cleanTitle\"...",
                progress = 2
            )
            setForegroundSafely("Preparing \"$cleanTitle\"...", 2)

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
                        val err = "Enable Auto-Email in Account Settings to email raw PDFs directly."
                        TaskTrackerStore.markFailed(applicationContext, taskId, err)
                        return@withLock Result.failure(workDataOf(KEY_STATUS to err))
                    }
                    publishProgress(taskId, "Emailing PDF \"$cleanTitle\" to ${config.kindleEmail}...", 45)
                    val subject = if (pdfMode == MODE_RAW_PDF_CONVERT) "Convert" else cleanTitle
                    KindleSender.sendFileViaSmtp(
                        file = inputFile,
                        subjectText = subject,
                        bodyText = "Book PDF sent via Medium2Kindle: $cleanTitle",
                        config = config
                    )
                    deleteInputFileQuietly(inputFile)
                    val msg = "Sent raw PDF \"$cleanTitle\" to ${config.kindleEmail}!"
                    TaskTrackerStore.markCompleted(
                        applicationContext,
                        taskId,
                        stage = "Sent raw PDF to ${config.kindleEmail}",
                        title = cleanTitle
                    )
                    return@withLock Result.success(workDataOf(KEY_STATUS to msg, KEY_TITLE to cleanTitle))
                }

                val epubFile: File
                val historyArticle: ExtractedArticle

                if (ext == "epub") {
                    publishProgress(taskId, "Inspecting EPUB structure & metadata...", 18)
                    val inspected = EpubMetadataPatcher.inspectEpub(inputFile, cleanTitle)
                    val baseTitle = listOf(inspected.title, inspected.firstHeading, cleanTitle)
                        .firstOrNull { !BookMetadataFetcher.isGenericPlaceholderTitle(it) }
                        ?: BookMetadataFetcher.cleanBookQuery(cleanTitle).ifBlank { cleanTitle }
                    val authorHint = inspected.author
                        .takeUnless { BookMetadataFetcher.isGenericPlaceholderTitle(it) }
                        .orEmpty()

                    publishProgress(taskId, "Fetching official title, author & cover...", 42)
                    val candidates = BookMetadataFetcher.searchCandidates(baseTitle, authorHint)
                    val best = candidates.firstOrNull { it.score > 0 } ?: candidates.firstOrNull()

                    val finalTitle = best?.title?.takeIf { it.isNotBlank() }
                        ?: BookMetadataFetcher.cleanBookQuery(baseTitle).ifBlank { cleanTitle }
                    val finalAuthor = best?.author
                        ?.takeUnless { BookMetadataFetcher.isGenericPlaceholderTitle(it) }
                        ?: authorHint.ifBlank { "Unknown Author" }

                    // Try downloading cover from best match, then up to 2 fallback candidates, then existing EPUB cover
                    val coverUrlsToTry = buildList {
                        best?.coverUrl?.takeIf { it.isNotBlank() }?.let { add(it) }
                        candidates.asSequence()
                            .filter { it.coverUrl.isNotBlank() && it.coverUrl != best?.coverUrl }
                            .take(2)
                            .forEach { add(it.coverUrl) }
                    }
                    var rawCover: ByteArray? = null
                    for (url in coverUrlsToTry) {
                        rawCover = EpubBuilder.downloadAsKindleJpeg(url)
                        if (rawCover != null) break
                    }
                    if (rawCover == null) {
                        rawCover = inspected.existingCoverBytes
                    }

                    val words = inspected.wordCount
                    val mins = ArticleTextUtils.estimateReadingMinutes(words)
                    val statsLabel = if (words > 0) {
                        ArticleTextUtils.formatReadingStats(words, mins)
                    } else {
                        "EPUB Book"
                    }
                    val isRtl = inspected.isRtl || ArticleTextUtils.containsArabic(finalTitle)

                    val coverBytes = EpubBuilder.renderFullBleedBookCover(
                        rawCoverBytes = rawCover,
                        title = finalTitle,
                        author = finalAuthor,
                        subtitleStats = statsLabel,
                        isRtl = isRtl
                    )

                    publishProgress(taskId, "Applying official cover & metadata to \"$finalTitle\"...", 74)
                    epubFile = EpubMetadataPatcher.patchEpub(
                        context = applicationContext,
                        sourceEpubFile = inputFile,
                        officialTitle = finalTitle,
                        officialAuthor = finalAuthor,
                        coverJpegBytes = coverBytes,
                        isRtlBook = isRtl
                    )
                    historyArticle = ExtractedArticle(
                        title = finalTitle,
                        author = finalAuthor,
                        htmlBody = "",
                        sourceUrl = "epub://$displayName",
                        wordCount = words,
                        readingTimeMinutes = mins,
                        isRtl = isRtl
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
                            onProgress = { p ->
                                publishProgress(taskId, p.message, p.percent, p.currentStep, p.totalSteps)
                            }
                        )
                        "docx" -> {
                            publishProgress(taskId, "Parsing Word document \"$cleanTitle\"...", 30)
                            LocalDocumentParser.parseDocx(inputFile, cleanTitle, sourceLabel)
                        }
                        "html", "htm" -> {
                            publishProgress(taskId, "Parsing HTML book \"$cleanTitle\"...", 30)
                            LocalDocumentParser.parseHtml(inputFile, cleanTitle, sourceLabel)
                        }
                        else -> {
                            publishProgress(taskId, "Parsing text book \"$cleanTitle\"...", 30)
                            LocalDocumentParser.parseTextOrMarkdown(inputFile, cleanTitle, sourceLabel)
                        }
                    }

                    val stats = article.formattedReadingStats()
                    publishProgress(taskId, "Building EPUB for \"$cleanTitle\" ($stats)...", 84)
                    epubFile = EpubBuilder.build(applicationContext, article)
                    historyArticle = article
                }

                val stats = if (historyArticle.wordCount > 0) " (${historyArticle.formattedReadingStats()})" else ""
                val subtitle = buildCompletedSubtitle(ext, historyArticle)

                if (autoEmail) {
                    publishProgress(taskId, "Emailing EPUB to ${config.kindleEmail}...", 92)
                    try {
                        KindleSender.sendViaSmtp(epubFile, historyArticle, config)
                        deleteInputFileQuietly(inputFile)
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
                        TaskTrackerStore.markCompleted(
                            applicationContext,
                            taskId,
                            stage = "Sent to ${config.kindleEmail}",
                            outputEpubPath = epubFile.absolutePath,
                            title = historyArticle.title,
                            subtitle = subtitle
                        )
                        return@withLock Result.success(
                            workDataOf(
                                KEY_STATUS to doneMsg,
                                KEY_EPUB_PATH to epubFile.absolutePath,
                                KEY_TITLE to historyArticle.title
                            )
                        )
                    } catch (smtpErr: Exception) {
                        deleteInputFileQuietly(inputFile)
                        val (_, queued) = ArticleQueueStore.enqueueAndGet(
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
                        TaskTrackerStore.linkQueueItem(
                            applicationContext,
                            taskId,
                            queueItemId = queued.id,
                            stage = "EPUB built — queued for email retry (${smtpErr.message ?: "offline"})",
                            progress = 90,
                            outputEpubPath = epubFile.absolutePath
                        )
                        SyncScheduler.scheduleQueueProcessing(applicationContext)
                        val queuedMsg = "Built \"${historyArticle.title}\"$stats. Email deferred (${smtpErr.message}) — added to Retry Queue."
                        return@withLock Result.success(
                            workDataOf(
                                KEY_STATUS to queuedMsg,
                                KEY_EPUB_PATH to epubFile.absolutePath,
                                KEY_TITLE to historyArticle.title
                            )
                        )
                    }
                } else {
                    deleteInputFileQuietly(inputFile)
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
                    TaskTrackerStore.markCompleted(
                        applicationContext,
                        taskId,
                        stage = "EPUB ready — tap Share or Save",
                        outputEpubPath = epubFile.absolutePath,
                        title = historyArticle.title,
                        subtitle = subtitle
                    )
                    return@withLock Result.success(
                        workDataOf(
                            KEY_STATUS to readyMsg,
                            KEY_EPUB_PATH to epubFile.absolutePath,
                            KEY_TITLE to historyArticle.title
                        )
                    )
                }
            } catch (ce: CancellationException) {
                deleteInputFileQuietly(inputFile)
                TaskTrackerStore.markCancelled(applicationContext, taskId, "Cancelled")
                throw ce
            } catch (e: Exception) {
                val err = e.message ?: "Failed"
                TaskTrackerStore.markFailed(
                    applicationContext,
                    taskId,
                    error = err,
                    stage = "Failed: $err"
                )
                return@withLock Result.failure(
                    workDataOf(KEY_STATUS to "Book conversion error: $err")
                )
            }
        }
        } catch (ce: CancellationException) {
            deleteInputFileQuietly(inputFile)
            TaskTrackerStore.markCancelled(applicationContext, taskId, "Cancelled")
            throw ce
        }
    }

    private fun buildCompletedSubtitle(ext: String, article: ExtractedArticle): String? {
        if (ext == "epub") {
            val parts = mutableListOf<String>()
            if (article.author.isNotBlank()) parts.add(article.author)
            parts.add("EPUB")
            if (article.wordCount > 0) parts.add(article.formattedReadingStats())
            return parts.joinToString(" • ")
        }
        if (article.wordCount <= 0) return null
        val prefix = if (ext == "pdf") "PDF" else ext.uppercase()
        return "$prefix • ${article.formattedReadingStats()}"
    }

    private fun deleteInputFileQuietly(file: File) {
        try {
            if (file.exists()) file.delete()
        } catch (_: Exception) {
        }
    }

    private suspend fun publishProgress(
        taskId: String,
        message: String,
        percent: Int = -1,
        currentStep: Int = -1,
        totalSteps: Int = -1
    ) {
        setProgress(workDataOf(KEY_STATUS to message))
        setForegroundSafely(message, percent)
        TaskTrackerStore.updateProgress(
            applicationContext,
            id = taskId,
            stage = message,
            progress = percent,
            currentStep = currentStep,
            totalSteps = totalSteps
        )
    }

    private suspend fun setForegroundSafely(message: String, percent: Int = -1) {
        try {
            setForeground(createForegroundInfo(message, percent))
        } catch (_: Exception) {
        }
    }

    private fun createForegroundInfo(message: String, percent: Int): ForegroundInfo {
        val builder = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_book)
            .setContentTitle("Medium2Kindle Book Converter")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setOngoing(true)
            .setOnlyAlertOnce(true)

        if (percent in 0..100) {
            builder.setProgress(100, percent, false)
        } else {
            builder.setProgress(100, 0, true)
        }

        val notification = builder.build()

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
