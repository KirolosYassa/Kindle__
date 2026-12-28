package com.medium2kindle.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

data class BookMetadataMatch(
    val title: String,
    val author: String,
    val coverUrl: String,
    val source: String,
    val score: Int = 0
)

object BookMetadataFetcher {

    private const val TIMEOUT_MS = 8000
    private val GENERIC_TITLES = setOf(
        "untitled", "unknown", "unknown author", "book", "imported epub",
        "local book", "pdf book", "document", "doc", "output", "converted",
        "calibre", "pandoc", "ebook", "epub", "file", "download", "new book",
        "sample", "test", "draft", "scan", "scanned", "index", "contents",
        "table of contents", "chapter 1", "cover", "title", "author"
    )
    private val SUMMARY_NOISE_RE = Regex(
        "\\b(summary of|unofficial|workbook|study guide|analysis of|key takeaways|companion guide)\\b|ملخص كتاب",
        RegexOption.IGNORE_CASE
    )
    private val GOODREADS_THUMB_RE = Regex(
        "\\._[A-Z0-9,_]+_\\.(?=jpe?g|png)",
        RegexOption.IGNORE_CASE
    )
    private val APPLE_THUMB_RE = Regex(
        "/\\d+x\\d+bb[^/]*\\.jpg",
        RegexOption.IGNORE_CASE
    )

    fun isGenericPlaceholderTitle(raw: String): Boolean {
        val cleaned = raw.trim().lowercase(Locale.ROOT)
        if (cleaned.isBlank()) return true
        if (cleaned in GENERIC_TITLES) return true
        val letters = cleaned.count { it.isLetter() }
        if (letters < 2) return true
        if (Regex("^[0-9a-f\\-_\\s]{6,}$", RegexOption.IGNORE_CASE).matches(cleaned)) return true
        if (Regex("^(copy of\\s+)?(doc|book|file|scan|img|document|output|converted)[\\s_\\-]*\\d*$", RegexOption.IGNORE_CASE).matches(cleaned)) {
            return true
        }
        return false
    }

    fun cleanBookQuery(raw: String): String {
        var s = raw.trim()
        s = s.replace(Regex("^(?:local|epub|file|content)://", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("\\.(?:epub|pdf|docx|txt|md|html?)$", RegexOption.IGNORE_CASE), "")
        // Strip common site/download noise in brackets or parens
        s = s.replace(Regex("\\([^)]*(?:z-?lib|annas|pdfdrive|oceanofpdf|libgen|epub|kindle|arabic|english|ar|en|v\\d+|\\d{4})[^)]*\\)", RegexOption.IGNORE_CASE), " ")
        s = s.replace(Regex("\\[[^\\]]*(?:z-?lib|annas|pdfdrive|libgen|epub|kindle|ar|en)[^\\]]*\\]", RegexOption.IGNORE_CASE), " ")
        s = s.replace(Regex("\\(\\d{1,3}\\)\\s*$"), " ")
        s = s.replace(Regex("[_\\-]+(?:converted|kindle|epub|final|ocr|rtl|fixed|clean|edited|v\\d+)$", RegexOption.IGNORE_CASE), " ")
        s = s.replace('_', ' ')
        s = s.replace(Regex("\\s+-\\s+"), " ")
        s = s.replace(Regex("\\s+"), " ").trim(' ', '-', ':', '|', '—', '–', '.')
        return s
    }

    suspend fun findBestMatch(rawQuery: String, authorHint: String = ""): BookMetadataMatch? {
        val primary = searchCandidates(rawQuery, authorHint)
        if (primary.isNotEmpty()) {
            return primary.firstOrNull { it.score > 0 } ?: primary.first()
        }
        val mainTitle = rawQuery.split(Regex("[:—–]|\\s+-\\s+")).firstOrNull()?.trim().orEmpty()
        if (mainTitle.length >= 3 && mainTitle != rawQuery.trim()) {
            val fallback = searchCandidates(mainTitle, authorHint)
            return fallback.firstOrNull { it.score > 0 } ?: fallback.firstOrNull()
        }
        return null
    }

    suspend fun searchCandidates(rawQuery: String, authorHint: String = ""): List<BookMetadataMatch> =
        withContext(Dispatchers.IO) {
            val query = cleanBookQuery(rawQuery)
            if (query.length < 2) return@withContext emptyList()

            val cleanAuthorHint = authorHint
                .takeUnless { isGenericPlaceholderTitle(it) }
                ?.trim()
                .orEmpty()
            val queryIsArabic = ArticleTextUtils.containsArabic(query)

            val allRaw = coroutineScope {
                val goodreadsDeferred = async { fetchGoodreads(query) }
                val appleGlobalDeferred = async { fetchAppleBooks(query, country = null) }
                val appleEgyptDeferred = if (queryIsArabic) {
                    async { fetchAppleBooks(query, country = "eg") }
                } else null
                val openLibraryDeferred = async { fetchOpenLibrary(query) }

                val merged = mutableListOf<BookMetadataMatch>()
                merged.addAll(goodreadsDeferred.await())
                merged.addAll(appleGlobalDeferred.await())
                if (appleEgyptDeferred != null) {
                    merged.addAll(appleEgyptDeferred.await())
                }
                merged.addAll(openLibraryDeferred.await())
                merged
            }

            if (allRaw.none { it.coverUrl.isNotBlank() }) {
                allRaw.addAll(fetchGoogleBooks(query))
            }

            if (allRaw.isEmpty()) return@withContext emptyList()

            val scored = allRaw
                .map { candidate ->
                    candidate.copy(score = scoreCandidate(query, cleanAuthorHint, queryIsArabic, candidate))
                }
                .sortedByDescending { it.score }

            // Deduplicate identical (normalizedTitle, normalizedAuthor, source)
            val deduped = mutableListOf<BookMetadataMatch>()
            val seen = mutableSetOf<String>()
            for (item in scored) {
                val key = "${normalizeForCompare(item.title)}|${normalizeForCompare(item.author)}|${item.source}"
                if (seen.add(key)) {
                    deduped.add(item)
                }
            }

            // Enrich top result's missing cover or author from another strong match with the same base title
            if (deduped.isNotEmpty()) {
                val top = deduped[0]
                val topBase = baseTitleForCompare(top.title)
                val sameBookMatches = deduped.drop(1).filter {
                    baseTitleForCompare(it.title) == topBase && it.score >= top.score - 45
                }
                val enrichedCover = top.coverUrl.ifBlank {
                    sameBookMatches.firstOrNull { it.coverUrl.isNotBlank() }?.coverUrl.orEmpty()
                }
                val enrichedAuthor = top.author
                    .takeUnless { isGenericPlaceholderTitle(it) }
                    ?: sameBookMatches
                        .map { it.author }
                        .firstOrNull { !isGenericPlaceholderTitle(it) }
                        .orEmpty()
                if (enrichedCover != top.coverUrl || enrichedAuthor != top.author) {
                    deduped[0] = top.copy(coverUrl = enrichedCover, author = enrichedAuthor)
                }
            }

            deduped.take(10)
        }

    private fun fetchGoodreads(query: String): List<BookMetadataMatch> {
        val out = mutableListOf<BookMetadataMatch>()
        try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val body = httpGet("https://www.goodreads.com/book/auto_complete?format=json&q=$encoded")
                ?: return emptyList()
            val arr = JSONArray(body)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val title = o.optString("title").trim()
                if (title.isBlank()) continue
                val authorObj = o.optJSONObject("author")
                val rawAuthor = authorObj?.optString("name")?.trim().orEmpty()
                val author = if (isGenericPlaceholderTitle(rawAuthor)) "" else rawAuthor
                val rawImg = o.optString("imageUrl").trim()
                val coverUrl = if (rawImg.isBlank() || rawImg.contains("/nophoto/", ignoreCase = true)) {
                    ""
                } else {
                    rawImg.replace(GOODREADS_THUMB_RE, ".")
                }
                out.add(
                    BookMetadataMatch(
                        title = title,
                        author = author,
                        coverUrl = coverUrl,
                        source = "Goodreads"
                    )
                )
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun fetchAppleBooks(query: String, country: String?): List<BookMetadataMatch> {
        val out = mutableListOf<BookMetadataMatch>()
        try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val countryParam = if (!country.isNullOrBlank()) "&country=$country" else ""
            val body = httpGet("https://itunes.apple.com/search?media=ebook&limit=6$countryParam&term=$encoded")
                ?: return emptyList()
            val results = JSONObject(body).optJSONArray("results") ?: return emptyList()
            for (i in 0 until results.length()) {
                val o = results.optJSONObject(i) ?: continue
                val title = o.optString("trackName").trim()
                if (title.isBlank()) continue
                val author = o.optString("artistName").trim()
                val art100 = o.optString("artworkUrl100").trim()
                val hiRes = if (art100.startsWith("http")) {
                    art100.replace(APPLE_THUMB_RE, "/900x900bb.jpg")
                } else {
                    ""
                }
                out.add(
                    BookMetadataMatch(
                        title = title,
                        author = if (isGenericPlaceholderTitle(author)) "" else author,
                        coverUrl = hiRes,
                        source = "Apple Books"
                    )
                )
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun fetchOpenLibrary(query: String): List<BookMetadataMatch> {
        val out = mutableListOf<BookMetadataMatch>()
        try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val body = httpGet("https://openlibrary.org/search.json?q=$encoded&limit=5&fields=title,author_name,cover_i")
                ?: return emptyList()
            val docs = JSONObject(body).optJSONArray("docs") ?: return emptyList()
            for (i in 0 until docs.length()) {
                val o = docs.optJSONObject(i) ?: continue
                val title = o.optString("title").trim()
                if (title.isBlank()) continue
                val rawAuthor = o.optJSONArray("author_name")?.optString(0)?.trim().orEmpty()
                val coverId = o.optLong("cover_i", 0L)
                val coverUrl = if (coverId > 0L) {
                    "https://covers.openlibrary.org/b/id/${coverId}-L.jpg?default=false"
                } else {
                    ""
                }
                out.add(
                    BookMetadataMatch(
                        title = title,
                        author = if (isGenericPlaceholderTitle(rawAuthor)) "" else rawAuthor,
                        coverUrl = coverUrl,
                        source = "Open Library"
                    )
                )
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun fetchGoogleBooks(query: String): List<BookMetadataMatch> {
        val out = mutableListOf<BookMetadataMatch>()
        try {
            val encoded = URLEncoder.encode(query, "UTF-8")
            val body = httpGet("https://www.googleapis.com/books/v1/volumes?q=$encoded&maxResults=4")
                ?: return emptyList()
            val items = JSONObject(body).optJSONArray("items") ?: return emptyList()
            for (i in 0 until items.length()) {
                val info = items.optJSONObject(i)?.optJSONObject("volumeInfo") ?: continue
                val title = info.optString("title").trim()
                if (title.isBlank()) continue
                val rawAuthor = info.optJSONArray("authors")?.optString(0)?.trim().orEmpty()
                val imageLinks = info.optJSONObject("imageLinks")
                val rawThumb = imageLinks?.optString("thumbnail")
                    ?.ifBlank { imageLinks.optString("smallThumbnail") }
                    .orEmpty()
                val coverUrl = rawThumb
                    .replaceFirst("http://", "https://")
                    .replace("&edge=curl", "")
                out.add(
                    BookMetadataMatch(
                        title = title,
                        author = if (isGenericPlaceholderTitle(rawAuthor)) "" else rawAuthor,
                        coverUrl = coverUrl,
                        source = "Google Books"
                    )
                )
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun httpGet(url: String): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", MediumExtractor.USER_AGENT)
            setRequestProperty("Accept", "application/json, text/plain, */*")
        }
        return try {
            if (conn.responseCode !in 200..299) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun scoreCandidate(
        query: String,
        authorHint: String,
        queryIsArabic: Boolean,
        candidate: BookMetadataMatch
    ): Int {
        var score = 0
        val qNorm = normalizeForCompare(query)
        val cNorm = normalizeForCompare(candidate.title)
        val cBase = baseTitleForCompare(candidate.title)

        // Title match
        if (cNorm == qNorm || cBase == qNorm) {
            score += 60
        } else {
            val qTokens = tokenize(qNorm)
            val cTokens = tokenize(cNorm)
            if (qTokens.isNotEmpty() && cTokens.isNotEmpty()) {
                val overlap = qTokens.count { it in cTokens }
                val ratio = overlap.toFloat() / qTokens.size.toFloat()
                when {
                    ratio >= 0.99f -> score += 45
                    ratio >= 0.7f -> score += 32
                    ratio >= 0.45f -> score += 18
                    overlap >= 1 -> score += 10
                    else -> score -= 10
                }
                // Slight bonus when candidate title length closely matches query
                if (cTokens.size > qTokens.size + 4) {
                    score -= 6
                }
            }
        }

        // Script match (keeps Arabic books in Arabic!)
        val cIsArabic = ArticleTextUtils.containsArabic(candidate.title)
        if (queryIsArabic == cIsArabic) {
            score += 35
        } else {
            score -= 20
        }

        // Author match
        if (candidate.author.isNotBlank()) {
            score += 10
            if (authorHint.isNotBlank()) {
                val aHintNorm = normalizeForCompare(authorHint)
                val cAuthNorm = normalizeForCompare(candidate.author)
                if (aHintNorm.isNotBlank() && (cAuthNorm.contains(aHintNorm) || aHintNorm.contains(cAuthNorm))) {
                    score += 25
                }
            }
        }

        // Cover art availability & resolution bonus
        if (candidate.coverUrl.isNotBlank()) {
            score += 25
            if (candidate.source == "Apple Books" && candidate.coverUrl.contains("900x900bb.jpg")) {
                score += 8
            }
        }

        // Penalize summaries, workbooks, and study guides unless user explicitly asked for one
        if (SUMMARY_NOISE_RE.containsMatchIn(candidate.title) && !SUMMARY_NOISE_RE.containsMatchIn(query)) {
            score -= 70
        }

        return score
    }

    private fun baseTitleForCompare(title: String): String {
        val base = title.substringBefore(':').substringBefore('—').substringBefore(" - ")
        return normalizeForCompare(base)
    }

    private fun normalizeForCompare(raw: String): String {
        return raw
            .lowercase(Locale.ROOT)
            .replace(Regex("[\\u064B-\\u065F\\u0670\\u0640]"), "") // Strip Arabic tashkeel/tatweel
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun tokenize(norm: String): Set<String> =
        norm.split(' ').filter { it.length >= 2 }.toSet()
}
