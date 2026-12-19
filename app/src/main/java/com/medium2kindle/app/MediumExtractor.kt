package com.medium2kindle.app

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class ExtractedList(
    val title: String,
    val urls: List<String>
)

data class ExtractedArticle(
    val title: String,
    val author: String,
    val htmlBody: String,
    val sourceUrl: String,
    val coverUrl: String = ""
)

object MediumExtractor {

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
                    userAgentString =
                        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                }

                var settled = false
                webView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean = false

                    override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                        if (settled) return
                        // Scroll through the page so lazy-loaded sections render, then extract
                        view?.evaluateJavascript("window.scrollTo(0, document.body.scrollHeight);", null)
                        mainHandler.postDelayed({
                            if (settled || !cont.isActive) return@postDelayed
                            settled = true
                            webView.evaluateJavascript(EXTRACTION_JS) { rawJson ->
                                if (!cont.isActive) return@evaluateJavascript
                                try {
                                    val parsed = parseJsResult(rawJson, url)
                                    cont.resume(parsed)
                                } catch (e: Exception) {
                                    cont.resumeWithException(e)
                                }
                            }
                        }, 2800L)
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
                    userAgentString =
                        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                }

                var settled = false
                webView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean = false

                    override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                        if (settled) return
                        view?.evaluateJavascript("window.scrollTo(0, document.body.scrollHeight);", null)
                        mainHandler.postDelayed({
                            if (settled || !cont.isActive) return@postDelayed
                            settled = true
                            webView.evaluateJavascript(LIST_EXTRACTION_JS) { rawJson ->
                                if (!cont.isActive) return@evaluateJavascript
                                try {
                                    cont.resume(parseListResult(rawJson))
                                } catch (e: Exception) {
                                    cont.resumeWithException(e)
                                }
                            }
                        }, 2800L)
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
        val title = obj.optString("title").ifBlank { "Medium Article" }
        val author = obj.optString("author").ifBlank { "Medium Author" }
        val html = obj.optString("html")
        val coverUrl = obj.optString("coverUrl")
        if (html.isBlank()) {
            throw IllegalStateException("Article body was empty. Try signing in to Medium in the app.")
        }
        return ExtractedArticle(
            title = title,
            author = author,
            htmlBody = html,
            sourceUrl = sourceUrl,
            coverUrl = coverUrl
        )
    }

    private val EXTRACTION_JS = """
        (function() {
            function getMeta(sel) {
                var el = document.querySelector(sel);
                return el ? (el.getAttribute('content') || el.textContent || '').trim() : '';
            }

            var ldAuthor = '';
            var ldTitle = '';
            document.querySelectorAll('script[type="application/ld+json"]').forEach(function(s) {
                try {
                    var data = JSON.parse(s.textContent);
                    if (data && data.headline && !ldTitle) ldTitle = data.headline;
                    if (data && data.author) {
                        if (typeof data.author === 'string') ldAuthor = data.author;
                        else if (data.author.name) ldAuthor = data.author.name;
                        else if (Array.isArray(data.author) && data.author[0] && data.author[0].name) ldAuthor = data.author[0].name;
                    }
                } catch (e) {}
            });

            var h1 = document.querySelector('article h1') || document.querySelector('h1');
            var title = (h1 ? h1.textContent.trim() : '') || ldTitle || getMeta('meta[property="og:title"]') || document.title || 'Medium Article';
            var author = ldAuthor || getMeta('meta[name="author"]') || (document.querySelector('a[rel="author"]') ? document.querySelector('a[rel="author"]').textContent.trim() : '') || 'Medium Author';
            var coverUrl = getMeta('meta[property="og:image"]') || getMeta('meta[name="twitter:image"]') || '';
            if (coverUrl.indexOf('miro.medium.com') !== -1 && coverUrl.indexOf('/format:webp/') !== -1) {
                coverUrl = coverUrl.replace('/format:webp/', '/');
            }

            var root = document.querySelector('article') || document.querySelector('main') || document.body;
            var clone = root.cloneNode(true);

            // Remove clutter: scripts, navs, buttons, SVGs, share/clap bars
            clone.querySelectorAll('script, style, nav, button, svg, iframe, form, input, [role="toolbar"], [data-testid="audioPlayButton"], [data-testid="headerSocialShareButton"], [data-testid="headerBookmarkButton"]').forEach(function(el) {
                el.remove();
            });

            // Unwrap <picture> elements so only a clean <img> remains for EPUB
            clone.querySelectorAll('picture').forEach(function(pic) {
                var img = pic.querySelector('img');
                if (img && pic.parentNode) {
                    pic.parentNode.replaceChild(img, pic);
                } else {
                    pic.remove();
                }
            });
            clone.querySelectorAll('source').forEach(function(s) { s.remove(); });

            // Clean attributes so EPUB/Kindle XHTML renders cleanly
            clone.querySelectorAll('*').forEach(function(el) {
                var attrs = Array.from(el.attributes);
                attrs.forEach(function(attr) {
                    var name = attr.name.toLowerCase();
                    if (name.startsWith('data-') || name === 'style' || name === 'class' || name === 'srcset' || name === 'sizes' || name === 'loading' || name === 'decoding' || name === 'fetchpriority') {
                        el.removeAttribute(attr.name);
                    }
                });
            });

            clone.querySelectorAll('img').forEach(function(img) {
                var src = img.getAttribute('src') || '';
                if (!src || src.startsWith('data:')) {
                    img.remove();
                    return;
                }
                // Request non-webp / reasonable width from Medium CDN if applicable
                if (src.indexOf('miro.medium.com') !== -1 && src.indexOf('/format:webp/') !== -1) {
                    img.setAttribute('src', src.replace('/format:webp/', '/'));
                }
            });

            // Serialize as valid XHTML (self-closing void tags, proper UTF-8 characters, no broken entities)
            var xhtml = new XMLSerializer().serializeToString(clone);

            return JSON.stringify({
                title: title,
                author: author,
                coverUrl: coverUrl,
                html: xhtml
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
