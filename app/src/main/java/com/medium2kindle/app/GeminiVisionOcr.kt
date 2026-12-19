package com.medium2kindle.app

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

class VisionOcrException(message: String, val isRateLimitOrNetwork: Boolean = false) : IOException(message)

object GeminiVisionOcr {

    private const val FALLBACK_MODEL = "gemini-3.5-flash-lite"

    private const val VERBATIM_PROMPT =
        "Transcribe ALL text from these book page images verbatim in the original language (Arabic and/or English). " +
            "Preserve exact wording, spelling, punctuation, headings, and paragraph breaks. " +
            "Output clean plain text (prefix clear chapter/section headings with ## ). " +
            "Do NOT summarize, translate, explain, or add commentary. " +
            "Omit standalone page numbers and repeated running page headers/footers."

    suspend fun transcribeBatch(
        pageJpegs: List<ByteArray>,
        apiKey: String,
        modelId: String
    ): String = withContext(Dispatchers.IO) {
        if (pageJpegs.isEmpty()) return@withContext ""
        if (apiKey.isBlank()) throw VisionOcrException("Gemini API key is missing.")

        var currentModel = modelId.trim().ifBlank { OcrSettings.DEFAULT_GEMINI_MODEL }
        var triedFallback = false
        val backoffMs = longArrayOf(8000L, 16000L, 28000L)

        for (attempt in 0..3) {
            val endpoint =
                "https://generativelanguage.googleapis.com/v1beta/models/$currentModel:generateContent?key=$apiKey"
            val parts = JSONArray().apply {
                put(JSONObject().put("text", VERBATIM_PROMPT))
                pageJpegs.forEach { jpeg ->
                    put(
                        JSONObject().put(
                            "inline_data",
                            JSONObject()
                                .put("mime_type", "image/jpeg")
                                .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP))
                        )
                    )
                }
            }

            val payload = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("parts", parts)))
                .put(
                    "generationConfig",
                    JSONObject()
                        .put("temperature", 0.1)
                        .put("maxOutputTokens", 8192)
                )

            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20000
                readTimeout = 90000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }

            try {
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(payload.toString())
                }

                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)
                    ?.use { it.readText() }
                    .orEmpty()

                if (code in 200..299) {
                    return@withContext extractResponseText(body)
                }

                if (code == 404 && !triedFallback && currentModel != FALLBACK_MODEL) {
                    triedFallback = true
                    currentModel = FALLBACK_MODEL
                    continue
                }

                if ((code == 429 || code == 503) && attempt < backoffMs.size) {
                    delay(backoffMs[attempt])
                    continue
                }

                val errMsg = parseApiError(body).ifBlank { "HTTP $code" }
                throw VisionOcrException(
                    "Gemini Vision OCR error ($errMsg)",
                    isRateLimitOrNetwork = (code == 429 || code >= 500)
                )
            } catch (e: VisionOcrException) {
                throw e
            } catch (e: IOException) {
                if (attempt < backoffMs.size) {
                    delay(backoffMs[attempt])
                    continue
                }
                throw VisionOcrException(
                    "Network error calling Gemini Vision OCR: ${e.message}",
                    isRateLimitOrNetwork = true
                )
            } finally {
                conn.disconnect()
            }
        }

        throw VisionOcrException("Gemini Vision OCR rate limit exceeded.", isRateLimitOrNetwork = true)
    }

    private fun extractResponseText(jsonText: String): String {
        val root = JSONObject(jsonText)
        val candidates = root.optJSONArray("candidates") ?: return ""
        if (candidates.length() == 0) return ""
        val content = candidates.optJSONObject(0)?.optJSONObject("content") ?: return ""
        val parts = content.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val txt = parts.optJSONObject(i)?.optString("text").orEmpty()
            if (txt.isNotBlank()) {
                if (sb.isNotEmpty()) sb.append("\n\n")
                sb.append(txt.trim())
            }
        }
        return sb.toString()
    }

    private fun parseApiError(jsonText: String): String {
        return try {
            JSONObject(jsonText).optJSONObject("error")?.optString("message").orEmpty()
        } catch (_: Exception) {
            ""
        }
    }
}
