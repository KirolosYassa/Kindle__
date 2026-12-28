package com.medium2kindle.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class QueuedArticle(
    val id: String = UUID.randomUUID().toString(),
    val url: String,
    val titleHint: String = "",
    val cachedEpubPath: String = "",
    val cachedAuthor: String = "",
    val cachedWordCount: Int = 0,
    val cachedReadingMins: Int = 1,
    val collectionPrefix: String = "",
    val addedAtMillis: Long = System.currentTimeMillis(),
    val status: String = ArticleQueueStore.STATUS_PENDING,
    val lastError: String = "",
    val retryCount: Int = 0
) {
    fun displayTitle(): String = titleHint.ifBlank { url }
}

object ArticleQueueStore {

    const val STATUS_PENDING = "PENDING"
    const val STATUS_PROCESSING = "PROCESSING"
    const val STATUS_FAILED = "FAILED"
    const val MAX_AUTO_RETRIES = 3

    private const val PREFS = "m2k_prefs"
    private const val KEY_QUEUE = "article_queue"

    @Synchronized
    fun getQueue(context: Context): List<QueuedArticle> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_QUEUE, "[]") ?: "[]"
        val arr = JSONArray(raw)
        val out = mutableListOf<QueuedArticle>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url").trim()
            if (url.isBlank()) continue
            out.add(
                QueuedArticle(
                    id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                    url = url,
                    titleHint = o.optString("titleHint"),
                    cachedEpubPath = o.optString("cachedEpubPath"),
                    cachedAuthor = o.optString("cachedAuthor"),
                    cachedWordCount = o.optInt("cachedWordCount", 0),
                    cachedReadingMins = o.optInt("cachedReadingMins", 1),
                    collectionPrefix = o.optString("collectionPrefix"),
                    addedAtMillis = o.optLong("addedAtMillis", System.currentTimeMillis()),
                    status = o.optString("status", STATUS_PENDING),
                    lastError = o.optString("lastError"),
                    retryCount = o.optInt("retryCount", 0)
                )
            )
        }
        return out
    }

    @Synchronized
    fun enqueue(context: Context, item: QueuedArticle): Boolean =
        enqueueAndGet(context, item).first

    @Synchronized
    fun enqueueAndGet(context: Context, item: QueuedArticle): Pair<Boolean, QueuedArticle> {
        val cleanUrl = CollectionStore.normalizeArticleUrl(item.url)
        val list = getQueue(context).toMutableList()
        val existingIdx = list.indexOfFirst {
            CollectionStore.normalizeArticleUrl(it.url) == cleanUrl
        }
        if (existingIdx != -1) {
            val existing = list[existingIdx]
            if (existing.status == STATUS_FAILED || item.cachedEpubPath.isNotBlank()) {
                val updated = existing.copy(
                    titleHint = item.titleHint.ifBlank { existing.titleHint },
                    cachedEpubPath = item.cachedEpubPath.ifBlank { existing.cachedEpubPath },
                    cachedAuthor = item.cachedAuthor.ifBlank { existing.cachedAuthor },
                    cachedWordCount = if (item.cachedWordCount > 0) item.cachedWordCount else existing.cachedWordCount,
                    cachedReadingMins = if (item.cachedWordCount > 0) item.cachedReadingMins else existing.cachedReadingMins,
                    collectionPrefix = item.collectionPrefix.ifBlank { existing.collectionPrefix },
                    status = STATUS_PENDING,
                    lastError = "",
                    retryCount = 0
                )
                list[existingIdx] = updated
                saveQueue(context, list)
                return true to updated
            }
            return false to existing
        }
        val inserted = item.copy(url = item.url.trim(), status = STATUS_PENDING)
        list.add(inserted)
        saveQueue(context, list)
        return true to inserted
    }

    @Synchronized
    fun markProcessing(context: Context, id: String) {
        val list = getQueue(context).map {
            if (it.id == id) it.copy(status = STATUS_PROCESSING, lastError = "") else it
        }
        saveQueue(context, list)
    }

    @Synchronized
    fun markFailed(context: Context, id: String, error: String): Int {
        var newRetries = 0
        val list = getQueue(context).map {
            if (it.id == id) {
                newRetries = it.retryCount + 1
                it.copy(
                    status = STATUS_FAILED,
                    lastError = error.take(180),
                    retryCount = newRetries
                )
            } else {
                it
            }
        }
        saveQueue(context, list)
        return newRetries
    }

    @Synchronized
    fun resetToPending(context: Context, id: String) {
        val list = getQueue(context).map {
            if (it.id == id) it.copy(status = STATUS_PENDING, lastError = "", retryCount = 0) else it
        }
        saveQueue(context, list)
    }

    @Synchronized
    fun resetAllFailedToPending(context: Context) {
        val list = getQueue(context).map {
            if (it.status == STATUS_FAILED || it.status == STATUS_PROCESSING) {
                it.copy(status = STATUS_PENDING, lastError = "", retryCount = 0)
            } else {
                it
            }
        }
        saveQueue(context, list)
    }

    @Synchronized
    fun remove(context: Context, id: String) {
        val list = getQueue(context).filterNot { it.id == id }
        saveQueue(context, list)
    }

    @Synchronized
    fun clear(context: Context) {
        saveQueue(context, emptyList())
    }

    private fun saveQueue(context: Context, list: List<QueuedArticle>) {
        val arr = JSONArray()
        list.forEach { q ->
            arr.put(JSONObject().apply {
                put("id", q.id)
                put("url", q.url)
                put("titleHint", q.titleHint)
                put("cachedEpubPath", q.cachedEpubPath)
                put("cachedAuthor", q.cachedAuthor)
                put("cachedWordCount", q.cachedWordCount)
                put("cachedReadingMins", q.cachedReadingMins)
                put("collectionPrefix", q.collectionPrefix)
                put("addedAtMillis", q.addedAtMillis)
                put("status", q.status)
                put("lastError", q.lastError)
                put("retryCount", q.retryCount)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_QUEUE, arr.toString())
            .apply()
    }
}
