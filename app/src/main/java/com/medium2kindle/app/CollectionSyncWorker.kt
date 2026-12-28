package com.medium2kindle.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.webkit.WebView
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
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

    companion object {
        private const val CHANNEL_ID = "collection_sync_channel"
        private const val NOTIFICATION_ID = 4103
        private const val MAX_DIRECT_SEND_PER_LIST = 15
    }

    override suspend fun doWork(): Result {
        val collections = CollectionStore.getCollections(applicationContext)
        if (collections.isEmpty()) {
            CollectionStore.setLastSyncStatus(applicationContext, "No watched collections configured.")
            return Result.success()
        }

        val prefs = applicationContext.getSharedPreferences("m2k_prefs", Context.MODE_PRIVATE)
        val config = SmtpConfig(
            kindleEmail = prefs.getString("kindleEmail", "").orEmpty().trim(),
            senderEmail = prefs.getString("senderEmail", "").orEmpty().trim(),
            appPassword = prefs.getString("appPassword", "").orEmpty().trim()
        )
        val autoEmail = config.isConfigured() && prefs.getBoolean("autoEmailEnabled", true)

        ensureChannel()
        setForegroundSafely("Checking ${collections.size} watched collection(s)...")

        val sentSet = CollectionStore.getSentUrls(applicationContext).toMutableSet()
        var discoveredTotal = 0
        var sentCount = 0
        var queuedCount = 0
        var lastError: String? = null
        var lastWarning: String? = null

        val syncTask = TaskTrackerStore.createTask(
            applicationContext,
            ConversionTask(
                kind = TaskTrackerStore.KIND_COLLECTION,
                title = "Syncing Watched Collections",
                subtitle = "${collections.size} collection(s)",
                status = TaskTrackerStore.STATUS_RUNNING,
                stage = "Checking ${collections.size} watched list(s)...",
                progress = 5,
                workId = id.toString()
            )
        )

        val webView = withContext(Dispatchers.Main) { WebView(applicationContext) }
        try {
            collections.forEachIndexed { colIdx, collection ->
                if (isStopped) return@forEachIndexed
                val basePct = 5 + ((colIdx.toFloat() / collections.size.coerceAtLeast(1)) * 85f).toInt()
                val label = collection.name.ifBlank { "Medium List" }
                val checkMsg = "Checking \"$label\"..."
                TaskTrackerStore.updateProgress(
                    applicationContext,
                    syncTask.id,
                    stage = checkMsg,
                    progress = basePct.coerceIn(5, 90),
                    currentStep = colIdx + 1,
                    totalSteps = collections.size
                )
                setForegroundSafely(checkMsg)

                val extractedList = try {
                    MediumExtractor.extractListArticleUrls(webView, collection.url)
                } catch (e: Exception) {
                    val err = e.message ?: "Failed to load Medium collection."
                    lastError = err
                    CollectionStore.updateCollectionSyncResult(
                        context = applicationContext,
                        url = collection.url,
                        discoveredItems = null,
                        lastStatus = "Sync error: $err"
                    )
                    return@forEachIndexed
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

                if (extractedList.items.isEmpty()) {
                    val diagMsg = buildEmptyListMessage(extractedList)
                    lastWarning = diagMsg
                    CollectionStore.updateCollectionSyncResult(
                        context = applicationContext,
                        url = collection.url,
                        discoveredItems = null,
                        lastStatus = diagMsg
                    )
                    return@forEachIndexed
                }

                discoveredTotal += extractedList.items.size
                CollectionStore.updateCollectionSyncResult(
                    context = applicationContext,
                    url = collection.url,
                    discoveredItems = extractedList.items,
                    lastStatus = "Found ${extractedList.items.size} article(s) — checking status..."
                )

                val unsentItems = extractedList.items.filter { item ->
                    !CollectionStore.isArticleSent(applicationContext, item.url, sentSet)
                }

                if (!autoEmail) {
                    val alreadySent = extractedList.items.size - unsentItems.size
                    CollectionStore.updateCollectionSyncResult(
                        context = applicationContext,
                        url = collection.url,
                        discoveredItems = null,
                        lastStatus = "${extractedList.items.size} article(s) found ($alreadySent sent) • Enable Auto-Email to auto-send."
                    )
                    return@forEachIndexed
                }

                val directBatch = unsentItems.take(MAX_DIRECT_SEND_PER_LIST)
                val overflowBatch = unsentItems.drop(MAX_DIRECT_SEND_PER_LIST)
                var colSent = 0
                var colQueued = 0
                var colErrors = 0

                directBatch.forEachIndexed { idx, item ->
                    if (isStopped) return@forEachIndexed
                    val articleUrl = item.url
                    val span = (85f / collections.size.coerceAtLeast(1))
                    val subPct = basePct + (((idx + 1).toFloat() / directBatch.size.coerceAtLeast(1)) * span).toInt()
                    val stepMsg = "Converting [$effectiveName] (${idx + 1}/${directBatch.size})..."
                    TaskTrackerStore.updateProgress(
                        applicationContext,
                        syncTask.id,
                        stage = stepMsg,
                        progress = subPct.coerceIn(10, 95)
                    )
                    setForegroundSafely(stepMsg)

                    try {
                        val extracted = MediumExtractor.extract(webView, articleUrl)
                        val prefixedTitle = if (effectiveName.isNotBlank()) {
                            "[$effectiveName] ${extracted.title}"
                        } else {
                            extracted.title
                        }
                        val prefixedArticle = extracted.copy(title = prefixedTitle)
                        CollectionStore.updateCollectionArticleState(
                            context = applicationContext,
                            collectionUrl = collection.url,
                            articleUrl = articleUrl,
                            title = extracted.title,
                            author = extracted.author,
                            lastError = ""
                        )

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
                            colSent++
                        } catch (smtpErr: Exception) {
                            val errMsg = smtpErr.message ?: "SMTP send failed"
                            lastError = errMsg
                            CollectionStore.updateCollectionArticleState(
                                context = applicationContext,
                                collectionUrl = collection.url,
                                articleUrl = articleUrl,
                                lastError = "Queued retry: $errMsg"
                            )
                            val (_, queued) = ArticleQueueStore.enqueueAndGet(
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
                            TaskTrackerStore.ensureTaskForQueueItem(applicationContext, queued)
                            queuedCount++
                            colQueued++
                        }
                    } catch (e: Exception) {
                        val errMsg = e.message ?: "Extraction failed"
                        lastError = errMsg
                        colErrors++
                        CollectionStore.updateCollectionArticleState(
                            context = applicationContext,
                            collectionUrl = collection.url,
                            articleUrl = articleUrl,
                            lastError = errMsg
                        )
                    }
                }

                // Queue any overflow unsent items so nothing is silently skipped
                overflowBatch.forEach { item ->
                    val displayTitle = item.title.ifBlank { CollectionStore.deriveArticleTitleFromUrl(item.url) }
                    val prefixedHint = if (effectiveName.isNotBlank()) "[$effectiveName] $displayTitle" else displayTitle
                    val (_, queued) = ArticleQueueStore.enqueueAndGet(
                        applicationContext,
                        QueuedArticle(
                            url = item.url,
                            titleHint = prefixedHint,
                            cachedAuthor = item.author,
                            collectionPrefix = effectiveName
                        )
                    )
                    TaskTrackerStore.ensureTaskForQueueItem(applicationContext, queued)
                    queuedCount++
                    colQueued++
                }

                val totalSentInList = extractedList.items.count {
                    CollectionStore.isArticleSent(applicationContext, it.url, sentSet)
                }
                val statusParts = mutableListOf("${extractedList.items.size} article(s) in list • $totalSentInList sent")
                if (colQueued > 0) statusParts.add("$colQueued queued")
                if (colErrors > 0) statusParts.add("$colErrors failed")
                CollectionStore.updateCollectionSyncResult(
                    context = applicationContext,
                    url = collection.url,
                    discoveredItems = null,
                    lastStatus = statusParts.joinToString(" • ")
                )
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
            !autoEmail && discoveredTotal > 0 ->
                "Last sync ($timestamp): Found $discoveredTotal article(s) — Enable Auto-Email in Account Settings to auto-send."
            !autoEmail && lastWarning != null ->
                "Last sync ($timestamp): $lastWarning"
            !autoEmail && lastError != null ->
                "Last sync ($timestamp): Error - $lastError"
            sentCount > 0 && queuedCount > 0 ->
                "Last sync ($timestamp): Sent $sentCount article(s), queued $queuedCount for retry."
            sentCount > 0 ->
                "Last sync ($timestamp): Sent $sentCount new article(s) ($discoveredTotal in list)."
            queuedCount > 0 ->
                "Last sync ($timestamp): Queued $queuedCount article(s) for retry."
            lastError != null ->
                "Last sync ($timestamp): Error - $lastError"
            lastWarning != null ->
                "Last sync ($timestamp): $lastWarning"
            discoveredTotal > 0 ->
                "Last sync ($timestamp): Up to date ($discoveredTotal article(s) in list)."
            else ->
                "Last sync ($timestamp): No new articles."
        }
        CollectionStore.setLastSyncStatus(applicationContext, summary)

        when {
            sentCount == 0 && queuedCount == 0 && lastError != null ->
                TaskTrackerStore.markFailed(applicationContext, syncTask.id, lastError!!, summary)
            sentCount == 0 && queuedCount == 0 && lastWarning != null ->
                TaskTrackerStore.markFailed(applicationContext, syncTask.id, lastWarning!!, summary)
            else ->
                TaskTrackerStore.markCompleted(applicationContext, syncTask.id, summary)
        }
        return Result.success()
    }

    private fun buildEmptyListMessage(extracted: ExtractedList): String {
        return when {
            extracted.httpStatus == 404 ||
                extracted.diagnosis == "PRIVATE_OR_NOT_FOUND" ||
                extracted.diagnosis == "PRIVATE_LIST" ->
                "Medium returned 404 (list is Private or missing). Make the list Public on Medium, or sign in via Account Settings."
            extracted.diagnosis == "SIGNIN_REQUIRED" ->
                "Medium asked to sign in to view this list. Sign in via Account Settings or make the list Public."
            extracted.diagnosis == "CHALLENGE_BLOCKED" ->
                "Medium blocked the background check with a verification challenge. Try again shortly."
            extracted.diagnosis == "EMPTY_LIST" ->
                "Medium reports 0 stories in this list."
            else ->
                "Found 0 articles in this list. Confirm it is Public on Medium (or sign in via Account Settings) and retry."
        }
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
            .setContentTitle("Medium2Kindle Collection Sync")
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
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "Collection Sync",
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
        }
    }
}
