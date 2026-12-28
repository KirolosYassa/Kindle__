package com.medium2kindle.app

import android.content.Context
import android.webkit.WebView
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class ArticleQueueWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val queue = ArticleQueueStore.getQueue(applicationContext)
            .filter {
                it.status != ArticleQueueStore.STATUS_FAILED ||
                    it.retryCount < ArticleQueueStore.MAX_AUTO_RETRIES
            }
        if (queue.isEmpty()) {
            return Result.success()
        }

        val prefs = applicationContext.getSharedPreferences("m2k_prefs", Context.MODE_PRIVATE)
        val config = SmtpConfig(
            kindleEmail = prefs.getString("kindleEmail", "").orEmpty().trim(),
            senderEmail = prefs.getString("senderEmail", "").orEmpty().trim(),
            appPassword = prefs.getString("appPassword", "").orEmpty().trim()
        )
        val autoEmail = config.isConfigured() && prefs.getBoolean("autoEmailEnabled", true)

        var webView: WebView? = null
        var shouldRetry = false

        try {
            for (item in queue) {
                if (isStopped) break
                val task = TaskTrackerStore.ensureTaskForQueueItem(applicationContext, item)
                ArticleQueueStore.markProcessing(applicationContext, item.id)
                TaskTrackerStore.markRunning(
                    applicationContext,
                    task.id,
                    stage = "Starting...",
                    progress = if (item.cachedEpubPath.isNotBlank()) 75 else 10,
                    currentStep = if (item.cachedEpubPath.isNotBlank()) 3 else 1,
                    totalSteps = 4
                )

                try {
                    val existingFile = item.cachedEpubPath
                        .takeIf { it.isNotBlank() }
                        ?.let { File(it) }
                        ?.takeIf { it.exists() }

                    val (article, epubFile) = if (existingFile != null) {
                        TaskTrackerStore.updateProgress(
                            applicationContext,
                            task.id,
                            stage = "Preparing cached EPUB...",
                            progress = 75,
                            currentStep = 3,
                            totalSteps = 4,
                            outputEpubPath = existingFile.absolutePath
                        )
                        val cachedArticle = ExtractedArticle(
                            title = item.titleHint.ifBlank { existingFile.nameWithoutExtension },
                            author = item.cachedAuthor.ifBlank { "Author" },
                            htmlBody = "",
                            sourceUrl = item.url,
                            coverUrl = "",
                            wordCount = item.cachedWordCount,
                            readingTimeMinutes = item.cachedReadingMins
                        )
                        cachedArticle to existingFile
                    } else {
                        TaskTrackerStore.updateProgress(
                            applicationContext,
                            task.id,
                            stage = "Fetching article content...",
                            progress = 20,
                            currentStep = 1,
                            totalSteps = 4
                        )
                        val activeWebView = webView ?: withContext(Dispatchers.Main) {
                            WebView(applicationContext)
                        }.also { webView = it }

                        val extracted = MediumExtractor.extract(activeWebView, item.url)
                        val finalTitle = if (item.collectionPrefix.isNotBlank()) {
                            "[${item.collectionPrefix}] ${extracted.title}"
                        } else {
                            extracted.title
                        }
                        val finalArticle = extracted.copy(title = finalTitle)
                        val subtitle = "${finalArticle.author} • ${finalArticle.formattedReadingStats()}"
                        TaskTrackerStore.updateProgress(
                            applicationContext,
                            task.id,
                            stage = "Building EPUB...",
                            progress = 55,
                            currentStep = 2,
                            totalSteps = 4,
                            title = finalArticle.title,
                            subtitle = subtitle
                        )
                        val built = EpubBuilder.build(applicationContext, finalArticle)
                        TaskTrackerStore.updateProgress(
                            applicationContext,
                            task.id,
                            stage = "EPUB built...",
                            progress = 75,
                            currentStep = 3,
                            totalSteps = 4,
                            outputEpubPath = built.absolutePath
                        )
                        finalArticle to built
                    }

                    val completedSubtitle = buildSubtitle(article)
                    if (autoEmail) {
                        TaskTrackerStore.updateProgress(
                            applicationContext,
                            task.id,
                            stage = "Emailing EPUB to ${config.kindleEmail}...",
                            progress = 88,
                            currentStep = 3,
                            totalSteps = 4
                        )
                        KindleSender.sendViaSmtp(epubFile, article, config)
                        if (item.url.startsWith("http")) {
                            CollectionStore.markUrlSent(applicationContext, item.url)
                        }
                        HistoryStore.record(
                            applicationContext,
                            HistoryEntry(
                                title = article.title,
                                author = article.author,
                                sourceUrl = item.url,
                                collectionPrefix = item.collectionPrefix,
                                wordCount = article.effectiveWordCount(),
                                readingTimeMinutes = article.effectiveReadingMinutes(),
                                status = HistoryStore.STATUS_SENT_EMAIL,
                                statusDetail = "Sent from queue to ${config.kindleEmail}",
                                epubPath = epubFile.absolutePath
                            )
                        )
                        TaskTrackerStore.markCompleted(
                            applicationContext,
                            task.id,
                            stage = "Sent to ${config.kindleEmail}",
                            outputEpubPath = epubFile.absolutePath,
                            title = article.title,
                            subtitle = completedSubtitle
                        )
                    } else {
                        HistoryStore.record(
                            applicationContext,
                            HistoryEntry(
                                title = article.title,
                                author = article.author,
                                sourceUrl = item.url,
                                collectionPrefix = item.collectionPrefix,
                                wordCount = article.effectiveWordCount(),
                                readingTimeMinutes = article.effectiveReadingMinutes(),
                                status = HistoryStore.STATUS_READY_LOCAL,
                                statusDetail = "Built in queue — ready to Share or Save",
                                epubPath = epubFile.absolutePath
                            )
                        )
                        TaskTrackerStore.markCompleted(
                            applicationContext,
                            task.id,
                            stage = "EPUB ready — tap Share or Save",
                            outputEpubPath = epubFile.absolutePath,
                            title = article.title,
                            subtitle = completedSubtitle
                        )
                    }

                    ArticleQueueStore.remove(applicationContext, item.id)
                } catch (ce: CancellationException) {
                    ArticleQueueStore.resetToPending(applicationContext, item.id)
                    TaskTrackerStore.markCancelled(applicationContext, task.id, "Cancelled")
                    throw ce
                } catch (e: Exception) {
                    val errMsg = e.message ?: "Failed to process queued article"
                    val retries = ArticleQueueStore.markFailed(
                        applicationContext,
                        item.id,
                        errMsg
                    )
                    if (retries < ArticleQueueStore.MAX_AUTO_RETRIES) {
                        shouldRetry = true
                        TaskTrackerStore.markPendingRetry(
                            applicationContext,
                            task.id,
                            stage = "Retry $retries/${ArticleQueueStore.MAX_AUTO_RETRIES} scheduled ($errMsg)",
                            errorMessage = errMsg
                        )
                    } else {
                        TaskTrackerStore.markFailed(
                            applicationContext,
                            task.id,
                            error = errMsg,
                            stage = "Failed after $retries attempts"
                        )
                    }
                }
            }
        } finally {
            webView?.let { wv ->
                withContext(Dispatchers.Main) {
                    wv.destroy()
                }
            }
        }

        return if (shouldRetry) Result.retry() else Result.success()
    }

    private fun buildSubtitle(article: ExtractedArticle): String {
        val stats = if (article.effectiveWordCount() > 0) " • ${article.formattedReadingStats()}" else ""
        return "${article.author}$stats"
    }
}
