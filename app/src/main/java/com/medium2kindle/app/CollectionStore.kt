package com.medium2kindle.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class CollectionArticle(
    val url: String,
    val title: String,
    val author: String = "",
    val lastError: String = ""
)

data class WatchedCollection(
    val name: String,
    val url: String,
    val lastCheckedMillis: Long = 0L,
    val lastStatus: String = "",
    val articles: List<CollectionArticle> = emptyList()
)

object CollectionStore {

    private const val PREFS = "m2k_prefs"
    private const val KEY_COLLECTIONS = "watched_collections"
    private const val KEY_SENT_URLS = "sent_article_urls"
    private const val KEY_INTERVAL_HOURS = "sync_interval_hours"
    private const val KEY_LAST_SYNC = "last_sync_status"

    @Synchronized
    fun getCollections(context: Context): List<WatchedCollection> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_COLLECTIONS, "[]") ?: "[]"
        val arr = try {
            JSONArray(raw)
        } catch (_: Exception) {
            return emptyList()
        }
        val result = mutableListOf<WatchedCollection>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = obj.optString("name").trim()
            val url = obj.optString("url").trim()
            if (url.isBlank()) continue
            val articlesArr = obj.optJSONArray("articles")
            val articles = mutableListOf<CollectionArticle>()
            if (articlesArr != null) {
                for (j in 0 until articlesArr.length()) {
                    val ao = articlesArr.optJSONObject(j) ?: continue
                    val aUrl = ao.optString("url").trim()
                    if (aUrl.isBlank()) continue
                    articles.add(
                        CollectionArticle(
                            url = aUrl,
                            title = ao.optString("title").trim(),
                            author = ao.optString("author").trim(),
                            lastError = ao.optString("lastError").trim()
                        )
                    )
                }
            }
            result.add(
                WatchedCollection(
                    name = name,
                    url = url,
                    lastCheckedMillis = obj.optLong("lastCheckedMillis", 0L),
                    lastStatus = obj.optString("lastStatus").trim(),
                    articles = articles
                )
            )
        }
        return result
    }

    @Synchronized
    fun addCollection(context: Context, name: String, url: String) {
        val cleanUrl = url.substringBefore("?").trim().trimEnd('/')
        val existingList = getCollections(context)
        val existing = existingList.firstOrNull { it.url.trimEnd('/') == cleanUrl }
        val updatedList = existingList.filterNot { it.url.trimEnd('/') == cleanUrl }.toMutableList()
        val resolvedName = name.trim().ifBlank { existing?.name?.ifBlank { null } ?: deriveNameFromUrl(cleanUrl) }
        updatedList.add(
            WatchedCollection(
                name = resolvedName,
                url = cleanUrl,
                lastCheckedMillis = existing?.lastCheckedMillis ?: 0L,
                lastStatus = existing?.lastStatus.orEmpty(),
                articles = existing?.articles.orEmpty()
            )
        )
        saveCollections(context, updatedList)
    }

    @Synchronized
    fun renameCollection(context: Context, url: String, newName: String) {
        val cleanUrl = url.substringBefore("?").trim().trimEnd('/')
        val list = getCollections(context).map { col ->
            if (col.url.trimEnd('/') == cleanUrl) col.copy(name = newName.trim()) else col
        }
        saveCollections(context, list)
    }

    @Synchronized
    fun removeCollection(context: Context, url: String) {
        val cleanUrl = url.substringBefore("?").trim().trimEnd('/')
        val list = getCollections(context).filterNot { it.url.trimEnd('/') == cleanUrl }
        saveCollections(context, list)
    }

    @Synchronized
    fun updateCollectionSyncResult(
        context: Context,
        url: String,
        discoveredItems: List<ExtractedListItem>?,
        lastStatus: String
    ) {
        val cleanUrl = url.substringBefore("?").trim().trimEnd('/')
        val now = System.currentTimeMillis()
        val list = getCollections(context).map { col ->
            if (col.url.trimEnd('/') != cleanUrl) {
                col
            } else {
                val mergedArticles = if (discoveredItems == null) {
                    col.articles
                } else {
                    val oldByKey = col.articles.associateBy { canonicalStoryKey(it.url) }
                    discoveredItems.map { item ->
                        val key = canonicalStoryKey(item.url)
                        val old = oldByKey[key]
                        val cleanItemUrl = item.url.substringBefore("?").substringBefore("#").trim().trimEnd('/')
                        val chosenUrl = when {
                            old != null && cleanItemUrl.contains("/p/") && !old.url.contains("/p/") -> old.url
                            else -> cleanItemUrl
                        }
                        CollectionArticle(
                            url = chosenUrl,
                            title = old?.title?.takeIf { it.isNotBlank() } ?: item.title.ifBlank { deriveArticleTitleFromUrl(chosenUrl) },
                            author = old?.author?.takeIf { it.isNotBlank() } ?: item.author,
                            lastError = old?.lastError.orEmpty()
                        )
                    }
                }
                col.copy(
                    lastCheckedMillis = now,
                    lastStatus = lastStatus,
                    articles = mergedArticles
                )
            }
        }
        saveCollections(context, list)
    }

    @Synchronized
    fun updateCollectionArticleState(
        context: Context,
        collectionUrl: String,
        articleUrl: String,
        title: String? = null,
        author: String? = null,
        lastError: String? = null
    ) {
        val cleanColUrl = collectionUrl.substringBefore("?").trim().trimEnd('/')
        val targetKey = canonicalStoryKey(articleUrl)
        val list = getCollections(context).map { col ->
            if (col.url.trimEnd('/') != cleanColUrl) {
                col
            } else {
                val updatedArticles = col.articles.map { art ->
                    if (canonicalStoryKey(art.url) == targetKey) {
                        art.copy(
                            title = title?.takeIf { it.isNotBlank() } ?: art.title,
                            author = author?.takeIf { it.isNotBlank() } ?: art.author,
                            lastError = lastError ?: art.lastError
                        )
                    } else {
                        art
                    }
                }
                col.copy(articles = updatedArticles)
            }
        }
        saveCollections(context, list)
    }

    private fun saveCollections(context: Context, list: List<WatchedCollection>) {
        val arr = JSONArray()
        list.forEach { c ->
            val articlesArr = JSONArray()
            c.articles.forEach { a ->
                articlesArr.put(JSONObject().apply {
                    put("url", a.url)
                    put("title", a.title)
                    put("author", a.author)
                    put("lastError", a.lastError)
                })
            }
            arr.put(JSONObject().apply {
                put("name", c.name)
                put("url", c.url)
                put("lastCheckedMillis", c.lastCheckedMillis)
                put("lastStatus", c.lastStatus)
                put("articles", articlesArr)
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

    fun isArticleSent(
        context: Context,
        url: String,
        sentUrls: Set<String> = getSentUrls(context)
    ): Boolean {
        val normalized = normalizeArticleUrl(url).trimEnd('/')
        if (normalized in sentUrls || normalizeArticleUrl(url) in sentUrls) return true
        val targetKey = canonicalStoryKey(url)
        return sentUrls.any { canonicalStoryKey(it) == targetKey }
    }

    fun unmarkArticlesSent(context: Context, urlsToClear: Collection<String>) {
        if (urlsToClear.isEmpty()) return
        val keysToClear = urlsToClear.map { canonicalStoryKey(it) }.toSet()
        val updated = getSentUrls(context).filterNot { canonicalStoryKey(it) in keysToClear }.toSet()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_SENT_URLS, updated)
            .apply()
    }

    fun extractMediumPostId(url: String): String? {
        val path = normalizeArticleUrl(url).substringBefore("#").trimEnd('/')
        val match = Regex("(?:^|[-/])([0-9a-f]{10,16})$", RegexOption.IGNORE_CASE).find(path)
        return match?.groupValues?.getOrNull(1)?.lowercase()
    }

    fun canonicalStoryKey(url: String): String {
        val postId = extractMediumPostId(url)
        return if (postId != null) {
            "medium:$postId"
        } else {
            normalizeArticleUrl(url).substringBefore("#").trimEnd('/').lowercase()
        }
    }

    fun deriveArticleTitleFromUrl(url: String): String {
        val path = normalizeArticleUrl(url).substringBefore("#").trimEnd('/')
        val lastSeg = path.substringAfterLast('/', "").trim()
        if (lastSeg.isBlank()) return url
        val withoutId = lastSeg.replace(Regex("-[0-9a-f]{8,16}$", RegexOption.IGNORE_CASE), "")
        if (withoutId.isBlank() || Regex("^[0-9a-f]{8,16}$", RegexOption.IGNORE_CASE).matches(withoutId)) {
            return "Medium Story (${lastSeg.take(8)})"
        }
        return withoutId.replace('-', ' ').trim().replaceFirstChar { it.uppercase() }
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
