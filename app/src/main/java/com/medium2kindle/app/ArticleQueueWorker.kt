package com.medium2kindle.app

import android.content.Context
import android.webkit.WebView
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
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
                ArticleQueueStore.markProcessing(applicationContext, item.id)
                try {
                    val existingFile = item.cachedEpubPath
                        .takeIf { it.isNotBlank() }
                        ?.let { File(it) }
                        ?.takeIf { it.exists() }

                    val (article, epubFile) = if (existingFile != null) {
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
                        val built = EpubBuilder.build(applicationContext, finalArticle)
                        finalArticle to built
                    }

                    if (autoEmail) {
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
                    }

                    ArticleQueueStore.remove(applicationContext, item.id)
                } catch (e: Exception) {
                    val retries = ArticleQueueStore.markFailed(
                        applicationContext,
                        item.id,
                        e.message ?: "Failed to process queued article"
                    )
                    if (retries < ArticleQueueStore.MAX_AUTO_RETRIES) {
                        shouldRetry = true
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
}
