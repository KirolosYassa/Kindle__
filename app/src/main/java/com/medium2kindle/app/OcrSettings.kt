package com.medium2kindle.app

import android.content.Context

data class OcrSettings(
    val visionOcrEnabled: Boolean = false,
    val geminiApiKey: String = "",
    val geminiModel: String = DEFAULT_GEMINI_MODEL,
    val tesseractLangs: String = LANG_ARA_ENG
) {
    fun isVisionConfigured(): Boolean = geminiApiKey.isNotBlank()

    fun useVisionOcr(): Boolean = visionOcrEnabled && isVisionConfigured()

    fun langDisplayName(): String = when (tesseractLangs) {
        LANG_ARA -> "Arabic"
        LANG_ENG -> "English"
        else -> "Arabic + English"
    }

    companion object {
        const val DEFAULT_GEMINI_MODEL = "gemini-3.8-flash"
        const val LANG_ARA_ENG = "ara+eng"
        const val LANG_ARA = "ara"
        const val LANG_ENG = "eng"

        private const val PREFS = "m2k_prefs"
        private const val KEY_VISION_ENABLED = "vision_ocr_enabled"
        private const val KEY_GEMINI_API_KEY = "gemini_api_key"
        private const val KEY_GEMINI_MODEL = "gemini_ocr_model"
        private const val KEY_TESS_LANGS = "tesseract_ocr_langs"

        fun load(context: Context): OcrSettings {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val key = prefs.getString(KEY_GEMINI_API_KEY, "").orEmpty().trim()
            val model = prefs.getString(KEY_GEMINI_MODEL, DEFAULT_GEMINI_MODEL)
                .orEmpty()
                .trim()
                .ifBlank { DEFAULT_GEMINI_MODEL }
            val langs = prefs.getString(KEY_TESS_LANGS, LANG_ARA_ENG)
                .orEmpty()
                .trim()
                .ifBlank { LANG_ARA_ENG }
            val enabled = prefs.getBoolean(KEY_VISION_ENABLED, false) && key.isNotBlank()
            return OcrSettings(
                visionOcrEnabled = enabled,
                geminiApiKey = key,
                geminiModel = model,
                tesseractLangs = langs
            )
        }

        fun saveVisionConfig(
            context: Context,
            apiKey: String,
            model: String,
            enabled: Boolean
        ) {
            val cleanKey = apiKey.trim()
            val cleanModel = model.trim().ifBlank { DEFAULT_GEMINI_MODEL }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_GEMINI_API_KEY, cleanKey)
                .putString(KEY_GEMINI_MODEL, cleanModel)
                .putBoolean(KEY_VISION_ENABLED, enabled && cleanKey.isNotBlank())
                .apply()
        }

        fun setVisionEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_VISION_ENABLED, enabled)
                .apply()
        }

        fun clearVisionKey(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_GEMINI_API_KEY)
                .putBoolean(KEY_VISION_ENABLED, false)
                .apply()
        }

        fun setTesseractLangs(context: Context, langs: String) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_TESS_LANGS, langs)
                .apply()
        }
    }
}
