package com.medium2kindle.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class WatchedCollection(
    val name: String,
    val url: String
)

object CollectionStore {

    private const val PREFS = "m2k_prefs"
    private const val KEY_COLLECTIONS = "watched_collections"
    private const val KEY_SENT_URLS = "sent_article_urls"
    private const val KEY_INTERVAL_HOURS = "sync_interval_hours"
    private const val KEY_LAST_SYNC = "last_sync_status"

    fun getCollections(context: Context): List<WatchedCollection> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_COLLECTIONS, "[]") ?: "[]"
        val arr = JSONArray(raw)
        val result = mutableListOf<WatchedCollection>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = obj.optString("name").trim()
            val url = obj.optString("url").trim()
            if (url.isNotBlank()) {
                result.add(WatchedCollection(name = name, url = url))
            }
        }
        return result
    }

    fun addCollection(context: Context, name: String, url: String) {
        val cleanUrl = url.substringBefore("?").trim()
        val list = getCollections(context).filterNot { it.url == cleanUrl }.toMutableList()
        list.add(WatchedCollection(name = name.trim().ifBlank { deriveNameFromUrl(cleanUrl) }, url = cleanUrl))
        saveCollections(context, list)
    }

    fun renameCollection(context: Context, url: String, newName: String) {
        val cleanUrl = url.substringBefore("?").trim()
        val list = getCollections(context).map { col ->
            if (col.url == cleanUrl) col.copy(name = newName.trim()) else col
        }
        saveCollections(context, list)
    }

    fun removeCollection(context: Context, url: String) {
        val list = getCollections(context).filterNot { it.url == url }
        saveCollections(context, list)
    }

    private fun saveCollections(context: Context, list: List<WatchedCollection>) {
        val arr = JSONArray()
        list.forEach { c ->
            arr.put(JSONObject().apply {
                put("name", c.name)
                put("url", c.url)
            })
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_COLLECTIONS, arr.toString())
            .apply()
    }

    fun getSentUrls(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_SENT_URLS, emptySet())
            ?.toSet() ?: emptySet()

    fun markUrlSent(context: Context, url: String) {
        val clean = normalizeArticleUrl(url)
        val updated = getSentUrls(context).toMutableSet().apply { add(clean) }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_SENT_URLS, updated)
            .apply()
    }

    fun normalizeArticleUrl(url: String): String = url.substringBefore("?").trim()

    fun getIntervalHours(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_INTERVAL_HOURS, 4L)

    fun setIntervalHours(context: Context, hours: Long) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_INTERVAL_HOURS, hours)
            .apply()
    }

    fun getLastSyncStatus(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LAST_SYNC, "Never synced yet.") ?: "Never synced yet."

    fun setLastSyncStatus(context: Context, status: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_SYNC, status)
            .apply()
    }

    fun isMediumCollectionUrl(url: String): Boolean =
        url.contains("medium.com") && url.contains("/list/")

    fun deriveNameFromUrl(url: String): String {
        val slug = url.substringAfter("/list/", "").substringBefore("?").trim('/')
        if (slug.isBlank()) return "Reading List"
        // If Medium only gave a hex ID (e.g. 46a22dcd2b15), use a clean default instead of numbers
        if (Regex("^[0-9a-f]{8,}$", RegexOption.IGNORE_CASE).matches(slug)) {
            return "Reading List"
        }
        val cleaned = slug.replace(Regex("-[0-9a-f]{8,}$"), "").replace("-", " ").trim()
        return cleaned.replaceFirstChar { it.uppercase() }.ifBlank { "Reading List" }
    }
}
