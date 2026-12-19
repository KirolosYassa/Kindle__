package com.medium2kindle.app

import android.util.Xml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.zip.ZipInputStream

object LocalDocumentParser {

    suspend fun parseTextOrMarkdown(
        file: File,
        displayTitle: String,
        sourceLabel: String
    ): ExtractedArticle = withContext(Dispatchers.IO) {
        val rawText = file.readText(Charsets.UTF_8)
        if (rawText.isBlank()) {
            throw IOException("Document is empty.")
        }
        val xhtml = plainTextToXhtml(rawText)
        val words = ArticleTextUtils.countWordsFromHtml(xhtml)
        ExtractedArticle(
            title = displayTitle.ifBlank { file.nameWithoutExtension },
            author = "Local Book",
            htmlBody = xhtml,
            sourceUrl = sourceLabel,
            wordCount = words,
            readingTimeMinutes = ArticleTextUtils.estimateReadingMinutes(words),
            isRtl = ArticleTextUtils.isPredominantlyRtl(rawText)
        )
    }

    suspend fun parseHtml(
        file: File,
        displayTitle: String,
        sourceLabel: String
    ): ExtractedArticle = withContext(Dispatchers.IO) {
        val rawHtml = file.readText(Charsets.UTF_8)
        if (rawHtml.isBlank()) {
            throw IOException("HTML file is empty.")
        }

        val htmlTitle = Regex("<title[^>]*>([\\s\\S]*?)</title>", RegexOption.IGNORE_CASE)
            .find(rawHtml)?.groupValues?.getOrNull(1)?.replace(Regex("<[^>]+>"), "")?.trim().orEmpty()
        val metaAuthor = Regex("<meta\\b[^>]*name=[\"']author[\"'][^>]*content=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
            .find(rawHtml)?.groupValues?.getOrNull(1)?.trim().orEmpty()

        val bodyMatch = Regex("<body[^>]*>([\\s\\S]*?)</body>", RegexOption.IGNORE_CASE).find(rawHtml)
        val bodyContent = (bodyMatch?.groupValues?.getOrNull(1) ?: rawHtml)
            .replace(Regex("<(script|style|noscript|iframe|svg)\\b[^>]*>[\\s\\S]*?</\\1>", RegexOption.IGNORE_CASE), "")
            .trim()

        val isRtl = Regex("<html[^>]*\\bdir=[\"']rtl[\"']", RegexOption.IGNORE_CASE).containsMatchIn(rawHtml) ||
            ArticleTextUtils.isPredominantlyRtl(bodyContent)

        val words = ArticleTextUtils.countWordsFromHtml(bodyContent)
        ExtractedArticle(
            title = htmlTitle.ifBlank { displayTitle.ifBlank { file.nameWithoutExtension } },
            author = metaAuthor.ifBlank { "Local Book" },
            htmlBody = "<div>$bodyContent</div>",
            sourceUrl = sourceLabel,
            wordCount = words,
            readingTimeMinutes = ArticleTextUtils.estimateReadingMinutes(words),
            isRtl = isRtl
        )
    }

    suspend fun parseDocx(
        file: File,
        displayTitle: String,
        sourceLabel: String
    ): ExtractedArticle = withContext(Dispatchers.IO) {
        var documentXmlBytes: ByteArray? = null
        ZipInputStream(FileInputStream(file)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name == "word/document.xml") {
                    documentXmlBytes = zip.readBytes()
                    break
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }

        val xmlBytes = documentXmlBytes
            ?: throw IOException("Invalid DOCX file (missing word/document.xml).")

        val xhtml = parseWordDocumentXml(xmlBytes)
        if (xhtml.isBlank()) {
            throw IOException("DOCX document contains no readable text.")
        }

        val words = ArticleTextUtils.countWordsFromHtml(xhtml)
        ExtractedArticle(
            title = displayTitle.ifBlank { file.nameWithoutExtension },
            author = "Local Book",
            htmlBody = xhtml,
            sourceUrl = sourceLabel,
            wordCount = words,
            readingTimeMinutes = ArticleTextUtils.estimateReadingMinutes(words),
            isRtl = ArticleTextUtils.isPredominantlyRtl(xhtml)
        )
    }

    private fun parseWordDocumentXml(xmlBytes: ByteArray): String {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(xmlBytes.inputStream(), "UTF-8")

        val bodyBuilder = StringBuilder("<div>")
        var inParagraph = false
        var inRun = false
        var bold = false
        var italic = false
        var headingTag = "p"
        var pIsRtl = false
        val paraHtml = StringBuilder()
        val paraPlain = StringBuilder()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "w:p" -> {
                            inParagraph = true
                            headingTag = "p"
                            pIsRtl = false
                            paraHtml.setLength(0)
                            paraPlain.setLength(0)
                        }
                        "w:pStyle" -> if (inParagraph) {
                            val styleVal = parser.getAttributeValue(null, "w:val").orEmpty()
                            headingTag = when {
                                styleVal.equals("Title", true) || styleVal.equals("Heading1", true) -> "h1"
                                styleVal.equals("Heading2", true) || styleVal.equals("Subtitle", true) -> "h2"
                                styleVal.equals("Heading3", true) -> "h3"
                                styleVal.equals("Heading4", true) -> "h4"
                                else -> "p"
                            }
                        }
                        "w:bidi" -> if (inParagraph) {
                            val v = parser.getAttributeValue(null, "w:val")
                            if (v == null || v == "1" || v.equals("true", true)) {
                                pIsRtl = true
                            }
                        }
                        "w:r" -> if (inParagraph) {
                            inRun = true
                            bold = false
                            italic = false
                        }
                        "w:b" -> if (inRun) {
                            val v = parser.getAttributeValue(null, "w:val")
                            bold = v == null || v == "1" || v.equals("true", true)
                        }
                        "w:i" -> if (inRun) {
                            val v = parser.getAttributeValue(null, "w:val")
                            italic = v == null || v == "1" || v.equals("true", true)
                        }
                        "w:br" -> if (inParagraph) {
                            paraHtml.append("<br/>")
                            paraPlain.append(' ')
                        }
                        "w:tab" -> if (inParagraph) {
                            paraHtml.append(" ")
                            paraPlain.append(' ')
                        }
                        "w:t" -> if (inParagraph) {
                            val text = parser.nextText()
                            if (text.isNotEmpty()) {
                                paraPlain.append(text)
                                val esc = escapeXml(text)
                                when {
                                    bold && italic -> paraHtml.append("<strong><em>").append(esc).append("</em></strong>")
                                    bold -> paraHtml.append("<strong>").append(esc).append("</strong>")
                                    italic -> paraHtml.append("<em>").append(esc).append("</em>")
                                    else -> paraHtml.append(esc)
                                }
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "w:r" -> inRun = false
                        "w:p" -> {
                            if (inParagraph && paraPlain.toString().isNotBlank()) {
                                val dirAttr = if (pIsRtl) """ dir="rtl"""" else ""
                                bodyBuilder
                                    .append("<").append(headingTag).append(dirAttr).append(">")
                                    .append(paraHtml)
                                    .append("</").append(headingTag).append(">\n")
                            }
                            inParagraph = false
                        }
                    }
                }
            }
            event = parser.next()
        }
        bodyBuilder.append("</div>")
        return bodyBuilder.toString()
    }

    fun plainTextToXhtml(rawText: String): String {
        val normalized = rawText
            .replace("\r\n", "\n")
            .replace("\r", "\n")
        val blocks = normalized.split(Regex("\n\\s*\n+"))
        val sb = StringBuilder("<div>\n")
        for (block in blocks) {
            val trimmed = block.trim()
            if (trimmed.isBlank()) continue
            when {
                trimmed.startsWith("### ") -> {
                    sb.append("<h3>").append(escapeXml(trimmed.removePrefix("### ").trim())).append("</h3>\n")
                }
                trimmed.startsWith("## ") -> {
                    sb.append("<h2>").append(escapeXml(trimmed.removePrefix("## ").trim())).append("</h2>\n")
                }
                trimmed.startsWith("# ") -> {
                    sb.append("<h1>").append(escapeXml(trimmed.removePrefix("# ").trim())).append("</h1>\n")
                }
                else -> {
                    val joined = trimmed
                        .lines()
                        .joinToString(" ") { it.trim() }
                        .replace(Regex("\\s+"), " ")
                    if (joined.isNotBlank()) {
                        sb.append("<p>").append(escapeXml(joined)).append("</p>\n")
                    }
                }
            }
        }
        sb.append("</div>")
        return sb.toString()
    }

    private fun escapeXml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
