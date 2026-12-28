package com.medium2kindle.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class HistoryEntry(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val author: String,
    val sourceUrl: String,
    val collectionPrefix: String = "",
    val wordCount: Int = 0,
    val readingTimeMinutes: Int = 1,
    val timestampMillis: Long = System.currentTimeMillis(),
    val status: String,
    val statusDetail: String,
    val epubPath: String
) {
    fun readingStatsLabel(): String =
        ArticleTextUtils.formatReadingStats(wordCount, readingTimeMinutes)

    fun formattedTimestamp(): String =
        SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()).format(Date(timestampMillis))

    fun statusBadgeLabel(): String = when (status) {
        HistoryStore.STATUS_SENT_EMAIL -> "Emailed"
        HistoryStore.STATUS_SHARED_KINDLE -> "Kindle App"
        HistoryStore.STATUS_READY_LOCAL -> "Ready"
        HistoryStore.STATUS_FAILED -> "Failed"
        else -> "Saved"
    }

    fun toExtractedArticle(): ExtractedArticle = ExtractedArticle(
        title = title,
        author = author,
        htmlBody = "",
        sourceUrl = sourceUrl,
        coverUrl = "",
        wordCount = wordCount,
        readingTimeMinutes = readingTimeMinutes
    )
}

object HistoryStore {

    const val STATUS_SENT_EMAIL = "SENT_EMAIL"
    const val STATUS_SHARED_KINDLE = "SHARED_KINDLE"
    const val STATUS_READY_LOCAL = "READY_LOCAL"
    const val STATUS_FAILED = "FAILED"

    private const val PREFS = "m2k_prefs"
    private const val KEY_HISTORY = "send_history"
    private const val MAX_HISTORY = 50

    @Synchronized
    fun getHistory(context: Context): List<HistoryEntry> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_HISTORY, "[]") ?: "[]"
        val arr = JSONArray(raw)
        val out = mutableListOf<HistoryEntry>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val title = o.optString("title").trim()
            val url = o.optString("sourceUrl").trim()
            if (title.isBlank() && url.isBlank()) continue
            out.add(
                HistoryEntry(
                    id = o.optString("id").ifBlank { UUID.randomUUID().toString() },
                    title = title.ifBlank { "Article" },
                    author = o.optString("author").ifBlank { "Author" },
                    sourceUrl = url,
                    collectionPrefix = o.optString("collectionPrefix"),
                    wordCount = o.optInt("wordCount", 0),
                    readingTimeMinutes = o.optInt("readingTimeMinutes", 1),
                    timestampMillis = o.optLong("timestampMillis", System.currentTimeMillis()),
                    status = o.optString("status", STATUS_READY_LOCAL),
                    statusDetail = o.optString("statusDetail"),
                    epubPath = o.optString("epubPath")
                )
            )
        }
        return out
    }

    @Synchronized
    fun record(context: Context, entry: HistoryEntry) {
        val current = getHistory(context).toMutableList()
        current.add(0, entry)
        val kept = current.take(MAX_HISTORY)
        val dropped = if (current.size > MAX_HISTORY) current.drop(MAX_HISTORY) else emptyList()
        saveHistory(context, kept)
        cleanupOrphanFiles(context, kept, dropped.map { it.epubPath })
    }

    @Synchronized
    fun updateAfterResend(
        context: Context,
        id: String,
        status: String,
        statusDetail: String
    ) {
        val current = getHistory(context).toMutableList()
        val idx = current.indexOfFirst { it.id == id }
        if (idx == -1) return
        val updated = current.removeAt(idx).copy(
            timestampMillis = System.currentTimeMillis(),
            status = status,
            statusDetail = statusDetail
        )
        current.add(0, updated)
        saveHistory(context, current)
    }

    @Synchronized
    fun updateEntryMetadataAndFile(
        context: Context,
        id: String,
        title: String,
        author: String,
        newEpubPath: String,
        status: String,
        statusDetail: String
    ): HistoryEntry? {
        val current = getHistory(context).toMutableList()
        val idx = current.indexOfFirst { it.id == id }
        if (idx == -1) return null
        val old = current.removeAt(idx)
        val oldPath = old.epubPath
        val updated = old.copy(
            title = title.trim().ifBlank { old.title },
            author = author.trim().ifBlank { old.author },
            epubPath = newEpubPath,
            status = status,
            statusDetail = statusDetail,
            timestampMillis = System.currentTimeMillis()
        )
        current.add(0, updated)
        saveHistory(context, current)
        if (oldPath != newEpubPath) {
            cleanupOrphanFiles(context, current, listOf(oldPath))
        }
        return updated
    }

    @Synchronized
    fun remove(context: Context, id: String) {
        val current = getHistory(context)
        val removed = current.filter { it.id == id }
        val kept = current.filterNot { it.id == id }
        saveHistory(context, kept)
        cleanupOrphanFiles(context, kept, removed.map { it.epubPath })
    }

    @Synchronized
    fun clear(context: Context) {
        val old = getHistory(context)
        saveHistory(context, emptyList())
        cleanupOrphanFiles(context, emptyList(), old.map { it.epubPath })
    }

    private fun saveHistory(context: Context, list: List<HistoryEntry>) {
        val arr = JSONArray()
        list.forEach { e ->
            arr.put(JSONObject().apply {
                put("id", e.id)
                put("title", e.title)
                put("author", e.author)
                put("sourceUrl", e.sourceUrl)
                put("collectionPrefix", e.collectionPrefix)
                put("wordCount", e.wordCount)
                put("readingTimeMinutes", e.readingTimeMinutes)
                put("timestampMillis", e.timestampMillis)
                put("status", e.status)
                put("statusDetail", e.statusDetail)
                put("epubPath", e.epubPath)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HISTORY, arr.toString())
            .apply()
    }

    private fun cleanupOrphanFiles(
        context: Context,
        kept: List<HistoryEntry>,
        candidatePaths: List<String>
    ) {
        val activePaths = kept.map { it.epubPath }.toSet()
        val epubRoot = File(context.filesDir, "epubs").absolutePath
        candidatePaths.forEach { path ->
            if (path.isBlank() || path in activePaths) return@forEach
            if (!path.startsWith(epubRoot)) return@forEach
            try {
                val file = File(path)
                val parent = file.parentFile
                if (file.exists()) file.delete()
                if (parent != null && parent.absolutePath != epubRoot && parent.listFiles()?.isEmpty() == true) {
                    parent.delete()
                }
            } catch (_: Exception) {
            }
        }
    }
}
