package com.medium2kindle.app

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

object SyncScheduler {

    private const val PERIODIC_WORK_NAME = "medium_collection_sync"
    private const val IMMEDIATE_WORK_NAME = "medium_collection_sync_now"
    const val QUEUE_WORK_NAME = "article_queue_worker"
    const val BOOK_WORK_NAME = "book_conversion_worker"

    fun reschedule(context: Context) {
        val collections = CollectionStore.getCollections(context)
        val wm = WorkManager.getInstance(context)
        if (collections.isEmpty()) {
            wm.cancelUniqueWork(PERIODIC_WORK_NAME)
            return
        }

        val hours = CollectionStore.getIntervalHours(context).coerceAtLeast(1L)
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = PeriodicWorkRequestBuilder<CollectionSyncWorker>(hours, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()

        wm.enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    fun triggerNow(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<CollectionSyncWorker>()
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            IMMEDIATE_WORK_NAME,
            ExistingWorkPolicy.REPLACE,
            request
        )
    }

    fun scheduleQueueProcessing(context: Context) {
        if (ArticleQueueStore.getQueue(context).isEmpty()) return
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = OneTimeWorkRequestBuilder<ArticleQueueWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            QUEUE_WORK_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
    }

    fun enqueueBookConversion(
        context: Context,
        filePath: String,
        displayName: String,
        ext: String,
        pdfMode: String,
        existingTaskId: String = ""
    ): String {
        val taskId = existingTaskId.ifBlank {
            val ocr = OcrSettings.load(context)
            val kind = if (ext.equals("pdf", ignoreCase = true)) {
                TaskTrackerStore.KIND_PDF
            } else {
                TaskTrackerStore.KIND_BOOK
            }
            val subtitle = buildBookTaskSubtitle(ext, pdfMode, ocr)
            TaskTrackerStore.createTask(
                context,
                ConversionTask(
                    kind = kind,
                    title = displayName.ifBlank { "Imported Book" },
                    subtitle = subtitle,
                    sourceLabel = displayName,
                    status = TaskTrackerStore.STATUS_PENDING,
                    stage = "Queued for conversion...",
                    progress = 0,
                    retryFilePath = filePath,
                    retryFileExt = ext,
                    retryPdfMode = pdfMode
                )
            ).id
        }

        val data = androidx.work.workDataOf(
            BookConversionWorker.KEY_FILE_PATH to filePath,
            BookConversionWorker.KEY_DISPLAY_NAME to displayName,
            BookConversionWorker.KEY_FILE_EXT to ext,
            BookConversionWorker.KEY_PDF_MODE to pdfMode,
            BookConversionWorker.KEY_TASK_ID to taskId
        )
        val request = OneTimeWorkRequestBuilder<BookConversionWorker>()
            .addTag(BOOK_WORK_NAME)
            .setInputData(data)
            .build()
        val workId = request.id.toString()
        TaskTrackerStore.attachWorkId(context, taskId, workId)
        WorkManager.getInstance(context).enqueue(request)
        return workId
    }

    private fun buildBookTaskSubtitle(ext: String, pdfMode: String, ocr: OcrSettings): String {
        if (!ext.equals("pdf", ignoreCase = true)) {
            return "${ext.uppercase()} • Local Book"
        }
        return when (pdfMode) {
            PdfBookProcessor.MODE_OFFLINE_OCR -> "PDF • Offline OCR (${ocr.langDisplayName()})"
            PdfBookProcessor.MODE_VISION_OCR -> "PDF • Gemini Vision OCR"
            PdfBookProcessor.MODE_TEXT_ONLY -> "PDF • Text Extract"
            BookConversionWorker.MODE_RAW_PDF -> "Raw PDF • Direct Email"
            BookConversionWorker.MODE_RAW_PDF_CONVERT -> "Raw PDF • Kindle Convert"
            else -> "PDF • Auto (Text / OCR)"
        }
    }
}
