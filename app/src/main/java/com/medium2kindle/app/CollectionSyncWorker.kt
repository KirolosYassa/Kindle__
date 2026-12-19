package com.medium2kindle.app

import android.content.Context
import android.webkit.WebView
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CollectionSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("m2k_prefs", Context.MODE_PRIVATE)
        val config = SmtpConfig(
            kindleEmail = prefs.getString("kindleEmail", "").orEmpty().trim(),
            senderEmail = prefs.getString("senderEmail", "").orEmpty().trim(),
            appPassword = prefs.getString("appPassword", "").orEmpty().trim()
        )
        val autoEmail = config.isConfigured() && prefs.getBoolean("autoEmailEnabled", true)
        if (!autoEmail) {
            CollectionStore.setLastSyncStatus(applicationContext, "Skipped: Enable Auto-Email in Account Settings.")
            return Result.success()
        }

        val collections = CollectionStore.getCollections(applicationContext)
        if (collections.isEmpty()) {
            CollectionStore.setLastSyncStatus(applicationContext, "No watched collections configured.")
            return Result.success()
        }

        val sentSet = CollectionStore.getSentUrls(applicationContext).toMutableSet()
        var sentCount = 0
        var queuedCount = 0
        var lastError: String? = null

        val webView = withContext(Dispatchers.Main) { WebView(applicationContext) }
        try {
            for (collection in collections) {
                val extractedList = try {
                    MediumExtractor.extractListArticleUrls(webView, collection.url)
                } catch (e: Exception) {
                    lastError = e.message
                    ExtractedList("", emptyList())
                }

                // Auto-replace ugly hex ID or generic placeholder with the real Medium List title
                val isHexOrDefault = collection.name == "Reading List" ||
                    collection.name == "Medium List" ||
                    Regex("^[0-9a-f]{8,}$", RegexOption.IGNORE_CASE).matches(collection.name)
                val effectiveName = if (isHexOrDefault && extractedList.title.isNotBlank()) {
                    CollectionStore.renameCollection(applicationContext, collection.url, extractedList.title)
                    extractedList.title
                } else {
                    collection.name
                }

                val newUrls = extractedList.urls.filter {
                    CollectionStore.normalizeArticleUrl(it) !in sentSet
                }.take(5)

                for (articleUrl in newUrls) {
                    try {
                        val extracted = MediumExtractor.extract(webView, articleUrl)
                        val prefixedTitle = if (effectiveName.isNotBlank()) {
                            "[$effectiveName] ${extracted.title}"
                        } else {
                            extracted.title
                        }
                        val prefixedArticle = extracted.copy(title = prefixedTitle)
                        val epub = EpubBuilder.build(applicationContext, prefixedArticle)
                        try {
                            KindleSender.sendViaSmtp(epub, prefixedArticle, config)
                            CollectionStore.markUrlSent(applicationContext, articleUrl)
                            HistoryStore.record(
                                applicationContext,
                                HistoryEntry(
                                    title = prefixedArticle.title,
                                    author = prefixedArticle.author,
                                    sourceUrl = articleUrl,
                                    collectionPrefix = effectiveName,
                                    wordCount = prefixedArticle.effectiveWordCount(),
                                    readingTimeMinutes = prefixedArticle.effectiveReadingMinutes(),
                                    status = HistoryStore.STATUS_SENT_EMAIL,
                                    statusDetail = "Auto-synced to ${config.kindleEmail}",
                                    epubPath = epub.absolutePath
                                )
                            )
                            sentSet.add(CollectionStore.normalizeArticleUrl(articleUrl))
                            sentCount++
                        } catch (smtpErr: Exception) {
                            lastError = smtpErr.message
                            ArticleQueueStore.enqueue(
                                applicationContext,
                                QueuedArticle(
                                    url = articleUrl,
                                    titleHint = prefixedArticle.title,
                                    cachedEpubPath = epub.absolutePath,
                                    cachedAuthor = prefixedArticle.author,
                                    cachedWordCount = prefixedArticle.effectiveWordCount(),
                                    cachedReadingMins = prefixedArticle.effectiveReadingMinutes(),
                                    collectionPrefix = effectiveName
                                )
                            )
                            queuedCount++
                        }
                    } catch (e: Exception) {
                        lastError = e.message
                    }
                }
            }
        } finally {
            withContext(Dispatchers.Main) {
                webView.destroy()
            }
        }

        if (queuedCount > 0) {
            SyncScheduler.scheduleQueueProcessing(applicationContext)
        }

        val timestamp = SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date())
        val summary = when {
            sentCount > 0 && queuedCount > 0 ->
                "Last sync ($timestamp): Sent $sentCount article(s), queued $queuedCount for retry."
            sentCount > 0 -> "Last sync ($timestamp): Sent $sentCount new article(s)."
            queuedCount > 0 -> "Last sync ($timestamp): Queued $queuedCount article(s) for retry."
            lastError != null -> "Last sync ($timestamp): Error - $lastError"
            else -> "Last sync ($timestamp): No new articles."
        }
        CollectionStore.setLastSyncStatus(applicationContext, summary)
        return Result.success()
    }
}
