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
        pdfMode: String
    ) {
        val data = androidx.work.workDataOf(
            BookConversionWorker.KEY_FILE_PATH to filePath,
            BookConversionWorker.KEY_DISPLAY_NAME to displayName,
            BookConversionWorker.KEY_FILE_EXT to ext,
            BookConversionWorker.KEY_PDF_MODE to pdfMode
        )
        val request = OneTimeWorkRequestBuilder<BookConversionWorker>()
            .setInputData(data)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            BOOK_WORK_NAME,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            request
        )
    }
}
