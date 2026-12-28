package com.medium2kindle.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.googlecode.tesseract.android.TessBaseAPI
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.text.Normalizer
import java.util.UUID

data class ConversionProgress(
    val message: String,
    val percent: Int = -1,
    val currentStep: Int = 0,
    val totalSteps: Int = 0
)

object PdfBookProcessor {

    const val MODE_AUTO = "AUTO"
    const val MODE_OFFLINE_OCR = "OFFLINE_OCR"
    const val MODE_VISION_OCR = "VISION_OCR"
    const val MODE_TEXT_ONLY = "TEXT_ONLY"

    suspend fun processPdfToArticle(
        context: Context,
        pdfFile: File,
        bookTitle: String,
        sourceLabel: String,
        mode: String,
        ocrSettings: OcrSettings,
        onProgress: suspend (ConversionProgress) -> Unit
    ): ExtractedArticle = withContext(Dispatchers.IO) {
        if (!pdfFile.exists()) {
            throw IOException("PDF file could not be opened.")
        }

        onProgress(ConversionProgress("Rendering cover preview...", 3))
        val coverFile = renderFirstPageCover(context, pdfFile)
        val coverUri = coverFile?.let { "file://${it.absolutePath}" } ?: ""

        val effectiveMode = when (mode) {
            MODE_OFFLINE_OCR -> MODE_OFFLINE_OCR
            MODE_VISION_OCR -> MODE_VISION_OCR
            MODE_TEXT_ONLY -> MODE_TEXT_ONLY
            else -> {
                onProgress(ConversionProgress("Inspecting PDF text layer...", 5))
                if (hasUsableEmbeddedText(context, pdfFile)) {
                    MODE_TEXT_ONLY
                } else if (ocrSettings.useVisionOcr()) {
                    MODE_VISION_OCR
                } else {
                    MODE_OFFLINE_OCR
                }
            }
        }

        val extractedBodyText = when (effectiveMode) {
            MODE_TEXT_ONLY -> extractEmbeddedText(context, pdfFile, onProgress)
            MODE_VISION_OCR -> {
                try {
                    runGeminiVisionOcr(pdfFile, ocrSettings, onProgress)
                } catch (e: VisionOcrException) {
                    if (mode == MODE_AUTO && e.isRateLimitOrNetwork) {
                        onProgress(
                            ConversionProgress(
                                "Vision OCR unavailable (${e.message}); falling back to offline Tesseract OCR...",
                                10
                            )
                        )
                        runOfflineTesseractOcr(context, pdfFile, ocrSettings.tesseractLangs, onProgress)
                    } else {
                        throw e
                    }
                }
            }
            else -> runOfflineTesseractOcr(context, pdfFile, ocrSettings.tesseractLangs, onProgress)
        }

        if (extractedBodyText.isBlank()) {
            throw IOException("No readable text could be extracted from this PDF.")
        }

        val xhtml = LocalDocumentParser.plainTextToXhtml(extractedBodyText)
        val words = ArticleTextUtils.countWordsFromHtml(xhtml)
        val isRtl = ArticleTextUtils.isPredominantlyRtl(extractedBodyText)

        ExtractedArticle(
            title = bookTitle.ifBlank { pdfFile.nameWithoutExtension },
            author = "PDF Book",
            htmlBody = xhtml,
            sourceUrl = sourceLabel,
            coverUrl = coverUri,
            wordCount = words,
            readingTimeMinutes = ArticleTextUtils.estimateReadingMinutes(words),
            isRtl = isRtl
        )
    }

    private fun hasUsableEmbeddedText(context: Context, pdfFile: File): Boolean {
        return try {
            PDFBoxResourceLoader.init(context.applicationContext)
            PDDocument.load(pdfFile).use { doc ->
                val totalPages = doc.numberOfPages
                if (totalPages <= 0) return false
                val sampleEnd = minOf(totalPages, 5)
                val stripper = PDFTextStripper().apply {
                    startPage = 1
                    endPage = sampleEnd
                }
                val raw = stripper.getText(doc)
                val normalized = Normalizer.normalize(raw, Normalizer.Form.NFKC)
                val letterCount = normalized.count { it.isLetter() }
                val replacementCount = normalized.count { it == '\uFFFD' }
                // Require substantial readable letters per sampled page and low corruption
                letterCount >= sampleEnd * 45 && replacementCount * 10 <= letterCount
            }
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun extractEmbeddedText(
        context: Context,
        pdfFile: File,
        onProgress: suspend (ConversionProgress) -> Unit
    ): String {
        PDFBoxResourceLoader.init(context.applicationContext)
        val sb = StringBuilder()
        PDDocument.load(pdfFile).use { doc ->
            val totalPages = doc.numberOfPages
            val stripper = PDFTextStripper()
            val reportInterval = (totalPages / 25).coerceAtLeast(1)
            for (page in 1..totalPages) {
                currentCoroutineContext().ensureActive()
                if (page == 1 || page % reportInterval == 0 || page == totalPages) {
                    onProgress(
                        ConversionProgress(
                            message = "Extracting PDF text (page $page/$totalPages)...",
                            percent = scalePageProgress(page, totalPages),
                            currentStep = page,
                            totalSteps = totalPages
                        )
                    )
                }
                stripper.startPage = page
                stripper.endPage = page
                val rawPageText = stripper.getText(doc)
                val normalized = Normalizer.normalize(rawPageText, Normalizer.Form.NFKC)
                    .trim()
                if (normalized.isNotBlank()) {
                    sb.append(normalized).append("\n\n")
                }
            }
        }
        return sb.toString()
    }

    private suspend fun runOfflineTesseractOcr(
        context: Context,
        pdfFile: File,
        langsSpec: String,
        onProgress: suspend (ConversionProgress) -> Unit
    ): String {
        val dataRoot = TessDataManager.ensureLanguages(context, langsSpec, onProgress)
        val tess = TessBaseAPI()
        if (!tess.init(dataRoot.absolutePath, langsSpec)) {
            tess.recycle()
            throw IOException("Failed to initialize offline Tesseract OCR ($langsSpec).")
        }

        val sb = StringBuilder()
        try {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val pageCount = renderer.pageCount
                    for (i in 0 until pageCount) {
                        currentCoroutineContext().ensureActive()
                        val pageNum = i + 1
                        onProgress(
                            ConversionProgress(
                                message = "Offline OCR ($langsSpec): page $pageNum/$pageCount...",
                                percent = scalePageProgress(pageNum, pageCount),
                                currentStep = pageNum,
                                totalSteps = pageCount
                            )
                        )
                        val bmp = renderPageBitmap(renderer, i, maxDim = 1800) ?: continue
                        try {
                            tess.setImage(bmp)
                            val recognized = tess.getUTF8Text().orEmpty().trim()
                            if (recognized.isNotBlank()) {
                                sb.append(cleanOcrPageText(recognized)).append("\n\n")
                            }
                        } finally {
                            bmp.recycle()
                        }
                    }
                }
            }
        } finally {
            tess.recycle()
        }
        return sb.toString()
    }

    private suspend fun runGeminiVisionOcr(
        pdfFile: File,
        ocrSettings: OcrSettings,
        onProgress: suspend (ConversionProgress) -> Unit
    ): String {
        if (!ocrSettings.isVisionConfigured()) {
            throw VisionOcrException("Gemini API key is not configured.")
        }

        val sb = StringBuilder()
        val batchSize = 3
        ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                val pageCount = renderer.pageCount
                var idx = 0
                while (idx < pageCount) {
                    currentCoroutineContext().ensureActive()
                    val endIdx = minOf(idx + batchSize, pageCount)
                    onProgress(
                        ConversionProgress(
                            message = "Gemini Vision OCR: pages ${idx + 1}–$endIdx / $pageCount...",
                            percent = scalePageProgress(endIdx, pageCount),
                            currentStep = endIdx,
                            totalSteps = pageCount
                        )
                    )

                    val jpegs = mutableListOf<ByteArray>()
                    for (p in idx until endIdx) {
                        val bmp = renderPageBitmap(renderer, p, maxDim = 1400) ?: continue
                        try {
                            val out = ByteArrayOutputStream()
                            bmp.compress(Bitmap.CompressFormat.JPEG, 82, out)
                            jpegs.add(out.toByteArray())
                        } finally {
                            bmp.recycle()
                        }
                    }

                    if (jpegs.isNotEmpty()) {
                        val transcribed = GeminiVisionOcr.transcribeBatch(
                            pageJpegs = jpegs,
                            apiKey = ocrSettings.geminiApiKey,
                            modelId = ocrSettings.geminiModel
                        )
                        if (transcribed.isNotBlank()) {
                            sb.append(transcribed.trim()).append("\n\n")
                        }
                    }
                    idx = endIdx
                }
            }
        }
        return sb.toString()
    }

    private fun scalePageProgress(done: Int, total: Int): Int {
        if (total <= 0) return 15
        val ratio = (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        return (12 + (ratio * 68f).toInt()).coerceIn(12, 80)
    }

    private fun renderFirstPageCover(context: Context, pdfFile: File): File? {
        return try {
            ParcelFileDescriptor.open(pdfFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    if (renderer.pageCount <= 0) return null
                    val bmp = renderPageBitmap(renderer, 0, maxDim = 900) ?: return null
                    try {
                        val dir = File(context.cacheDir, "pdf_covers").apply { mkdirs() }
                        val outFile = File(dir, "${UUID.randomUUID().toString().take(8)}.jpg")
                        FileOutputStream(outFile).use { out ->
                            bmp.compress(Bitmap.CompressFormat.JPEG, 86, out)
                        }
                        outFile
                    } finally {
                        bmp.recycle()
                    }
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun renderPageBitmap(renderer: PdfRenderer, pageIndex: Int, maxDim: Int): Bitmap? {
        val page = renderer.openPage(pageIndex)
        return try {
            val scale = minOf(
                maxDim.toFloat() / page.width.coerceAtLeast(1),
                maxDim.toFloat() / page.height.coerceAtLeast(1)
            ).coerceIn(1f, 3f)
            val width = (page.width * scale).toInt().coerceAtLeast(1)
            val height = (page.height * scale).toInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            Canvas(bitmap).drawColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bitmap
        } catch (_: Exception) {
            null
        } finally {
            page.close()
        }
    }

    private fun cleanOcrPageText(raw: String): String {
        val rawLines = raw.replace("\r\n", "\n").lines().map { it.trim() }
        val lines = rawLines.filterIndexed { index, line ->
            // Drop isolated page number lines at top or bottom of a page
            val isEdge = index == 0 || index == rawLines.lastIndex
            !(isEdge && Regex("^[0-9\u0660-\u0669]{1,4}$").matches(line))
        }
        return lines.joinToString("\n")
    }
}
