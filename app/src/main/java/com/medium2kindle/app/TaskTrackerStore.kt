package com.medium2kindle.app

import android.content.Context
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class ConversionTask(
    val id: String = UUID.randomUUID().toString(),
    val kind: String,
    val title: String,
    val subtitle: String = "",
    val sourceLabel: String = "",
    val status: String = TaskTrackerStore.STATUS_PENDING,
    val stage: String = "Pending...",
    val progress: Int = 0,
    val currentStep: Int = 0,
    val totalSteps: Int = 0,
    val createdAtMillis: Long = System.currentTimeMillis(),
    val updatedAtMillis: Long = System.currentTimeMillis(),
    val completedAtMillis: Long = 0L,
    val errorMessage: String = "",
    val outputEpubPath: String = "",
    val workId: String = "",
    val queueItemId: String = "",
    val retryFilePath: String = "",
    val retryFileExt: String = "",
    val retryPdfMode: String = ""
) {
    fun isActive(): Boolean =
        status == TaskTrackerStore.STATUS_PENDING || status == TaskTrackerStore.STATUS_RUNNING

    fun isFinished(): Boolean = !isActive()

    fun kindLabel(): String = when (kind) {
        TaskTrackerStore.KIND_PDF -> "PDF"
        TaskTrackerStore.KIND_BOOK -> retryFileExt.uppercase().ifBlank { "BOOK" }
        TaskTrackerStore.KIND_ARTICLE -> "ARTICLE"
        TaskTrackerStore.KIND_COLLECTION -> "SYNC"
        else -> "TASK"
    }

    fun statusLabel(): String = when (status) {
        TaskTrackerStore.STATUS_PENDING -> "Pending"
        TaskTrackerStore.STATUS_RUNNING -> if (progress in 1..99) "$progress%" else "Working"
        TaskTrackerStore.STATUS_COMPLETED -> "Done"
        TaskTrackerStore.STATUS_FAILED -> "Failed"
        TaskTrackerStore.STATUS_CANCELLED -> "Cancelled"
        else -> status
    }

    fun progressSummary(): String = when (status) {
        TaskTrackerStore.STATUS_RUNNING -> {
            if (totalSteps > 0 && currentStep > 0) {
                "$progress% ($currentStep/$totalSteps)"
            } else {
                "$progress%"
            }
        }
        TaskTrackerStore.STATUS_PENDING -> {
            if (progress > 0) "$progress% • Pending" else "Pending"
        }
        TaskTrackerStore.STATUS_COMPLETED -> "100% • Completed"
        TaskTrackerStore.STATUS_FAILED -> {
            if (progress > 0) "Stopped at $progress%" else "Failed"
        }
        TaskTrackerStore.STATUS_CANCELLED -> "Cancelled"
        else -> ""
    }

    fun formattedUpdatedTime(): String {
        val ts = if (completedAtMillis > 0L) completedAtMillis else updatedAtMillis
        return SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(ts))
    }

    fun hasOutputEpub(): Boolean =
        outputEpubPath.isNotBlank() && File(outputEpubPath).exists()

    fun canRetry(): Boolean {
        if (status != TaskTrackerStore.STATUS_FAILED && status != TaskTrackerStore.STATUS_CANCELLED) {
            return false
        }
        return when (kind) {
            TaskTrackerStore.KIND_PDF, TaskTrackerStore.KIND_BOOK ->
                (retryFilePath.isNotBlank() && File(retryFilePath).exists()) || hasOutputEpub()
            TaskTrackerStore.KIND_ARTICLE ->
                sourceLabel.startsWith("http") || hasOutputEpub()
            TaskTrackerStore.KIND_COLLECTION -> true
            else -> false
        }
    }
}

object TaskTrackerStore {

    const val KIND_PDF = "PDF"
    const val KIND_BOOK = "BOOK"
    const val KIND_ARTICLE = "ARTICLE"
    const val KIND_COLLECTION = "COLLECTION"

    const val STATUS_PENDING = "PENDING"
    const val STATUS_RUNNING = "RUNNING"
    const val STATUS_COMPLETED = "COMPLETED"
    const val STATUS_FAILED = "FAILED"
    const val STATUS_CANCELLED = "CANCELLED"

    private const val PREFS = "m2k_prefs"
    private const val KEY_TASKS = "conversion_tasks"
    private const val MAX_TASKS = 80

    private val _tasksFlow = MutableStateFlow<List<ConversionTask>>(emptyList())
    @Volatile
    private var loadedFromPrefs = false

    private val activeDirectTaskIds = ConcurrentHashMap.newKeySet<String>()
    private val cancelHandlers = ConcurrentHashMap<String, () -> Unit>()

    fun observeTasks(context: Context): StateFlow<List<ConversionTask>> {
        ensureLoaded(context.applicationContext)
        return _tasksFlow.asStateFlow()
    }

    @Synchronized
    fun getTasks(context: Context): List<ConversionTask> {
        ensureLoaded(context.applicationContext)
        return _tasksFlow.value
    }

    @Synchronized
    fun getTask(context: Context, id: String): ConversionTask? {
        ensureLoaded(context.applicationContext)
        return _tasksFlow.value.firstOrNull { it.id == id }
    }

    @Synchronized
    fun refresh(context: Context) {
        val loaded = sortTasks(readFromPrefs(context.applicationContext))
        loadedFromPrefs = true
        _tasksFlow.value = loaded
    }

    fun registerDirectExecution(taskId: String, onCancel: () -> Unit) {
        activeDirectTaskIds.add(taskId)
        cancelHandlers[taskId] = onCancel
    }

    fun unregisterDirectExecution(taskId: String) {
        activeDirectTaskIds.remove(taskId)
        cancelHandlers.remove(taskId)
    }

    @Synchronized
    fun createTask(context: Context, task: ConversionTask): ConversionTask {
        val appCtx = context.applicationContext
        val list = getTasks(appCtx).toMutableList()
        val now = System.currentTimeMillis()
        val created = task.copy(
            createdAtMillis = if (task.createdAtMillis > 0L) task.createdAtMillis else now,
            updatedAtMillis = now
        )
        list.removeAll { it.id == created.id }
        list.add(0, created)
        saveAndEmit(appCtx, list)
        return created
    }

    @Synchronized
    fun attachWorkId(context: Context, id: String, workId: String) {
        updateTaskLocked(context.applicationContext, id) { t ->
            t.copy(workId = workId, updatedAtMillis = System.currentTimeMillis())
        }
    }

    @Synchronized
    fun markRunning(
        context: Context,
        id: String,
        stage: String,
        progress: Int = 0,
        currentStep: Int = 0,
        totalSteps: Int = 0
    ) {
        updateTaskLocked(context.applicationContext, id) { t ->
            t.copy(
                status = STATUS_RUNNING,
                stage = stage,
                progress = progress.coerceIn(0, 99),
                currentStep = currentStep.coerceAtLeast(0),
                totalSteps = totalSteps.coerceAtLeast(0),
                errorMessage = "",
                completedAtMillis = 0L,
                updatedAtMillis = System.currentTimeMillis()
            )
        }
    }

    @Synchronized
    fun updateProgress(
        context: Context,
        id: String,
        stage: String,
        progress: Int = -1,
        currentStep: Int = -1,
        totalSteps: Int = -1,
        title: String? = null,
        subtitle: String? = null,
        outputEpubPath: String? = null
    ) {
        updateTaskLocked(context.applicationContext, id) { t ->
            if (t.status == STATUS_CANCELLED) return@updateTaskLocked t
            t.copy(
                status = STATUS_RUNNING,
                title = title?.takeIf { it.isNotBlank() } ?: t.title,
                subtitle = subtitle?.takeIf { it.isNotBlank() } ?: t.subtitle,
                stage = stage,
                progress = if (progress >= 0) progress.coerceIn(0, 99) else t.progress,
                currentStep = if (currentStep >= 0) currentStep else t.currentStep,
                totalSteps = if (totalSteps >= 0) totalSteps else t.totalSteps,
                outputEpubPath = outputEpubPath?.takeIf { it.isNotBlank() } ?: t.outputEpubPath,
                updatedAtMillis = System.currentTimeMillis()
            )
        }
    }

    @Synchronized
    fun linkQueueItem(
        context: Context,
        id: String,
        queueItemId: String,
        stage: String,
        progress: Int = -1,
        outputEpubPath: String? = null
    ) {
        updateTaskLocked(context.applicationContext, id) { t ->
            t.copy(
                status = STATUS_PENDING,
                queueItemId = queueItemId,
                stage = stage,
                progress = if (progress >= 0) progress.coerceIn(0, 99) else t.progress,
                outputEpubPath = outputEpubPath?.takeIf { it.isNotBlank() } ?: t.outputEpubPath,
                errorMessage = "",
                updatedAtMillis = System.currentTimeMillis()
            )
        }
    }

    @Synchronized
    fun ensureTaskForQueueItem(context: Context, item: QueuedArticle): ConversionTask {
        val appCtx = context.applicationContext
        val list = getTasks(appCtx).toMutableList()
        val existingIdx = list.indexOfFirst {
            it.queueItemId == item.id && (it.isActive() || it.status == STATUS_FAILED)
        }
        val defaultStage = when (item.status) {
            ArticleQueueStore.STATUS_PROCESSING -> "Processing..."
            ArticleQueueStore.STATUS_FAILED ->
                "Retry ${item.retryCount}/${ArticleQueueStore.MAX_AUTO_RETRIES}: ${item.lastError.ifBlank { "Error" }}"
            else -> if (item.cachedEpubPath.isNotBlank()) "EPUB ready — waiting to send" else "Pending in queue..."
        }
        val mappedStatus = when (item.status) {
            ArticleQueueStore.STATUS_PROCESSING -> STATUS_RUNNING
            ArticleQueueStore.STATUS_FAILED ->
                if (item.retryCount >= ArticleQueueStore.MAX_AUTO_RETRIES) STATUS_FAILED else STATUS_PENDING
            else -> STATUS_PENDING
        }

        if (existingIdx != -1) {
            val existing = list[existingIdx]
            val updated = existing.copy(
                title = item.displayTitle(),
                subtitle = buildQueueSubtitle(item, existing.subtitle),
                status = if (existing.status == STATUS_CANCELLED) STATUS_CANCELLED else mappedStatus,
                stage = if (existing.status == STATUS_RUNNING && mappedStatus == STATUS_RUNNING) existing.stage else defaultStage,
                outputEpubPath = item.cachedEpubPath.ifBlank { existing.outputEpubPath },
                errorMessage = if (mappedStatus == STATUS_FAILED) item.lastError else existing.errorMessage,
                updatedAtMillis = System.currentTimeMillis()
            )
            list[existingIdx] = updated
            saveAndEmit(appCtx, list)
            return updated
        }

        val created = ConversionTask(
            kind = KIND_ARTICLE,
            title = item.displayTitle(),
            subtitle = buildQueueSubtitle(item, ""),
            sourceLabel = item.url,
            status = mappedStatus,
            stage = defaultStage,
            progress = if (item.cachedEpubPath.isNotBlank()) 75 else 0,
            outputEpubPath = item.cachedEpubPath,
            queueItemId = item.id,
            errorMessage = if (mappedStatus == STATUS_FAILED) item.lastError else ""
        )
        list.add(0, created)
        saveAndEmit(appCtx, list)
        return created
    }

    @Synchronized
    fun markPendingRetry(
        context: Context,
        id: String,
        stage: String,
        errorMessage: String = ""
    ) {
        updateTaskLocked(context.applicationContext, id) { t ->
            t.copy(
                status = STATUS_PENDING,
                stage = stage,
                errorMessage = errorMessage.take(200),
                updatedAtMillis = System.currentTimeMillis()
            )
        }
    }

    @Synchronized
    fun markCompleted(
        context: Context,
        id: String,
        stage: String,
        outputEpubPath: String = "",
        title: String? = null,
        subtitle: String? = null
    ) {
        val appCtx = context.applicationContext
        val now = System.currentTimeMillis()
        updateTaskLocked(appCtx, id) { t ->
            // Clean up any saved retry source file once conversion completes
            deleteRetryFileIfSafe(appCtx, t.retryFilePath)
            t.copy(
                title = title?.takeIf { it.isNotBlank() } ?: t.title,
                subtitle = subtitle?.takeIf { it.isNotBlank() } ?: t.subtitle,
                status = STATUS_COMPLETED,
                stage = stage,
                progress = 100,
                currentStep = if (t.totalSteps > 0) t.totalSteps else t.currentStep,
                outputEpubPath = outputEpubPath.ifBlank { t.outputEpubPath },
                errorMessage = "",
                retryFilePath = "",
                completedAtMillis = now,
                updatedAtMillis = now
            )
        }
    }

    @Synchronized
    fun markFailed(
        context: Context,
        id: String,
        error: String,
        stage: String = "Failed"
    ) {
        val now = System.currentTimeMillis()
        updateTaskLocked(context.applicationContext, id) { t ->
            if (t.status == STATUS_CANCELLED) return@updateTaskLocked t
            t.copy(
                status = STATUS_FAILED,
                stage = stage,
                errorMessage = error.take(240),
                completedAtMillis = now,
                updatedAtMillis = now
            )
        }
    }

    @Synchronized
    fun markCancelled(
        context: Context,
        id: String,
        stage: String = "Cancelled"
    ) {
        val appCtx = context.applicationContext
        val now = System.currentTimeMillis()
        updateTaskLocked(appCtx, id) { t ->
            deleteRetryFileIfSafe(appCtx, t.retryFilePath)
            t.copy(
                status = STATUS_CANCELLED,
                stage = stage,
                retryFilePath = "",
                completedAtMillis = now,
                updatedAtMillis = now
            )
        }
    }

    fun cancelTask(context: Context, id: String) {
        val appCtx = context.applicationContext
        val task = getTask(appCtx, id) ?: return

        if (task.workId.isNotBlank()) {
            try {
                WorkManager.getInstance(appCtx).cancelWorkById(UUID.fromString(task.workId))
            } catch (_: Exception) {
            }
        }
        cancelHandlers.remove(id)?.invoke()
        if (task.queueItemId.isNotBlank()) {
            ArticleQueueStore.remove(appCtx, task.queueItemId)
        }
        markCancelled(appCtx, id, "Cancelled by user")
    }

    fun retryTask(context: Context, id: String): Boolean {
        val appCtx = context.applicationContext
        val task = getTask(appCtx, id) ?: return false
        if (!task.canRetry()) return false

        return when (task.kind) {
            KIND_PDF, KIND_BOOK -> {
                if (task.retryFilePath.isNotBlank() && File(task.retryFilePath).exists()) {
                    resetBookTaskForRetry(appCtx, task)
                    val workId = SyncScheduler.enqueueBookConversion(
                        context = appCtx,
                        filePath = task.retryFilePath,
                        displayName = task.title,
                        ext = task.retryFileExt,
                        pdfMode = task.retryPdfMode,
                        existingTaskId = task.id
                    )
                    attachWorkId(appCtx, task.id, workId)
                    true
                } else if (task.hasOutputEpub()) {
                    retryViaArticleQueue(appCtx, task)
                } else {
                    false
                }
            }
            KIND_ARTICLE -> retryViaArticleQueue(appCtx, task)
            KIND_COLLECTION -> {
                removeTask(appCtx, task.id)
                SyncScheduler.triggerNow(appCtx)
                true
            }
            else -> false
        }
    }

    private fun retryViaArticleQueue(context: Context, task: ConversionTask): Boolean {
        val existingQueue = if (task.queueItemId.isNotBlank()) {
            ArticleQueueStore.getQueue(context).firstOrNull { it.id == task.queueItemId }
        } else null

        val queuedItem = if (existingQueue != null) {
            ArticleQueueStore.resetToPending(context, existingQueue.id)
            existingQueue
        } else {
            val cachedPath = task.outputEpubPath.takeIf { it.isNotBlank() && File(it).exists() }.orEmpty()
            val url = task.sourceLabel.ifBlank { "cached://${task.id}" }
            val (_, item) = ArticleQueueStore.enqueueAndGet(
                context,
                QueuedArticle(
                    url = url,
                    titleHint = task.title,
                    cachedEpubPath = cachedPath
                )
            )
            item
        }

        val initialProgress = if (queuedItem.cachedEpubPath.isNotBlank()) 75 else 0
        val initialStage = if (queuedItem.cachedEpubPath.isNotBlank()) {
            "EPUB ready — queued to send"
        } else {
            "Queued for retry..."
        }

        updateTaskLocked(context, task.id) { t ->
            t.copy(
                status = STATUS_PENDING,
                queueItemId = queuedItem.id,
                stage = initialStage,
                progress = initialProgress,
                currentStep = 0,
                totalSteps = 4,
                errorMessage = "",
                completedAtMillis = 0L,
                updatedAtMillis = System.currentTimeMillis()
            )
        }
        SyncScheduler.scheduleQueueProcessing(context)
        return true
    }

    @Synchronized
    private fun resetBookTaskForRetry(context: Context, task: ConversionTask) {
        updateTaskLocked(context, task.id) { t ->
            t.copy(
                status = STATUS_PENDING,
                stage = "Queued for retry...",
                progress = 0,
                currentStep = 0,
                totalSteps = 0,
                errorMessage = "",
                completedAtMillis = 0L,
                updatedAtMillis = System.currentTimeMillis()
            )
        }
    }

    @Synchronized
    fun removeTask(context: Context, id: String) {
        val appCtx = context.applicationContext
        val list = getTasks(appCtx).toMutableList()
        val removed = list.firstOrNull { it.id == id } ?: return
        list.removeAll { it.id == id }
        saveAndEmit(appCtx, list)

        if (removed.queueItemId.isNotBlank()) {
            ArticleQueueStore.remove(appCtx, removed.queueItemId)
        }
        deleteRetryFileIfSafe(appCtx, removed.retryFilePath)
    }

    @Synchronized
    fun removeTasksByQueueIds(context: Context, queueIds: Set<String>) {
        if (queueIds.isEmpty()) return
        val appCtx = context.applicationContext
        val list = getTasks(appCtx).filterNot {
            it.queueItemId in queueIds && (it.isActive() || it.status == STATUS_FAILED)
        }
        saveAndEmit(appCtx, list)
    }

    @Synchronized
    fun clearFinished(context: Context) {
        val appCtx = context.applicationContext
        val current = getTasks(appCtx)
        val kept = current.filter { it.isActive() }
        val dropped = current.filter { it.isFinished() }
        saveAndEmit(appCtx, kept)
        dropped.forEach { deleteRetryFileIfSafe(appCtx, it.retryFilePath) }
    }

    suspend fun reconcileWithWorkManager(context: Context) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val wm = WorkManager.getInstance(appCtx)

        // Ensure any existing ArticleQueueStore items are represented in TaskTrackerStore
        val queueItems = ArticleQueueStore.getQueue(appCtx)
        queueItems.forEach { item ->
            ensureTaskForQueueItem(appCtx, item)
        }

        val queueWorkInfos = try {
            wm.getWorkInfosForUniqueWork(SyncScheduler.QUEUE_WORK_NAME).get()
        } catch (_: Exception) {
            emptyList()
        }
        val queueWorkerRunning = queueWorkInfos.any {
            it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED
        }

        val current = getTasks(appCtx)
        for (task in current) {
            if (!task.isActive()) continue

            if (task.workId.isNotBlank()) {
                val info = try {
                    wm.getWorkInfoById(UUID.fromString(task.workId)).get()
                } catch (_: Exception) {
                    null
                }
                when (info?.state) {
                    WorkInfo.State.CANCELLED -> markCancelled(appCtx, task.id, "Cancelled")
                    WorkInfo.State.FAILED -> {
                        val msg = info.outputData.getString(BookConversionWorker.KEY_STATUS)
                            ?: "Background task failed"
                        markFailed(appCtx, task.id, msg)
                    }
                    WorkInfo.State.SUCCEEDED -> {
                        if (task.status == STATUS_RUNNING || task.status == STATUS_PENDING) {
                            val msg = info.outputData.getString(BookConversionWorker.KEY_STATUS)
                                ?: "Completed"
                            val path = info.outputData.getString(BookConversionWorker.KEY_EPUB_PATH).orEmpty()
                            markCompleted(appCtx, task.id, msg, path)
                        }
                    }
                    WorkInfo.State.ENQUEUED -> {
                        if (task.status == STATUS_RUNNING) {
                            markPendingRetry(appCtx, task.id, "Waiting to resume...")
                        }
                    }
                    null -> {
                        if (task.status == STATUS_RUNNING) {
                            markFailed(appCtx, task.id, "Background task is no longer running.")
                        }
                    }
                    else -> Unit
                }
            } else if (task.queueItemId.isNotBlank()) {
                if (!queueWorkerRunning && task.status == STATUS_RUNNING) {
                    ArticleQueueStore.resetToPending(appCtx, task.queueItemId)
                    markPendingRetry(appCtx, task.id, "Pending in queue...")
                }
            } else if (task.status == STATUS_RUNNING && task.id !in activeDirectTaskIds) {
                markFailed(appCtx, task.id, "Interrupted before completion.")
            }
        }
    }

    @Synchronized
    private fun ensureLoaded(context: Context) {
        if (!loadedFromPrefs) {
            _tasksFlow.value = sortTasks(readFromPrefs(context))
            loadedFromPrefs = true
        }
    }

    private fun updateTaskLocked(
        context: Context,
        id: String,
        transform: (ConversionTask) -> ConversionTask
    ) {
        val list = getTasks(context).toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (idx == -1) return
        list[idx] = transform(list[idx])
        saveAndEmit(context, list)
    }

    private fun saveAndEmit(context: Context, rawList: List<ConversionTask>) {
        val sorted = sortTasks(rawList)
        val active = sorted.filter { it.isActive() }
        val finished = sorted.filter { it.isFinished() }
        val keptFinishedCount = (MAX_TASKS - active.size).coerceAtLeast(10)
        val keptFinished = finished.take(keptFinishedCount)
        val dropped = if (finished.size > keptFinishedCount) finished.drop(keptFinishedCount) else emptyList()
        val finalList = sortTasks(active + keptFinished)

        writeToPrefs(context, finalList)
        loadedFromPrefs = true
        _tasksFlow.value = finalList

        dropped.forEach { deleteRetryFileIfSafe(context, it.retryFilePath) }
    }

    private fun sortTasks(list: List<ConversionTask>): List<ConversionTask> {
        val running = list.filter { it.status == STATUS_RUNNING }
            .sortedByDescending { it.updatedAtMillis }
        val pending = list.filter { it.status == STATUS_PENDING }
            .sortedBy { it.createdAtMillis }
        val finished = list.filter { it.isFinished() }
            .sortedByDescending { if (it.completedAtMillis > 0L) it.completedAtMillis else it.updatedAtMillis }
        return running + pending + finished
    }

    private fun readFromPrefs(context: Context): List<ConversionTask> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TASKS, "[]") ?: "[]"
        val arr = try {
            JSONArray(raw)
        } catch (_: Exception) {
            return emptyList()
        }
        val out = mutableListOf<ConversionTask>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").trim()
            val title = o.optString("title").trim()
            if (id.isBlank() || title.isBlank()) continue
            out.add(
                ConversionTask(
                    id = id,
                    kind = o.optString("kind", KIND_ARTICLE),
                    title = title,
                    subtitle = o.optString("subtitle"),
                    sourceLabel = o.optString("sourceLabel"),
                    status = o.optString("status", STATUS_PENDING),
                    stage = o.optString("stage"),
                    progress = o.optInt("progress", 0),
                    currentStep = o.optInt("currentStep", 0),
                    totalSteps = o.optInt("totalSteps", 0),
                    createdAtMillis = o.optLong("createdAtMillis", System.currentTimeMillis()),
                    updatedAtMillis = o.optLong("updatedAtMillis", System.currentTimeMillis()),
                    completedAtMillis = o.optLong("completedAtMillis", 0L),
                    errorMessage = o.optString("errorMessage"),
                    outputEpubPath = o.optString("outputEpubPath"),
                    workId = o.optString("workId"),
                    queueItemId = o.optString("queueItemId"),
                    retryFilePath = o.optString("retryFilePath"),
                    retryFileExt = o.optString("retryFileExt"),
                    retryPdfMode = o.optString("retryPdfMode")
                )
            )
        }
        return out
    }

    private fun writeToPrefs(context: Context, list: List<ConversionTask>) {
        val arr = JSONArray()
        list.forEach { t ->
            arr.put(JSONObject().apply {
                put("id", t.id)
                put("kind", t.kind)
                put("title", t.title)
                put("subtitle", t.subtitle)
                put("sourceLabel", t.sourceLabel)
                put("status", t.status)
                put("stage", t.stage)
                put("progress", t.progress)
                put("currentStep", t.currentStep)
                put("totalSteps", t.totalSteps)
                put("createdAtMillis", t.createdAtMillis)
                put("updatedAtMillis", t.updatedAtMillis)
                put("completedAtMillis", t.completedAtMillis)
                put("errorMessage", t.errorMessage)
                put("outputEpubPath", t.outputEpubPath)
                put("workId", t.workId)
                put("queueItemId", t.queueItemId)
                put("retryFilePath", t.retryFilePath)
                put("retryFileExt", t.retryFileExt)
                put("retryPdfMode", t.retryPdfMode)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TASKS, arr.toString())
            .apply()
    }

    private fun buildQueueSubtitle(item: QueuedArticle, fallback: String): String {
        val parts = mutableListOf<String>()
        if (item.collectionPrefix.isNotBlank()) parts.add("[${item.collectionPrefix}]")
        if (item.cachedAuthor.isNotBlank()) parts.add(item.cachedAuthor)
        if (item.cachedWordCount > 0) {
            parts.add(ArticleTextUtils.formatReadingStats(item.cachedWordCount, item.cachedReadingMins))
        }
        if (parts.isNotEmpty()) return parts.joinToString(" • ")
        return fallback.ifBlank { "Queued Article" }
    }

    private fun deleteRetryFileIfSafe(context: Context, path: String) {
        if (path.isBlank()) return
        try {
            val importsRoot = File(context.filesDir, "imports").absolutePath
            val file = File(path)
            if (file.absolutePath.startsWith(importsRoot) && file.exists()) {
                file.delete()
            }
        } catch (_: Exception) {
        }
    }
}
