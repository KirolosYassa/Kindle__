package com.medium2kindle.app

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object EpubBuilder {

    fun build(context: Context, article: ExtractedArticle): File {
        val dir = File(context.cacheDir, "epubs").apply { mkdirs() }
        val safeName = article.title
            .replace(Regex("[^a-zA-Z0-9._-]+"), "_")
            .trim('_')
            .take(60)
            .ifBlank { "medium_article" }
        val outFile = File(dir, "$safeName.epub")
        val bookId = "urn:uuid:${UUID.randomUUID()}"

        val escTitle = escapeXml(article.title)
        val escAuthor = escapeXml(article.author)
        val escUrl = escapeXml(article.sourceUrl)
        val xhtmlBody = sanitizeToXhtml(article.htmlBody)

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

            // 3. OEBPS/style.css
            writeTextEntry(
                zip,
                "OEBPS/style.css",
                """
                body {
                  font-family: Georgia, serif;
                  line-height: 1.55;
                  margin: 1.2em;
                  color: #111;
                }
                h1, h2, h3, h4 {
                  font-family: sans-serif;
                  line-height: 1.25;
                  margin-top: 1.2em;
                  margin-bottom: 0.4em;
                }
                .meta {
                  font-family: sans-serif;
                  font-size: 0.9em;
                  color: #555;
                  margin-bottom: 1.5em;
                  border-bottom: 1px solid #ddd;
                  padding-bottom: 0.8em;
                }
                blockquote {
                  border-left: 3px solid #888;
                  margin: 1em 0;
                  padding-left: 1em;
                  font-style: italic;
                }
                pre, code {
                  font-family: monospace;
                  font-size: 0.88em;
                  background: #f4f4f4;
                  padding: 0.15em 0.3em;
                }
                pre {
                  padding: 0.8em;
                  white-space: pre-wrap;
                  word-wrap: break-word;
                }
                img {
                  max-width: 100%;
                  height: auto;
                  display: block;
                  margin: 1em auto;
                }
                """.trimIndent()
            )

            // 4. OEBPS/article.xhtml
            writeTextEntry(
                zip,
                "OEBPS/article.xhtml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE html>
                <html xmlns="http://www.w3.org/1999/xhtml" xml:lang="en" lang="en">
                <head>
                  <meta charset="UTF-8"/>
                  <title>$escTitle</title>
                  <link rel="stylesheet" type="text/css" href="style.css"/>
                </head>
                <body>
                  <div class="meta">
                    <div><strong>$escTitle</strong></div>
                    <div>By $escAuthor</div>
                    <div>Source: $escUrl</div>
                  </div>
                  $xhtmlBody
                </body>
                </html>
                """.trimIndent()
            )

            // 5. OEBPS/nav.xhtml
            writeTextEntry(
                zip,
                "OEBPS/nav.xhtml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE html>
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" lang="en">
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

            // 7. OEBPS/content.opf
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
                    <dc:language>en</dc:language>
                  </metadata>
                  <manifest>
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                    <item id="css" href="style.css" media-type="text/css"/>
                    <item id="article" href="article.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine toc="ncx">
                    <itemref idref="article"/>
                  </spine>
                </package>
                """.trimIndent()
            )
        }

        return outFile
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
        // XMLSerializer outputs valid XHTML; just normalize any stray entities or unclosed void tags
        return rawHtml
            .replace("&nbsp;", "&#160;")
            .replace(Regex("&(?!(?:amp|lt|gt|quot|apos|#\\d+|#x[0-9a-fA-F]+);)"), "&amp;")
            .replace(Regex("<(br|hr|img|meta|link|source|wbr)([^>/]*?)(?<!/)>", RegexOption.IGNORE_CASE), "<$1$2/>")
    }
}
