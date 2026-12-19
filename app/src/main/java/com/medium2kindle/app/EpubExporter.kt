package com.medium2kindle.app

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

sealed class ExportResult {
    data class Saved(val displayLocation: String, val uri: Uri?) : ExportResult()
    data class NeedsSafPicker(val suggestedFileName: String) : ExportResult()
}

object EpubExporter {

    suspend fun exportToDownloads(
        context: Context,
        epubFile: File,
        preferredTitle: String = ""
    ): ExportResult = withContext(Dispatchers.IO) {
        if (!epubFile.exists()) {
            throw IOException("Cached EPUB file is no longer available on disk.")
        }

        val fileName = buildCleanFileName(preferredTitle, epubFile.name)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/epub+zip")
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    "${Environment.DIRECTORY_DOWNLOADS}/Medium2Kindle"
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }

            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("Could not create file in Downloads/Medium2Kindle.")

            try {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(epubFile).use { input ->
                        input.copyTo(out)
                    }
                } ?: throw IOException("Could not open output stream for Downloads export.")

                val publish = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(uri, publish, null, null)
                ExportResult.Saved("Downloads/Medium2Kindle/$fileName", uri)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        } else {
            val hasPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            if (!hasPerm) {
                return@withContext ExportResult.NeedsSafPicker(fileName)
            }

            @Suppress("DEPRECATION")
            val downloadsRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val targetDir = File(downloadsRoot, "Medium2Kindle").apply { mkdirs() }
            val destFile = uniqueTargetFile(targetDir, fileName)
            FileInputStream(epubFile).use { input ->
                FileOutputStream(destFile).use { out ->
                    input.copyTo(out)
                }
            }
            ExportResult.Saved("Downloads/Medium2Kindle/${destFile.name}", Uri.fromFile(destFile))
        }
    }

    suspend fun copyToUri(context: Context, epubFile: File, destUri: Uri) = withContext(Dispatchers.IO) {
        if (!epubFile.exists()) {
            throw IOException("Cached EPUB file is no longer available on disk.")
        }
        context.contentResolver.openOutputStream(destUri)?.use { out ->
            FileInputStream(epubFile).use { input ->
                input.copyTo(out)
            }
        } ?: throw IOException("Could not open destination file.")
    }

    private fun buildCleanFileName(preferredTitle: String, fallbackName: String): String {
        val base = preferredTitle
            .ifBlank { fallbackName.removeSuffix(".epub") }
            .replace(Regex("[^a-zA-Z0-9._-]+"), "_")
            .trim('_')
            .take(60)
            .ifBlank { "article" }
        return if (base.endsWith(".epub", ignoreCase = true)) base else "$base.epub"
    }

    private fun uniqueTargetFile(dir: File, fileName: String): File {
        var candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val stem = fileName.removeSuffix(".epub")
        var idx = 1
        while (candidate.exists()) {
            candidate = File(dir, "${stem}_$idx.epub")
            idx++
        }
        return candidate
    }
}
