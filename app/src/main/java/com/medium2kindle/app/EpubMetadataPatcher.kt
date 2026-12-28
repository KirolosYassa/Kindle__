package com.medium2kindle.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URLDecoder
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class InspectedEpub(
    val title: String,
    val author: String,
    val firstHeading: String,
    val wordCount: Int,
    val isRtl: Boolean,
    val existingCoverBytes: ByteArray?
)

object EpubMetadataPatcher {

    private const val MAX_EXISTING_COVER_BYTES = 5 * 1024 * 1024
    private const val MAX_CONTENT_SCAN_FILES = 35
    private const val COVER_ITEM_ID = "m2k-cover-image"
    private const val COVER_FILE_NAME = "m2k_cover.jpg"

    suspend fun inspectEpub(epubFile: File, fallbackDisplayName: String): InspectedEpub =
        withContext(Dispatchers.IO) {
            if (!epubFile.exists()) {
                throw IOException("EPUB file not found.")
            }

            ZipFile(epubFile).use { zip ->
                val opfPath = findOpfPath(zip)
                val opfDir = if (opfPath != null && opfPath.contains('/')) {
                    opfPath.substringBeforeLast('/') + "/"
                } else {
                    ""
                }
                val opfXml = opfPath?.let { readEntryText(zip, it) }.orEmpty()

                var opfTitle = extractDcTag(opfXml, "title")
                var opfAuthor = extractDcTag(opfXml, "creator")

                // If both OPF title & author look generic, try splitting "Title - Author" from filename
                if (BookMetadataFetcher.isGenericPlaceholderTitle(opfTitle) &&
                    BookMetadataFetcher.isGenericPlaceholderTitle(opfAuthor)
                ) {
                    val cleanName = fallbackDisplayName
                        .replace(Regex("\\.epub$", RegexOption.IGNORE_CASE), "")
                        .trim()
                    val dashSplit = cleanName.split(Regex("\\s+[-—–]\\s+"), limit = 2)
                    if (dashSplit.size == 2) {
                        opfTitle = dashSplit[0].trim()
                        opfAuthor = dashSplit[1].trim()
                    }
                }

                // Read existing cover image bytes if present
                val coverInfo = findExistingCoverItem(opfXml, opfDir)
                val existingCoverBytes = coverInfo?.zipPath?.let { path ->
                    val entry = findZipEntryIgnoreCase(zip, path)
                    if (entry != null && entry.size in 1..MAX_EXISTING_COVER_BYTES) {
                        try {
                            zip.getInputStream(entry).use { it.readBytes() }
                        } catch (_: Exception) {
                            null
                        }
                    } else {
                        null
                    }
                }

                // Sample XHTML/HTML chapters for word count, RTL detection, and first heading fallback
                var totalWords = 0
                val rtlSample = StringBuilder()
                var firstHeading = ""
                val htmlEntries = zip.entries().asSequence()
                    .filter { !it.isDirectory }
                    .filter { entry ->
                        val lower = entry.name.lowercase()
                        (lower.endsWith(".xhtml") || lower.endsWith(".html") || lower.endsWith(".htm")) &&
                            !lower.endsWith("nav.xhtml") &&
                            !lower.endsWith("toc.xhtml")
                    }
                    .take(MAX_CONTENT_SCAN_FILES)
                    .toList()

                for (entry in htmlEntries) {
                    val html = try {
                        zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
                    } catch (_: Exception) {
                        continue
                    }
                    val body = Regex("<body[^>]*>([\\s\\S]*?)</body>", RegexOption.IGNORE_CASE)
                        .find(html)?.groupValues?.getOrNull(1) ?: html
                    totalWords += ArticleTextUtils.countWordsFromHtml(body)
                    if (rtlSample.length < 2500) {
                        val snippet = body.replace(Regex("<[^>]+>"), " ").take(1200)
                        rtlSample.append(snippet).append(' ')
                    }
                    if (firstHeading.isBlank()) {
                        val hMatch = Regex("<(?:h1|h2|title)[^>]*>([\\s\\S]*?)</(?:h1|h2|title)>", RegexOption.IGNORE_CASE)
                            .findAll(html)
                            .map { stripTagsAndDecode(it.groupValues[1]) }
                            .firstOrNull { !BookMetadataFetcher.isGenericPlaceholderTitle(it) }
                        if (!hMatch.isNullOrBlank()) {
                            firstHeading = hMatch.take(120)
                        }
                    }
                }

                val opfLang = extractDcTag(opfXml, "language").lowercase()
                val isRtl = opfLang.startsWith("ar") ||
                    opfLang.startsWith("he") ||
                    opfLang.startsWith("fa") ||
                    opfLang.startsWith("ur") ||
                    opfXml.contains("page-progression-direction=\"rtl\"", ignoreCase = true) ||
                    ArticleTextUtils.isPredominantlyRtl(rtlSample.toString()) ||
                    ArticleTextUtils.containsArabic(opfTitle)

                InspectedEpub(
                    title = opfTitle,
                    author = opfAuthor,
                    firstHeading = firstHeading,
                    wordCount = totalWords,
                    isRtl = isRtl,
                    existingCoverBytes = existingCoverBytes
                )
            }
        }

    suspend fun patchEpub(
        context: Context,
        sourceEpubFile: File,
        officialTitle: String,
        officialAuthor: String,
        coverJpegBytes: ByteArray,
        isRtlBook: Boolean
    ): File = withContext(Dispatchers.IO) {
        if (!sourceEpubFile.exists()) {
            throw IOException("Source EPUB file does not exist.")
        }

        val cleanTitle = officialTitle.trim().ifBlank { sourceEpubFile.nameWithoutExtension }
        val cleanAuthor = officialAuthor.trim().ifBlank { "Unknown Author" }

        val baseDir = File(context.filesDir, "epubs").apply { mkdirs() }
        val entryFolder = File(baseDir, UUID.randomUUID().toString().take(8)).apply { mkdirs() }
        val safeName = cleanTitle
            .replace(Regex("[^\\p{L}\\p{N}._-]+"), "_")
            .trim('_')
            .take(60)
            .ifBlank { "book" }
        val outFile = File(entryFolder, "$safeName.epub")

        ZipFile(sourceEpubFile).use { zipIn ->
            val opfPath = findOpfPath(zipIn)
            val opfDir = if (opfPath != null && opfPath.contains('/')) {
                opfPath.substringBeforeLast('/') + "/"
            } else {
                ""
            }
            val newCoverZipPath = "$opfDir$COVER_FILE_NAME"
            val originalOpf = opfPath?.let { readEntryText(zipIn, it) }.orEmpty()
            val oldCoverInfo = findExistingCoverItem(originalOpf, opfDir)
            val oldJpegCoverZipPath = oldCoverInfo
                ?.takeIf {
                    val mt = it.mediaType.lowercase()
                    val lowerPath = it.zipPath.lowercase()
                    mt == "image/jpeg" || mt == "image/jpg" || lowerPath.endsWith(".jpg") || lowerPath.endsWith(".jpeg")
                }
                ?.zipPath

            val patchedOpf = if (originalOpf.isNotBlank()) {
                patchOpfXml(
                    rawOpf = originalOpf,
                    officialTitle = cleanTitle,
                    officialAuthor = cleanAuthor,
                    isRtlBook = isRtlBook
                )
            } else {
                ""
            }

            ZipOutputStream(FileOutputStream(outFile)).use { zipOut ->
                // 1. mimetype MUST be the very first entry and MUST use ZipEntry.STORED
                val mimeBytes = "application/epub+zip".toByteArray(Charsets.US_ASCII)
                val mimeEntry = ZipEntry("mimetype").apply {
                    method = ZipEntry.STORED
                    size = mimeBytes.size.toLong()
                    compressedSize = mimeBytes.size.toLong()
                    crc = CRC32().apply { update(mimeBytes) }.value
                }
                zipOut.putNextEntry(mimeEntry)
                zipOut.write(mimeBytes)
                zipOut.closeEntry()

                // 2. Copy every original entry untouched, replacing only OPF metadata, NCX docTitle, and JPEG cover
                val entries = zipIn.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val entryName = entry.name
                    if (entryName == "mimetype" || entryName.equals(newCoverZipPath, ignoreCase = true)) {
                        continue
                    }

                    zipOut.putNextEntry(ZipEntry(entryName))
                    when {
                        entry.isDirectory -> Unit
                        opfPath != null && entryName == opfPath && patchedOpf.isNotBlank() -> {
                            zipOut.write(patchedOpf.toByteArray(Charsets.UTF_8))
                        }
                        entryName.lowercase().endsWith(".ncx") -> {
                            val rawNcx = zipIn.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
                            val updatedNcx = rawNcx.replace(
                                Regex("<docTitle\\b[^>]*>\\s*<text\\b[^>]*>[\\s\\S]*?</text>\\s*</docTitle>", RegexOption.IGNORE_CASE)
                            ) {
                                "<docTitle><text>${escapeXml(cleanTitle)}</text></docTitle>"
                            }
                            zipOut.write(updatedNcx.toByteArray(Charsets.UTF_8))
                        }
                        oldJpegCoverZipPath != null && entryName.equals(oldJpegCoverZipPath, ignoreCase = true) -> {
                            zipOut.write(coverJpegBytes)
                        }
                        else -> {
                            zipIn.getInputStream(entry).use { it.copyTo(zipOut) }
                        }
                    }
                    zipOut.closeEntry()
                }

                // 3. Always write our new 800x1200 official cover JPEG
                zipOut.putNextEntry(ZipEntry(newCoverZipPath))
                zipOut.write(coverJpegBytes)
                zipOut.closeEntry()
            }
        }

        outFile
    }

    internal fun patchOpfXml(
        rawOpf: String,
        officialTitle: String,
        officialAuthor: String,
        isRtlBook: Boolean
    ): String {
        var xml = rawOpf
        val escTitle = escapeXml(officialTitle)
        val escAuthor = escapeXml(officialAuthor)

        val pkgMatch = Regex("<(?:[a-zA-Z0-9_]+:)?package\\b[^>]*>", RegexOption.IGNORE_CASE).find(xml)
        val isEpub3 = pkgMatch?.value?.let {
            Regex("version\\s*=\\s*[\"']3\\.", RegexOption.IGNORE_CASE).containsMatchIn(it)
        } ?: false

        // Detect optional namespace prefix on manifest items (e.g. <opf:item vs <item)
        val opfPrefixMatch = Regex("<([a-zA-Z0-9_]+):manifest\\b", RegexOption.IGNORE_CASE).find(xml)
        val opfPrefix = opfPrefixMatch?.groupValues?.getOrNull(1)?.let { "$it:" } ?: ""
        val itemTag = "${opfPrefix}item"

        // Ensure xmlns:dc is declared on <package or <metadata
        if (!Regex("xmlns:dc\\s*=", RegexOption.IGNORE_CASE).containsMatchIn(xml)) {
            xml = xml.replaceFirst(
                Regex("<((?:[a-zA-Z0-9_]+:)?metadata\\b)([^>]*)>", RegexOption.IGNORE_CASE),
                "<$1$2 xmlns:dc=\"http://purl.org/dc/elements/1.1/\">"
            )
        }

        // Replace first <dc:title> (remove duplicates) or insert right after <metadata...>
        val titleRe = Regex("<dc:title\\b[^>]*>[\\s\\S]*?</dc:title>", RegexOption.IGNORE_CASE)
        if (titleRe.containsMatchIn(xml)) {
            var replaced = false
            xml = titleRe.replace(xml) {
                if (!replaced) {
                    replaced = true
                    "<dc:title>$escTitle</dc:title>"
                } else {
                    ""
                }
            }
        } else {
            var titleInserted = false
            xml = Regex("<((?:[a-zA-Z0-9_]+:)?metadata\\b[^>]*>)", RegexOption.IGNORE_CASE).replace(xml) { match ->
                if (!titleInserted) {
                    titleInserted = true
                    "${match.value}\n    <dc:title>$escTitle</dc:title>"
                } else {
                    match.value
                }
            }
        }

        // Replace first <dc:creator> (remove duplicates) or insert right after <metadata...>
        val creatorRe = Regex("<dc:creator\\b[^>]*>[\\s\\S]*?</dc:creator>", RegexOption.IGNORE_CASE)
        if (creatorRe.containsMatchIn(xml)) {
            var replaced = false
            xml = creatorRe.replace(xml) {
                if (!replaced) {
                    replaced = true
                    "<dc:creator>$escAuthor</dc:creator>"
                } else {
                    ""
                }
            }
        } else {
            var creatorInserted = false
            xml = Regex("<((?:[a-zA-Z0-9_]+:)?metadata\\b[^>]*>)", RegexOption.IGNORE_CASE).replace(xml) { match ->
                if (!creatorInserted) {
                    creatorInserted = true
                    "${match.value}\n    <dc:creator>$escAuthor</dc:creator>"
                } else {
                    match.value
                }
            }
        }

        // Ensure Arabic language & RTL spine direction for Arabic/RTL books
        if (isRtlBook) {
            if (ArticleTextUtils.containsArabic(officialTitle)) {
                val langRe = Regex("<dc:language\\b[^>]*>([\\s\\S]*?)</dc:language>", RegexOption.IGNORE_CASE)
                val langMatch = langRe.find(xml)
                if (langMatch != null) {
                    val existingLang = langMatch.groupValues[1].trim().lowercase()
                    if (existingLang.isBlank() || existingLang.startsWith("en") || existingLang == "und") {
                        xml = langRe.replaceFirst(xml, "<dc:language>ar</dc:language>")
                    }
                } else {
                    xml = xml.replaceFirst(
                        Regex("<((?:[a-zA-Z0-9_]+:)?metadata\\b[^>]*>)", RegexOption.IGNORE_CASE),
                        "$1\n    <dc:language>ar</dc:language>"
                    )
                }
            }
            val spineRe = Regex("<((?:[a-zA-Z0-9_]+:)?spine\\b)([^>]*)>", RegexOption.IGNORE_CASE)
            val spineMatch = spineRe.find(xml)
            if (spineMatch != null && !spineMatch.groupValues[2].contains("page-progression-direction", ignoreCase = true)) {
                var spineUpdated = false
                xml = spineRe.replace(xml) { match ->
                    if (!spineUpdated) {
                        spineUpdated = true
                        "<${match.groupValues[1]}${match.groupValues[2]} page-progression-direction=\"rtl\">"
                    } else {
                        match.value
                    }
                }
            }
        }

        // Replace any existing <meta name="cover" .../> with our cover item reference
        val metaCoverRe = Regex(
            "<(?:[a-zA-Z0-9_]+:)?meta\\b[^>]*\\bname\\s*=\\s*[\"']cover[\"'][^>]*(?:/>|>\\s*</(?:[a-zA-Z0-9_]+:)?meta>)",
            RegexOption.IGNORE_CASE
        )
        xml = metaCoverRe.replace(xml, "")
        var metaInserted = false
        xml = Regex("</(?:[a-zA-Z0-9_]+:)?metadata>", RegexOption.IGNORE_CASE).replace(xml) { match ->
            if (!metaInserted) {
                metaInserted = true
                "    <meta name=\"cover\" content=\"$COVER_ITEM_ID\"/>\n  ${match.value}"
            } else {
                match.value
            }
        }

        // Strip any existing cover-image token from manifest items so EPUB 3 never has duplicate cover-image properties
        val propsRe = Regex("\\s+properties\\s*=\\s*([\"'])([^\"']*)\\1", RegexOption.IGNORE_CASE)
        val itemRe = Regex("<(?:[a-zA-Z0-9_]+:)?item\\b[^>]*>", RegexOption.IGNORE_CASE)
        xml = itemRe.replace(xml) { m ->
            val tag = m.value
            if (tag.contains("id=\"$COVER_ITEM_ID\"", ignoreCase = true) ||
                tag.contains("id='$COVER_ITEM_ID'", ignoreCase = true) ||
                tag.contains("href=\"$COVER_FILE_NAME\"", ignoreCase = true) ||
                tag.contains("href='$COVER_FILE_NAME'", ignoreCase = true)
            ) {
                ""
            } else {
                propsRe.replace(tag) { pm ->
                    val quote = pm.groupValues[1]
                    val tokens = pm.groupValues[2].trim().split(Regex("\\s+")).filter {
                        it.isNotBlank() && !it.equals("cover-image", ignoreCase = true)
                    }
                    if (tokens.isEmpty()) "" else " properties=$quote${tokens.joinToString(" ")}$quote"
                }
            }
        }

        // Insert new cover manifest item before </manifest>
        val coverProps = if (isEpub3) " properties=\"cover-image\"" else ""
        val newItem = "    <$itemTag id=\"$COVER_ITEM_ID\" href=\"$COVER_FILE_NAME\" media-type=\"image/jpeg\"$coverProps/>\n  "
        var manifestInserted = false
        xml = Regex("</(?:[a-zA-Z0-9_]+:)?manifest>", RegexOption.IGNORE_CASE).replace(xml) { match ->
            if (!manifestInserted) {
                manifestInserted = true
                "$newItem${match.value}"
            } else {
                match.value
            }
        }

        return xml
    }

    private data class CoverItemInfo(
        val zipPath: String,
        val mediaType: String
    )

    private fun findExistingCoverItem(opfXml: String, opfDir: String): CoverItemInfo? {
        if (opfXml.isBlank()) return null

        val itemTags = Regex("<(?:[a-zA-Z0-9_]+:)?item\\b[^>]*>", RegexOption.IGNORE_CASE)
            .findAll(opfXml)
            .map { it.value }
            .toList()

        // 1. EPUB 3 properties="...cover-image..."
        val propItem = itemTags.firstOrNull { tag ->
            val props = extractAttr(tag, "properties") ?: ""
            props.split(Regex("\\s+")).any { it.equals("cover-image", ignoreCase = true) }
        }
        if (propItem != null) {
            val href = extractAttr(propItem, "href")
            if (!href.isNullOrBlank()) {
                return CoverItemInfo(
                    zipPath = resolveRelativePath(opfDir, href),
                    mediaType = extractAttr(propItem, "media-type").orEmpty()
                )
            }
        }

        // 2. EPUB 2 <meta name="cover" content="ID"/>
        val metaTag = Regex("<(?:[a-zA-Z0-9_]+:)?meta\\b[^>]*\\bname\\s*=\\s*[\"']cover[\"'][^>]*>", RegexOption.IGNORE_CASE)
            .find(opfXml)?.value
        val coverId = metaTag?.let { extractAttr(it, "content") }
        if (!coverId.isNullOrBlank()) {
            val idItem = itemTags.firstOrNull { tag ->
                extractAttr(tag, "id") == coverId
            }
            if (idItem != null) {
                val href = extractAttr(idItem, "href")
                if (!href.isNullOrBlank()) {
                    return CoverItemInfo(
                        zipPath = resolveRelativePath(opfDir, href),
                        mediaType = extractAttr(idItem, "media-type").orEmpty()
                    )
                }
            }
        }

        return null
    }

    private fun findOpfPath(zip: ZipFile): String? {
        val container = readEntryText(zip, "META-INF/container.xml")
        if (container != null) {
            val match = Regex("full-path\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE).find(container)
            val path = match?.groupValues?.getOrNull(1)?.trim()
            if (!path.isNullOrBlank() && findZipEntryIgnoreCase(zip, path) != null) {
                return findZipEntryIgnoreCase(zip, path)!!.name
            }
        }
        return zip.entries().asSequence()
            .firstOrNull { !it.isDirectory && it.name.lowercase().endsWith(".opf") }
            ?.name
    }

    private fun findZipEntryIgnoreCase(zip: ZipFile, targetPath: String): ZipEntry? {
        zip.getEntry(targetPath)?.let { return it }
        return zip.entries().asSequence()
            .firstOrNull { !it.isDirectory && it.name.equals(targetPath, ignoreCase = true) }
    }

    private fun readEntryText(zip: ZipFile, entryPath: String): String? {
        val entry = findZipEntryIgnoreCase(zip, entryPath) ?: return null
        return try {
            zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveRelativePath(baseDir: String, rawHref: String): String {
        val decoded = try {
            URLDecoder.decode(rawHref.substringBefore('#').substringBefore('?'), "UTF-8")
        } catch (_: Exception) {
            rawHref.substringBefore('#').substringBefore('?')
        }.trim()
        val combined = if (decoded.startsWith("/")) decoded.trimStart('/') else "$baseDir$decoded"
        val parts = mutableListOf<String>()
        for (segment in combined.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
                else -> parts.add(segment)
            }
        }
        return parts.joinToString("/")
    }

    private fun extractDcTag(opfXml: String, tagName: String): String {
        val m = Regex("<dc:$tagName\\b[^>]*>([\\s\\S]*?)</dc:$tagName>", RegexOption.IGNORE_CASE).find(opfXml)
        return m?.groupValues?.getOrNull(1)?.let { stripTagsAndDecode(it) }.orEmpty()
    }

    private fun extractAttr(tag: String, attrName: String): String? {
        val m = Regex("\\b$attrName\\s*=\\s*([\"'])([\\s\\S]*?)\\1", RegexOption.IGNORE_CASE).find(tag)
        return m?.groupValues?.getOrNull(2)?.trim()
    }

    private fun stripTagsAndDecode(raw: String): String {
        return raw
            .replace(Regex("<[^>]+>"), " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&#160;", " ")
            .replace("&nbsp;", " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun escapeXml(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
