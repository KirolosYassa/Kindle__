package com.medium2kindle.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.TextUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object EpubBuilder {

    private data class EmbeddedImage(
        val id: String,
        val href: String,
        val bytes: ByteArray
    )

    suspend fun build(
        context: Context,
        article: ExtractedArticle,
        settings: ReaderSettings = ReaderSettings.load(context)
    ): File = withContext(Dispatchers.IO) {
        val baseDir = File(context.filesDir, "epubs").apply { mkdirs() }
        val entryFolder = File(baseDir, UUID.randomUUID().toString().take(8)).apply { mkdirs() }
        val safeName = article.title
            .replace(Regex("[^\\p{L}\\p{N}._-]+"), "_")
            .trim('_')
            .take(60)
            .ifBlank { "book" }
        val outFile = File(entryFolder, "$safeName.epub")
        val bookId = "urn:uuid:${UUID.randomUUID()}"

        val isRtl = article.isRtl || ArticleTextUtils.isPredominantlyRtl(article.htmlBody)
        val hasArabic = ArticleTextUtils.containsArabic(article.title) ||
            ArticleTextUtils.containsArabic(article.htmlBody)
        val lang = if (hasArabic) "ar" else "en"
        val dirAttr = if (isRtl) """ dir="rtl"""" else ""
        val spineDirAttr = if (isRtl) """ page-progression-direction="rtl"""" else ""

        val readingStats = article.formattedReadingStats()
        val escTitle = escapeXml(article.title)
        val escAuthor = escapeXml(article.author)
        val escStats = escapeXml(readingStats)
        val escUrl = escapeXml(article.sourceUrl)

        val sanitizedBody = sanitizeToXhtml(article.htmlBody)
        val (xhtmlBody, embeddedImages) = if (settings.includeBodyImages) {
            embedRemoteImages(sanitizedBody)
        } else {
            stripBodyImages(sanitizedBody) to emptyList()
        }

        val rawCoverBytes = when {
            article.coverUrl.startsWith("file://") -> {
                val localCover = android.net.Uri.parse(article.coverUrl).path?.let { File(it) }
                localCover?.takeIf { it.exists() }?.readBytes()
            }
            article.coverUrl.startsWith("http://") || article.coverUrl.startsWith("https://") -> {
                downloadAsKindleJpeg(article.coverUrl)
            }
            else -> null
        } ?: embeddedImages.firstOrNull()?.bytes

        val coverBytes = renderCompositeCover(
            thumbnailBytes = rawCoverBytes,
            title = article.title,
            author = article.author,
            readingStats = readingStats,
            isRtl = isRtl || ArticleTextUtils.containsArabic(article.title)
        )

        val coverMeta = """<meta name="cover" content="cover-image"/>"""
        val coverManifestItem = """<item id="cover-image" href="cover.jpg" media-type="image/jpeg" properties="cover-image"/>"""
        val imageManifestItems = embeddedImages.joinToString("\n") { img ->
            """<item id="${img.id}" href="${img.href}" media-type="image/jpeg"/>"""
        }

        ZipOutputStream(FileOutputStream(outFile)).use { zip ->
            // 1. mimetype MUST be first and MUST be STORED (uncompressed)
            val mimeBytes = "application/epub+zip".toByteArray(Charsets.US_ASCII)
            val mimeEntry = ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = mimeBytes.size.toLong()
                compressedSize = mimeBytes.size.toLong()
                crc = CRC32().apply { update(mimeBytes) }.value
            }
            zip.putNextEntry(mimeEntry)
            zip.write(mimeBytes)
            zip.closeEntry()

            // 2. META-INF/container.xml
            writeTextEntry(
                zip,
                "META-INF/container.xml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """.trimIndent()
            )

            // 3. OEBPS/style.css (driven by ReaderSettings + RTL awareness)
            writeTextEntry(
                zip,
                "OEBPS/style.css",
                buildCss(settings, isRtl)
            )

            // 4. OEBPS/article.xhtml
            writeTextEntry(
                zip,
                "OEBPS/article.xhtml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE html>
                <html xmlns="http://www.w3.org/1999/xhtml" xml:lang="$lang" lang="$lang"$dirAttr>
                <head>
                  <meta charset="UTF-8"/>
                  <title>$escTitle</title>
                  <link rel="stylesheet" type="text/css" href="style.css"/>
                </head>
                <body$dirAttr>
                  <div class="meta">
                    <div><strong>$escTitle</strong></div>
                    <div>By $escAuthor</div>
                    <div>$escStats</div>
                    <div>Source: $escUrl</div>
                  </div>
                  $xhtmlBody
                </body>
                </html>
                """.trimIndent()
            )

            // 5. OEBPS/nav.xhtml (includes landmarks bodymatter pointing directly to article.xhtml)
            writeTextEntry(
                zip,
                "OEBPS/nav.xhtml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE html>
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" lang="$lang"$dirAttr>
                <head>
                  <meta charset="UTF-8"/>
                  <title>Table of Contents</title>
                </head>
                <body>
                  <nav epub:type="toc" id="toc">
                    <h1>Contents</h1>
                    <ol>
                      <li><a href="article.xhtml">$escTitle</a></li>
                    </ol>
                  </nav>
                  <nav epub:type="landmarks" id="landmarks">
                    <ol>
                      <li><a epub:type="bodymatter" href="article.xhtml">Start Reading</a></li>
                    </ol>
                  </nav>
                </body>
                </html>
                """.trimIndent()
            )

            // 6. OEBPS/toc.ncx
            writeTextEntry(
                zip,
                "OEBPS/toc.ncx",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
                  <head>
                    <meta name="dtb:uid" content="$bookId"/>
                    <meta name="dtb:depth" content="1"/>
                  </head>
                  <docTitle><text>$escTitle</text></docTitle>
                  <navMap>
                    <navPoint id="navPoint-1" playOrder="1">
                      <navLabel><text>$escTitle</text></navLabel>
                      <content src="article.xhtml"/>
                    </navPoint>
                  </navMap>
                </ncx>
                """.trimIndent()
            )

            // 7. OEBPS/content.opf (includes <guide> text reference so Kindle opens directly to article.xhtml)
            writeTextEntry(
                zip,
                "OEBPS/content.opf",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="BookId">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:identifier id="BookId">$bookId</dc:identifier>
                    <dc:title>$escTitle</dc:title>
                    <dc:creator>$escAuthor</dc:creator>
                    <dc:description>$escStats</dc:description>
                    <dc:language>$lang</dc:language>
                    $coverMeta
                  </metadata>
                  <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="css" href="style.css" media-type="text/css"/>
                    <item id="article" href="article.xhtml" media-type="application/xhtml+xml"/>
                    $coverManifestItem
                    $imageManifestItems
                  </manifest>
                  <spine toc="ncx"$spineDirAttr>
                    <itemref idref="article"/>
                  </spine>
                  <guide>
                    <reference type="text" title="Start" href="article.xhtml"/>
                  </guide>
                </package>
                """.trimIndent()
            )

            // 8. OEBPS/cover.jpg & OEBPS/images/*
            zip.putNextEntry(ZipEntry("OEBPS/cover.jpg"))
            zip.write(coverBytes)
            zip.closeEntry()

            embeddedImages.forEach { img ->
                zip.putNextEntry(ZipEntry("OEBPS/${img.href}"))
                zip.write(img.bytes)
                zip.closeEntry()
            }
        }

        outFile
    }

    private fun buildCss(settings: ReaderSettings, isRtl: Boolean): String {
        val effectiveFont = if (isRtl) {
            if (settings.fontFamily == ReaderSettings.FONT_SANS) "sans-serif" else "serif"
        } else {
            settings.cssFontFamily()
        }
        val effectiveAlign = if (isRtl && settings.textAlign != ReaderSettings.ALIGN_JUSTIFY) {
            "right"
        } else {
            settings.textAlign
        }
        val headingAlign = if (isRtl) "right" else "left"
        val dirRule = if (isRtl) "direction: rtl;" else ""
        val quoteRule = if (isRtl) {
            """
            border-right: 3px solid #888;
            border-left: none;
            padding-right: 1em;
            padding-left: 0;
            """.trimIndent()
        } else {
            """
            border-left: 3px solid #888;
            padding-left: 1em;
            """.trimIndent()
        }

        return """
        body {
          font-family: $effectiveFont;
          line-height: ${settings.lineHeight};
          margin: ${settings.marginEm}em;
          text-align: $effectiveAlign;
          $dirRule
          color: #111;
        }
        h1, h2, h3, h4 {
          font-family: sans-serif;
          line-height: 1.25;
          margin-top: 1.2em;
          margin-bottom: 0.4em;
          text-align: $headingAlign;
        }
        .meta {
          font-family: sans-serif;
          font-size: 0.9em;
          color: #555;
          margin-bottom: 1.5em;
          border-bottom: 1px solid #ddd;
          padding-bottom: 0.8em;
          text-align: $headingAlign;
          word-break: break-word;
        }
        blockquote {
          $quoteRule
          margin: 1em 0;
          font-style: italic;
        }
        pre, code {
          font-family: monospace;
          font-size: 0.88em;
          background: #f4f4f4;
          padding: 0.15em 0.3em;
          direction: ltr;
          text-align: left;
        }
        pre {
          padding: 0.8em;
          white-space: pre-wrap;
          word-wrap: break-word;
        }
        figure {
          margin: 1.1em 0;
          text-align: center;
        }
        figcaption {
          font-family: sans-serif;
          font-size: 0.85em;
          color: #666;
          margin-top: 0.4em;
        }
        table {
          border-collapse: collapse;
          width: 100%;
          margin: 1em 0;
          font-size: 0.9em;
        }
        th, td {
          border: 1px solid #ccc;
          padding: 0.4em 0.6em;
          text-align: $headingAlign;
        }
        img {
          max-width: 100%;
          height: auto;
          display: block;
          margin: 1em auto;
        }
    """.trimIndent()
    }

    internal fun renderFullBleedBookCover(
        rawCoverBytes: ByteArray?,
        title: String,
        author: String,
        subtitleStats: String,
        isRtl: Boolean = false
    ): ByteArray {
        val decoded = rawCoverBytes?.let {
            try {
                BitmapFactory.decodeByteArray(it, 0, it.size)
            } catch (_: Exception) {
                null
            }
        }
        if (decoded == null || decoded.width < 80 || decoded.height < 80) {
            decoded?.recycle()
            return renderCompositeCover(
                thumbnailBytes = null,
                title = title,
                author = author,
                readingStats = subtitleStats,
                isRtl = isRtl
            )
        }

        val width = 800
        val height = 1200
        val canvasBmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBmp)
        canvas.drawColor(Color.parseColor("#141820"))

        val srcRatio = decoded.width.toFloat() / decoded.height.toFloat()
        val dstRatio = width.toFloat() / height.toFloat()
        val filterPaint = Paint(Paint.FILTER_BITMAP_FLAG)

        if (srcRatio in 0.56f..0.78f) {
            // Portrait book cover: edge-to-edge full bleed matching Kindle Store tiles
            val srcRect = if (srcRatio > dstRatio) {
                val cropW = (decoded.height * dstRatio).toInt().coerceAtLeast(1)
                val left = ((decoded.width - cropW) / 2).coerceAtLeast(0)
                Rect(left, 0, (left + cropW).coerceAtMost(decoded.width), decoded.height)
            } else {
                val cropH = (decoded.width / dstRatio).toInt().coerceAtLeast(1)
                val top = ((decoded.height - cropH) / 2).coerceAtLeast(0)
                Rect(0, top, decoded.width, (top + cropH).coerceAtMost(decoded.height))
            }
            canvas.drawBitmap(decoded, srcRect, RectF(0f, 0f, width.toFloat(), height.toFloat()), filterPaint)
        } else {
            // Square / unusual ratio: darkened full-bleed backdrop + uncropped centered book cover
            val bgSrc = if (srcRatio > dstRatio) {
                val cropW = (decoded.height * dstRatio).toInt().coerceAtLeast(1)
                val left = ((decoded.width - cropW) / 2).coerceAtLeast(0)
                Rect(left, 0, (left + cropW).coerceAtMost(decoded.width), decoded.height)
            } else {
                val cropH = (decoded.width / dstRatio).toInt().coerceAtLeast(1)
                val top = ((decoded.height - cropH) / 2).coerceAtLeast(0)
                Rect(0, top, decoded.width, (top + cropH).coerceAtMost(decoded.height))
            }
            val bgPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 65 }
            canvas.drawBitmap(decoded, bgSrc, RectF(0f, 0f, width.toFloat(), height.toFloat()), bgPaint)

            val scale = minOf(width.toFloat() / decoded.width, height.toFloat() / decoded.height)
            val drawW = decoded.width * scale
            val drawH = decoded.height * scale
            val left = (width - drawW) / 2f
            val top = (height - drawH) / 2f
            canvas.drawBitmap(decoded, null, RectF(left, top, left + drawW, top + drawH), filterPaint)
        }

        decoded.recycle()
        val out = ByteArrayOutputStream()
        canvasBmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
        canvasBmp.recycle()
        return out.toByteArray()
    }

    internal fun renderCompositeCover(
        thumbnailBytes: ByteArray?,
        title: String,
        author: String,
        readingStats: String,
        isRtl: Boolean = false
    ): ByteArray {
        val width = 800
        val height = 1200
        val cover = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(cover)

        // Base dark slate background
        canvas.drawColor(Color.parseColor("#181C24"))

        val thumb = thumbnailBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        val hasThumb = thumb != null
        val textTop: Float

        if (thumb != null) {
            val imageHeight = 620
            val dst = RectF(0f, 0f, width.toFloat(), imageHeight.toFloat())
            val srcRatio = thumb.width.toFloat() / thumb.height.toFloat()
            val dstRatio = width.toFloat() / imageHeight.toFloat()

            val srcRect = if (srcRatio > dstRatio) {
                val cropW = (thumb.height * dstRatio).toInt().coerceAtLeast(1)
                val left = ((thumb.width - cropW) / 2).coerceAtLeast(0)
                Rect(left, 0, (left + cropW).coerceAtMost(thumb.width), thumb.height)
            } else {
                val cropH = (thumb.width / dstRatio).toInt().coerceAtLeast(1)
                val top = ((thumb.height - cropH) / 2).coerceAtLeast(0)
                Rect(0, top, thumb.width, (top + cropH).coerceAtMost(thumb.height))
            }

            canvas.drawBitmap(thumb, srcRect, dst, Paint(Paint.FILTER_BITMAP_FLAG))
            thumb.recycle()

            // Green accent divider bar
            val barPaint = Paint().apply { color = Color.parseColor("#1A8917") }
            canvas.drawRect(0f, imageHeight.toFloat(), width.toFloat(), (imageHeight + 10).toFloat(), barPaint)
            textTop = (imageHeight + 48).toFloat()
        } else {
            val barPaint = Paint().apply { color = Color.parseColor("#1A8917") }
            canvas.drawRect(56f, 120f, 176f, 132f, barPaint)
            textTop = 180f
        }

        val padX = 56
        val textWidth = width - padX * 2

        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = if (hasThumb) 44f else 56f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        }
        val titleLayout = StaticLayout.Builder
            .obtain(title, 0, title.length, titlePaint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setTextDirection(
                if (isRtl) TextDirectionHeuristics.ANYRTL_LTR else TextDirectionHeuristics.FIRSTSTRONG_LTR
            )
            .setLineSpacing(6f, 1.0f)
            .setMaxLines(if (hasThumb) 4 else 6)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()

        canvas.save()
        canvas.translate(padX.toFloat(), textTop)
        titleLayout.draw(canvas)
        canvas.restore()

        val statsPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#8CE989")
            textSize = 26f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val statsLayout = StaticLayout.Builder
            .obtain(readingStats, 0, readingStats.length, statsPaint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setMaxLines(1)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()

        val authorPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#C2CAD8")
            textSize = 30f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
        val authorText = "By $author"
        val authorLayout = StaticLayout.Builder
            .obtain(authorText, 0, authorText.length, authorPaint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setMaxLines(2)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()

        val statsTop = (height - 90).toFloat()
        val authorTop = statsTop - authorLayout.height - 14f

        canvas.save()
        canvas.translate(padX.toFloat(), authorTop)
        authorLayout.draw(canvas)
        canvas.restore()

        canvas.save()
        canvas.translate(padX.toFloat(), statsTop)
        statsLayout.draw(canvas)
        canvas.restore()

        val out = ByteArrayOutputStream()
        cover.compress(Bitmap.CompressFormat.JPEG, 88, out)
        cover.recycle()
        return out.toByteArray()
    }

    private fun stripBodyImages(xhtml: String): String {
        return xhtml
            .replace(Regex("<img\\b[^>]*?/?>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("</img>", RegexOption.IGNORE_CASE), "")
    }

    private fun embedRemoteImages(xhtml: String): Pair<String, List<EmbeddedImage>> {
        val images = mutableListOf<EmbeddedImage>()
        val cache = mutableMapOf<String, String>()
        var counter = 0

        val imgRegex = Regex("<img\\b([^>]*?)\\bsrc=[\"']([^\"']+)[\"']([^>]*?)/?>", RegexOption.IGNORE_CASE)
        val rewritten = imgRegex.replace(xhtml) { match ->
            val before = match.groupValues[1]
            val rawUrl = match.groupValues[2].replace("&amp;", "&")
            val after = match.groupValues[3]

            if (!rawUrl.startsWith("http://") && !rawUrl.startsWith("https://")) {
                return@replace ""
            }

            val localHref = cache[rawUrl] ?: run {
                if (images.size >= 35) return@run null
                val jpegBytes = downloadAsKindleJpeg(rawUrl) ?: return@run null
                counter++
                val id = "img_$counter"
                val href = "images/$id.jpg"
                images.add(EmbeddedImage(id = id, href = href, bytes = jpegBytes))
                cache[rawUrl] = href
                href
            }

            if (localHref == null) {
                ""
            } else {
                val cleanBefore = before.trim()
                val cleanAfter = after.trimEnd('/', ' ')
                "<img $cleanBefore src=\"$localHref\" $cleanAfter/>"
                    .replace(Regex("\\s+"), " ")
                    .replace(" />", "/>")
            }
        }

        return rewritten to images
    }

    internal fun downloadAsKindleJpeg(imageUrl: String): ByteArray? {
        return try {
            val conn = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                instanceFollowRedirects = true
                setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                )
            }
            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                return null
            }
            val rawBytes = conn.inputStream.use { it.readBytes() }
            conn.disconnect()
            if (rawBytes.isEmpty()) return null

            val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size) ?: return null
            // Skip tiny 1x1 tracking pixels / micro icons
            if (decoded.width < 16 || decoded.height < 16) {
                decoded.recycle()
                return null
            }

            val maxDim = 1200
            val scaled = if (decoded.width > maxDim || decoded.height > maxDim) {
                val ratio = minOf(maxDim.toFloat() / decoded.width, maxDim.toFloat() / decoded.height)
                Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * ratio).toInt().coerceAtLeast(1),
                    (decoded.height * ratio).toInt().coerceAtLeast(1),
                    true
                ).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
            scaled.recycle()
            out.toByteArray()
        } catch (_: Exception) {
            null
        }
    }

    private fun writeTextEntry(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun escapeXml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun sanitizeToXhtml(rawHtml: String): String {
        // XMLSerializer outputs valid XHTML; normalize comments, control chars, stray entities, and void tags
        return rawHtml
            .replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]"), "")
            .replace(Regex("<!--[\\s\\S]*?-->"), "")
            .replace(Regex("<(script|style|iframe|noscript|svg)\\b[^>]*>[\\s\\S]*?</\\1>", RegexOption.IGNORE_CASE), "")
            .replace("&nbsp;", "&#160;")
            .replace(Regex("&(?!(?:amp|lt|gt|quot|apos|#\\d+|#x[0-9a-fA-F]+);)"), "&amp;")
            .replace(Regex("<(br|hr|img|meta|link|source|wbr)([^>/]*?)(?<!/)>", RegexOption.IGNORE_CASE), "<$1$2/>")
    }
}
