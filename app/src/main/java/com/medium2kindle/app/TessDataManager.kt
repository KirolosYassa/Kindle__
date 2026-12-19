package com.medium2kindle.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object TessDataManager {

    private val MODEL_URLS = mapOf(
        "ara" to "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/main/ara.traineddata",
        "eng" to "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/main/eng.traineddata"
    )

    fun getTesseractRootDir(context: Context): File =
        File(context.filesDir, "tesseract").apply { mkdirs() }

    fun getTessdataDir(context: Context): File =
        File(getTesseractRootDir(context), "tessdata").apply { mkdirs() }

    fun areLanguagesAvailable(context: Context, langsSpec: String): Boolean {
        val dir = getTessdataDir(context)
        return parseLangs(langsSpec).all { lang ->
            val f = File(dir, "$lang.traineddata")
            f.exists() && f.length() > 100_000L
        }
    }

    suspend fun ensureLanguages(
        context: Context,
        langsSpec: String,
        onStatus: suspend (String) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val rootDir = getTesseractRootDir(context)
        val tessDir = getTessdataDir(context)
        val langs = parseLangs(langsSpec)

        for (lang in langs) {
            val target = File(tessDir, "$lang.traineddata")
            if (target.exists() && target.length() > 100_000L) continue

            val downloadUrl = MODEL_URLS[lang]
                ?: throw IOException("Unsupported OCR language: $lang")

            onStatus("Downloading offline $lang OCR model (one-time setup)...")
            val tmp = File(tessDir, "$lang.traineddata.tmp")
            if (tmp.exists()) tmp.delete()

            val conn = (URL(downloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 45000
                instanceFollowRedirects = true
            }
            try {
                if (conn.responseCode !in 200..299) {
                    throw IOException("Failed to download $lang OCR model (HTTP ${conn.responseCode}).")
                }
                conn.inputStream.use { input ->
                    FileOutputStream(tmp).use { output ->
                        input.copyTo(output)
                    }
                }
                if (tmp.length() < 100_000L) {
                    throw IOException("Downloaded $lang OCR model was incomplete.")
                }
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            } finally {
                conn.disconnect()
                if (tmp.exists()) tmp.delete()
            }
        }

        rootDir
    }

    private fun parseLangs(spec: String): List<String> =
        spec.split("+")
            .map { it.trim().lowercase() }
            .filter { it in MODEL_URLS.keys }
            .ifEmpty { listOf("ara", "eng") }
}
