package com.medium2kindle.app

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.io.IOException
import java.text.NumberFormat
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.ceil

data class ExtractedList(
    val title: String,
    val urls: List<String>
)

data class ExtractedArticle(
    val title: String,
    val author: String,
    val htmlBody: String,
    val sourceUrl: String,
    val coverUrl: String = "",
    val wordCount: Int = 0,
    val readingTimeMinutes: Int = 1,
    val isRtl: Boolean = false
) {
    fun formattedReadingStats(): String =
        ArticleTextUtils.formatReadingStats(effectiveWordCount(), effectiveReadingMinutes())

    fun effectiveWordCount(): Int =
        if (wordCount > 0) wordCount else ArticleTextUtils.countWordsFromHtml(htmlBody)

    fun effectiveReadingMinutes(): Int {
        val words = effectiveWordCount()
        return if (readingTimeMinutes > 0 && wordCount > 0) {
            readingTimeMinutes
        } else {
            ArticleTextUtils.estimateReadingMinutes(words)
        }
    }
}

object ArticleTextUtils {
    private const val WORDS_PER_MINUTE = 225.0

    fun countWordsFromHtml(html: String): Int {
        if (html.isBlank()) return 0
        val plain = html
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("&(?:nbsp|amp|lt|gt|quot|apos|#\\d+|#x[0-9a-fA-F]+);"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (plain.isBlank()) return 0
        return plain.split(Regex("\\s+")).count { it.isNotBlank() }
    }

    fun estimateReadingMinutes(wordCount: Int): Int {
        if (wordCount <= 0) return 1
        return ceil(wordCount / WORDS_PER_MINUTE).toInt().coerceAtLeast(1)
    }

    fun formatReadingStats(wordCount: Int, readingMinutes: Int): String {
        val safeWords = wordCount.coerceAtLeast(0)
        val safeMins = readingMinutes.coerceAtLeast(1)
        val formattedWords = NumberFormat.getIntegerInstance(Locale.US).format(safeWords)
        return "$safeMins min read • $formattedWords words"
    }

    fun isRtlChar(c: Char): Boolean {
        val code = c.code
        return (code in 0x0600..0x06FF) ||
            (code in 0x0750..0x077F) ||
            (code in 0x08A0..0x08FF) ||
            (code in 0xFB50..0xFDFF) ||
            (code in 0xFE70..0xFEFF) ||
            (code in 0x0590..0x05FF)
    }

    fun containsArabic(text: String): Boolean = text.any { c ->
        val code = c.code
        (code in 0x0600..0x06FF) || (code in 0x0750..0x077F) || (code in 0x08A0..0x08FF) ||
            (code in 0xFB50..0xFDFF) || (code in 0xFE70..0xFEFF)
    }

    fun isPredominantlyRtl(htmlOrText: String): Boolean {
        if (htmlOrText.isBlank()) return false
        val plain = htmlOrText.replace(Regex("<[^>]+>"), " ")
        var rtlCount = 0
        var ltrCount = 0
        for (c in plain) {
            if (isRtlChar(c)) {
                rtlCount++
            } else if ((c in 'A'..'Z') || (c in 'a'..'z')) {
                ltrCount++
            }
            if (rtlCount + ltrCount >= 2000) break
        }
        if (rtlCount == 0) return false
        return rtlCount * 4 >= (rtlCount + ltrCount)
    }
}

object MediumExtractor {

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    private const val SETTLE_DELAY_MS = 2800L
    private const val LOAD_TIMEOUT_MS = 25000L

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun extract(webView: WebView, url: String): ExtractedArticle =
        suspendCancellableCoroutine { cont ->
            val mainHandler = Handler(Looper.getMainLooper())
            mainHandler.post {
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

                webView.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    userAgentString = USER_AGENT
                }

                var settled = false
                var extractRunnable: Runnable? = null
                var timeoutRunnable: Runnable? = null

                fun cleanup() {
                    extractRunnable?.let { mainHandler.removeCallbacks(it) }
                    timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                }

                timeoutRunnable = Runnable {
                    if (settled || !cont.isActive) return@Runnable
                    settled = true
                    cleanup()
                    webView.stopLoading()
                    cont.resumeWithException(IOException("Timed out loading article."))
                }
                mainHandler.postDelayed(timeoutRunnable!!, LOAD_TIMEOUT_MS)

                cont.invokeOnCancellation {
                    mainHandler.post {
                        settled = true
                        cleanup()
                        webView.stopLoading()
                    }
                }

                webView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean = false

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?
                    ) {
                        if (settled || !cont.isActive) return
                        if (request?.isForMainFrame == true) {
                            settled = true
                            cleanup()
                            val msg = error?.description?.toString()?.ifBlank { "Network error" } ?: "Network error"
                            cont.resumeWithException(IOException("Failed to load page: $msg"))
                        }
                    }

                    override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                        if (settled || !cont.isActive) return
                        // Scroll through the page so lazy-loaded sections and images render
                        view?.evaluateJavascript(
                            "window.scrollTo(0, Math.min(document.body.scrollHeight, 12000));",
                            null
                        )
                        extractRunnable?.let { mainHandler.removeCallbacks(it) }
                        extractRunnable = Runnable {
                            if (settled || !cont.isActive) return@Runnable
                            settled = true
                            cleanup()
                            webView.evaluateJavascript(EXTRACTION_JS) { rawJson ->
                                if (!cont.isActive) return@evaluateJavascript
                                try {
                                    val parsed = parseJsResult(rawJson, url)
                                    cont.resume(parsed)
                                } catch (e: Exception) {
                                    cont.resumeWithException(e)
                                }
                            }
                        }
                        mainHandler.postDelayed(extractRunnable!!, SETTLE_DELAY_MS)
                    }
                }

                webView.loadUrl(url)
            }
        }

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun extractListArticleUrls(webView: WebView, listUrl: String): ExtractedList =
        suspendCancellableCoroutine { cont ->
            val mainHandler = Handler(Looper.getMainLooper())
            mainHandler.post {
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

                webView.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    userAgentString = USER_AGENT
                }

                var settled = false
                var extractRunnable: Runnable? = null
                var timeoutRunnable: Runnable? = null

                fun cleanup() {
                    extractRunnable?.let { mainHandler.removeCallbacks(it) }
                    timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
                }

                timeoutRunnable = Runnable {
                    if (settled || !cont.isActive) return@Runnable
                    settled = true
                    cleanup()
                    webView.stopLoading()
                    cont.resumeWithException(IOException("Timed out loading Medium collection."))
                }
                mainHandler.postDelayed(timeoutRunnable!!, LOAD_TIMEOUT_MS)

                cont.invokeOnCancellation {
                    mainHandler.post {
                        settled = true
                        cleanup()
                        webView.stopLoading()
                    }
                }

                webView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean = false

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?
                    ) {
                        if (settled || !cont.isActive) return
                        if (request?.isForMainFrame == true) {
                            settled = true
                            cleanup()
                            val msg = error?.description?.toString()?.ifBlank { "Network error" } ?: "Network error"
                            cont.resumeWithException(IOException("Failed to load collection: $msg"))
                        }
                    }

                    override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                        if (settled || !cont.isActive) return
                        view?.evaluateJavascript("window.scrollTo(0, document.body.scrollHeight);", null)
                        extractRunnable?.let { mainHandler.removeCallbacks(it) }
                        extractRunnable = Runnable {
                            if (settled || !cont.isActive) return@Runnable
                            settled = true
                            cleanup()
                            webView.evaluateJavascript(LIST_EXTRACTION_JS) { rawJson ->
                                if (!cont.isActive) return@evaluateJavascript
                                try {
                                    cont.resume(parseListResult(rawJson))
                                } catch (e: Exception) {
                                    cont.resumeWithException(e)
                                }
                            }
                        }
                        mainHandler.postDelayed(extractRunnable!!, SETTLE_DELAY_MS)
                    }
                }

                webView.loadUrl(listUrl)
            }
        }

    private fun parseListResult(rawJson: String?): ExtractedList {
        if (rawJson.isNullOrBlank() || rawJson == "null") return ExtractedList("", emptyList())
        val unescaped = if (rawJson.startsWith("\"") && rawJson.endsWith("\"")) {
            JSONObject("{\"v\":$rawJson}").getString("v")
        } else {
            rawJson
        }
        val obj = JSONObject(unescaped)
        val listTitle = obj.optString("listTitle").trim()
        val arr = obj.optJSONArray("urls")
        val out = LinkedHashSet<String>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val u = arr.optString(i).substringBefore("?").trim()
                if (u.startsWith("http")) out.add(u)
            }
        }
        return ExtractedList(title = listTitle, urls = out.toList())
    }

    private fun parseJsResult(rawJson: String?, sourceUrl: String): ExtractedArticle {
        if (rawJson.isNullOrBlank() || rawJson == "null") {
            throw IllegalStateException("Could not extract article from page.")
        }
        // evaluateJavascript wraps string results in quotes and escapes them
        val unescaped = if (rawJson.startsWith("\"") && rawJson.endsWith("\"")) {
            JSONObject("{\"v\":$rawJson}").getString("v")
        } else {
            rawJson
        }
        val obj = JSONObject(unescaped)
        val host = Uri.parse(sourceUrl).host.orEmpty().removePrefix("www.")
        val isMedium = host.contains("medium.com", ignoreCase = true)

        val defaultTitle = if (isMedium) "Medium Article" else (host.ifBlank { "Web Article" })
        val defaultAuthor = if (isMedium) "Medium Author" else (host.ifBlank { "Unknown Author" })

        val title = obj.optString("title").trim().ifBlank { defaultTitle }
        val author = obj.optString("author").trim().ifBlank { defaultAuthor }
        val html = obj.optString("html")
        val coverUrl = obj.optString("coverUrl").trim()
        val jsWordCount = obj.optInt("wordCount", 0)
        val jsIsRtl = obj.optBoolean("isRtl", false)

        if (html.isBlank()) {
            val hint = if (isMedium) {
                "Article body was empty. Try signing in to Medium in Account Settings."
            } else {
                "Could not extract readable article content from this page."
            }
            throw IllegalStateException(hint)
        }

        val wordCount = if (jsWordCount > 0) jsWordCount else ArticleTextUtils.countWordsFromHtml(html)
        val readingMinutes = ArticleTextUtils.estimateReadingMinutes(wordCount)
        val isRtl = jsIsRtl || ArticleTextUtils.isPredominantlyRtl(html)

        return ExtractedArticle(
            title = title,
            author = author,
            htmlBody = html,
            sourceUrl = sourceUrl,
            coverUrl = coverUrl,
            wordCount = wordCount,
            readingTimeMinutes = readingMinutes,
            isRtl = isRtl
        )
    }

    private val EXTRACTION_JS = """
        (function() {
            function getMeta(selectors) {
                for (var i = 0; i < selectors.length; i++) {
                    var el = document.querySelector(selectors[i]);
                    if (el) {
                        var val = (el.getAttribute('content') || el.textContent || '').trim();
                        if (val) return val;
                    }
                }
                return '';
            }

            function resolveUrl(raw) {
                if (!raw) return '';
                try {
                    return new URL(raw, location.href).href;
                } catch (e) {
                    return raw;
                }
            }

            function extractFromJsonLd() {
                var res = { title: '', author: '', image: '' };
                function inspectNode(node) {
                    if (!node || typeof node !== 'object') return;
                    if (Array.isArray(node)) {
                        node.forEach(inspectNode);
                        return;
                    }
                    if (Array.isArray(node['@graph'])) {
                        inspectNode(node['@graph']);
                    }
                    var typeStr = Array.isArray(node['@type']) ? node['@type'].join(' ') : (node['@type'] || '');
                    var isArticle = /Article|BlogPosting|NewsArticle|Report|ScholarlyArticle|WebPage/i.test(typeStr) || !!node.headline;
                    if (isArticle) {
                        if (!res.title && typeof node.headline === 'string') res.title = node.headline.trim();
                        if (!res.title && typeof node.name === 'string') res.title = node.name.trim();
                        if (!res.author && node.author) {
                            if (typeof node.author === 'string') res.author = node.author.trim();
                            else if (node.author.name) res.author = String(node.author.name).trim();
                            else if (Array.isArray(node.author) && node.author[0]) {
                                res.author = typeof node.author[0] === 'string'
                                    ? node.author[0].trim()
                                    : (node.author[0].name ? String(node.author[0].name).trim() : '');
                            }
                        }
                        if (!res.image && node.image) {
                            if (typeof node.image === 'string') res.image = node.image.trim();
                            else if (node.image.url) res.image = String(node.image.url).trim();
                            else if (Array.isArray(node.image) && node.image[0]) {
                                res.image = typeof node.image[0] === 'string'
                                    ? node.image[0].trim()
                                    : (node.image[0].url ? String(node.image[0].url).trim() : '');
                            }
                        }
                    }
                }
                document.querySelectorAll('script[type="application/ld+json"]').forEach(function(s) {
                    try {
                        inspectNode(JSON.parse(s.textContent));
                    } catch (e) {}
                });
                return res;
            }

            var ld = extractFromJsonLd();
            var siteName = getMeta(['meta[property="og:site_name"]', 'meta[name="application-name"]']);

            function cleanDocTitle(raw) {
                if (!raw) return '';
                if (siteName) {
                    var suffixes = [' | ' + siteName, ' - ' + siteName, ' — ' + siteName, ' · ' + siteName];
                    for (var i = 0; i < suffixes.length; i++) {
                        if (raw.endsWith(suffixes[i]) && raw.length > suffixes[i].length + 4) {
                            return raw.slice(0, raw.length - suffixes[i].length).trim();
                        }
                    }
                }
                return raw.trim();
            }

            var h1 = document.querySelector('article h1, main h1, h1.post-title, h1.entry-title, .crayons-article__header__meta h1, h1');
            var title = (h1 ? h1.textContent.trim() : '') ||
                ld.title ||
                getMeta(['meta[property="og:title"]', 'meta[name="twitter:title"]', 'meta[name="title"]']) ||
                cleanDocTitle(document.title);

            function findDomAuthor() {
                var sels = [
                    'a[rel="author"]',
                    '[rel="author"]',
                    '[itemprop="author"] [itemprop="name"]',
                    '[itemprop="author"]',
                    '.byline-names .pencraft',
                    '.author-name',
                    '.post-author',
                    '.entry-author-name',
                    '[data-testid="authorName"]'
                ];
                for (var i = 0; i < sels.length; i++) {
                    var el = document.querySelector(sels[i]);
                    if (el) {
                        var txt = (el.textContent || '').replace(/\s+/g, ' ').trim();
                        if (txt && txt.length >= 2 && txt.length <= 70) return txt;
                    }
                }
                return '';
            }

            var author = ld.author ||
                getMeta(['meta[name="author"]', 'meta[property="article:author"]', 'meta[name="parsely-author"]', 'meta[name="byl"]', 'meta[name="twitter:creator"]']) ||
                findDomAuthor() ||
                siteName;
            if (author && author.indexOf('http') === 0) {
                author = findDomAuthor() || siteName || '';
            }

            var coverUrl = getMeta([
                'meta[property="og:image"]',
                'meta[property="og:image:secure_url"]',
                'meta[name="twitter:image"]',
                'meta[name="twitter:image:src"]'
            ]) || ld.image || '';
            coverUrl = resolveUrl(coverUrl);
            if (coverUrl.indexOf('miro.medium.com') !== -1 && coverUrl.indexOf('/format:webp/') !== -1) {
                coverUrl = coverUrl.replace('/format:webp/', '/');
            }

            function paragraphTextLength(el) {
                if (!el) return 0;
                var total = 0;
                el.querySelectorAll('p').forEach(function(p) {
                    total += (p.textContent || '').trim().length;
                });
                return total;
            }

            function selectArticleRoot() {
                var host = (location.hostname || '').toLowerCase();
                if (host.indexOf('medium.com') !== -1) {
                    var medArticle = document.querySelector('article');
                    if (medArticle && paragraphTextLength(medArticle) >= 120) return medArticle;
                }

                // Known long-form publishing platforms
                var knownSelectors = [
                    '.available-content .body.markup',
                    '.body.markup',
                    '#article-body',
                    '.crayons-article__body',
                    '.post-content',
                    '.entry-content',
                    '.article-content',
                    '[itemprop="articleBody"]'
                ];
                for (var k = 0; k < knownSelectors.length; k++) {
                    var known = document.querySelector(knownSelectors[k]);
                    if (known && paragraphTextLength(known) >= 200) return known;
                }

                // Readability-inspired container scoring
                var negativeRe = /comment|meta|footer|header|sidebar|widget|nav|menu|promo|share|social|related|recommend|signup|subscribe|newsletter|cookie|banner|popup|modal|ads?|sponsor/i;
                var positiveRe = /article|post|entry|content|story|markdown|prose|body|text|blog|reader/i;

                var bestEl = null;
                var bestScore = -1;
                var candidates = document.querySelectorAll('article, main, [role="main"], section, div');
                candidates.forEach(function(el) {
                    var idClass = (el.id || '') + ' ' + (typeof el.className === 'string' ? el.className : '');
                    if (negativeRe.test(idClass) && el.tagName !== 'ARTICLE' && el.tagName !== 'MAIN') return;
                    if (el.closest('nav, header, footer, aside')) return;

                    var pEls = el.querySelectorAll('p');
                    if (pEls.length === 0) return;

                    var pLen = 0;
                    var goodParas = 0;
                    var commas = 0;
                    pEls.forEach(function(p) {
                        var t = (p.textContent || '').trim();
                        if (t.length >= 25) {
                            pLen += t.length;
                            goodParas++;
                            commas += (t.match(/[,،]/g) || []).length;
                        }
                    });
                    if (pLen < 180) return;

                    var extraLen = 0;
                    el.querySelectorAll('pre, blockquote').forEach(function(b) {
                        extraLen += Math.min((b.textContent || '').trim().length, 600);
                    });

                    var totalTextLen = (el.textContent || '').trim().length || 1;
                    var linkTextLen = 0;
                    el.querySelectorAll('a').forEach(function(a) {
                        linkTextLen += (a.textContent || '').trim().length;
                    });
                    var linkDensity = Math.min(linkTextLen / totalTextLen, 1);
                    if (linkDensity > 0.55) return;

                    var score = (pLen / 20) + (extraLen / 40) + (goodParas * 6) + (commas * 1.5);
                    if (el.tagName === 'ARTICLE' || el.tagName === 'MAIN' || el.getAttribute('role') === 'main') {
                        score += 35;
                    }
                    if (positiveRe.test(idClass)) score += 20;
                    if (negativeRe.test(idClass)) score -= 30;
                    score = score * (1 - linkDensity * 0.8);

                    // Prefer tighter container over full-page wrapper when scores are close
                    var depthPenalty = totalTextLen > (pLen + extraLen) * 3.5 ? 0.85 : 1.0;
                    score = score * depthPenalty;

                    if (score > bestScore) {
                        bestScore = score;
                        bestEl = el;
                    }
                });

                return bestEl || document.querySelector('article') || document.querySelector('main') || document.body;
            }

            var root = selectArticleRoot();
            if (!root) {
                return JSON.stringify({ title: title, author: author, coverUrl: coverUrl, html: '', wordCount: 0 });
            }

            var clone = root.cloneNode(true);

            // Remove clutter: scripts, navs, buttons, SVGs, share/clap/subscribe/comment blocks
            clone.querySelectorAll(
                'script, style, noscript, nav, footer, aside, button, svg, iframe, form, input, select, textarea, canvas, video, audio, ' +
                '[role="toolbar"], [role="navigation"], [role="complementary"], [role="banner"], [aria-hidden="true"], ' +
                '[data-testid="audioPlayButton"], [data-testid="headerSocialShareButton"], [data-testid="headerBookmarkButton"], ' +
                '.subscription-widget, .subscribe-widget, .newsletter-post-cta, .share-buttons, .social-share, ' +
                '.comments, #comments, .related-posts, .cookie-banner'
            ).forEach(function(el) {
                el.remove();
            });

            // Unwrap <picture> elements so only a clean <img> remains for EPUB
            clone.querySelectorAll('picture').forEach(function(pic) {
                var img = pic.querySelector('img');
                if (img) {
                    if (!img.getAttribute('src')) {
                        var srcEl = pic.querySelector('source[srcset]');
                        if (srcEl) {
                            var firstSrc = (srcEl.getAttribute('srcset') || '').split(',')[0].trim().split(' ')[0];
                            if (firstSrc) img.setAttribute('src', firstSrc);
                        }
                    }
                    if (pic.parentNode) pic.parentNode.replaceChild(img, pic);
                } else {
                    pic.remove();
                }
            });
            clone.querySelectorAll('source').forEach(function(s) { s.remove(); });

            function pickBestImageSrc(img) {
                var candidates = [
                    img.getAttribute('src'),
                    img.getAttribute('data-src'),
                    img.getAttribute('data-lazy-src'),
                    img.getAttribute('data-original'),
                    img.getAttribute('data-actualsrc')
                ];
                var raw = '';
                for (var i = 0; i < candidates.length; i++) {
                    var c = (candidates[i] || '').trim();
                    if (c && c.indexOf('data:') !== 0 && c.indexOf('blob:') !== 0) {
                        raw = c;
                        break;
                    }
                }
                if (!raw) {
                    var srcset = img.getAttribute('srcset') || img.getAttribute('data-srcset') || '';
                    if (srcset) {
                        var parts = srcset.split(',');
                        raw = parts[parts.length - 1].trim().split(/\s+/)[0] || '';
                    }
                }
                if (!raw || raw.indexOf('data:') === 0 || raw.indexOf('blob:') === 0) return '';
                return resolveUrl(raw);
            }

            clone.querySelectorAll('img').forEach(function(img) {
                var resolved = pickBestImageSrc(img);
                if (!resolved) {
                    img.remove();
                    return;
                }
                if (resolved.indexOf('miro.medium.com') !== -1 && resolved.indexOf('/format:webp/') !== -1) {
                    resolved = resolved.replace('/format:webp/', '/');
                }
                img.setAttribute('src', resolved);
            });

            clone.querySelectorAll('a[href]').forEach(function(a) {
                var href = a.getAttribute('href') || '';
                if (href && href.indexOf('#') !== 0 && href.indexOf('mailto:') !== 0 && href.indexOf('javascript:') !== 0) {
                    a.setAttribute('href', resolveUrl(href));
                } else if (href.indexOf('javascript:') === 0) {
                    a.removeAttribute('href');
                }
            });

            // Clean attributes so EPUB/Kindle XHTML renders cleanly
            clone.querySelectorAll('*').forEach(function(el) {
                var attrs = Array.from(el.attributes);
                attrs.forEach(function(attr) {
                    var name = attr.name.toLowerCase();
                    if (
                        name.startsWith('data-') ||
                        name.startsWith('on') ||
                        name === 'style' ||
                        name === 'class' ||
                        name === 'id' ||
                        name === 'srcset' ||
                        name === 'sizes' ||
                        name === 'loading' ||
                        name === 'decoding' ||
                        name === 'fetchpriority' ||
                        name === 'width' ||
                        name === 'height'
                    ) {
                        el.removeAttribute(attr.name);
                    }
                });
            });

            var textContent = (clone.textContent || '').replace(/\s+/g, ' ').trim();
            var wordCount = textContent ? textContent.split(' ').filter(Boolean).length : 0;

            // Serialize as valid XHTML (self-closing void tags, proper UTF-8 characters)
            var xhtml = textContent.length >= 40 ? new XMLSerializer().serializeToString(clone) : '';

            var docDir = (document.documentElement.getAttribute('dir') || document.body.getAttribute('dir') || '').toLowerCase();
            var docLang = (document.documentElement.getAttribute('lang') || '').toLowerCase();
            var isRtl = docDir === 'rtl' || docLang.indexOf('ar') === 0 || docLang.indexOf('he') === 0 || docLang.indexOf('fa') === 0 || docLang.indexOf('ur') === 0;

            return JSON.stringify({
                title: title,
                author: author,
                coverUrl: coverUrl,
                html: xhtml,
                wordCount: wordCount,
                isRtl: isRtl
            });
        })();
    """.trimIndent()

    private val LIST_EXTRACTION_JS = """
        (function() {
            var h1 = document.querySelector('h1');
            var og = document.querySelector('meta[property="og:title"]');
            var listTitle = (h1 ? h1.textContent.trim() : '') || (og ? (og.getAttribute('content') || '').trim() : '');
            if (listTitle.indexOf('List:') === 0) listTitle = listTitle.substring(5).trim();

            var urls = [];
            var seen = {};
            var anchors = document.querySelectorAll('article a[href], main a[href]');
            anchors.forEach(function(a) {
                var href = a.href || '';
                if (!href) return;
                var clean = href.split('?')[0].split('#')[0];
                if (clean.indexOf('/list/') !== -1 || clean.indexOf('/m/signin') !== -1 || clean.indexOf('/plans') !== -1) return;
                // Medium story URLs typically end with a hex ID slug like -a1b2c3d4e5f6 or sit inside an article heading link
                var hasHeading = !!a.querySelector('h1, h2, h3') || /-[0-9a-f]{8,16}$/i.test(clean);
                if (hasHeading && !seen[clean]) {
                    seen[clean] = true;
                    urls.push(clean);
                }
            });
            return JSON.stringify({ listTitle: listTitle, urls: urls });
        })();
    """.trimIndent()
}
