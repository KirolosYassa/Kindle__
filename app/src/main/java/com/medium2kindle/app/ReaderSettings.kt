package com.medium2kindle.app

import android.content.Context

data class ReaderSettings(
    val fontFamily: String = FONT_SERIF,
    val lineHeight: String = LINE_NORMAL,
    val marginEm: String = MARGIN_NORMAL,
    val textAlign: String = ALIGN_LEFT,
    val includeBodyImages: Boolean = true
) {
    fun cssFontFamily(): String = when (fontFamily) {
        FONT_SANS -> "sans-serif"
        else -> "Georgia, serif"
    }

    fun summaryLabel(): String {
        val fontLabel = if (fontFamily == FONT_SANS) "Sans-Serif" else "Serif"
        val imgLabel = if (includeBodyImages) "Images on" else "Text-only"
        return "$fontLabel • ${lineHeight}x • ${marginEm}em • $imgLabel"
    }

    companion object {
        const val FONT_SERIF = "serif"
        const val FONT_SANS = "sans"

        const val LINE_COMPACT = "1.35"
        const val LINE_NORMAL = "1.55"
        const val LINE_RELAXED = "1.8"

        const val MARGIN_NARROW = "0.8"
        const val MARGIN_NORMAL = "1.2"
        const val MARGIN_WIDE = "1.8"

        const val ALIGN_LEFT = "left"
        const val ALIGN_JUSTIFY = "justify"

        private const val PREFS = "m2k_prefs"
        private const val KEY_FONT = "reader_font_family"
        private const val KEY_LINE_HEIGHT = "reader_line_height"
        private const val KEY_MARGIN = "reader_margin_em"
        private const val KEY_TEXT_ALIGN = "reader_text_align"
        private const val KEY_INCLUDE_IMAGES = "reader_include_images"

        fun load(context: Context): ReaderSettings {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return ReaderSettings(
                fontFamily = prefs.getString(KEY_FONT, FONT_SERIF) ?: FONT_SERIF,
                lineHeight = prefs.getString(KEY_LINE_HEIGHT, LINE_NORMAL) ?: LINE_NORMAL,
                marginEm = prefs.getString(KEY_MARGIN, MARGIN_NORMAL) ?: MARGIN_NORMAL,
                textAlign = prefs.getString(KEY_TEXT_ALIGN, ALIGN_LEFT) ?: ALIGN_LEFT,
                includeBodyImages = prefs.getBoolean(KEY_INCLUDE_IMAGES, true)
            )
        }

        fun save(context: Context, settings: ReaderSettings) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_FONT, settings.fontFamily)
                .putString(KEY_LINE_HEIGHT, settings.lineHeight)
                .putString(KEY_MARGIN, settings.marginEm)
                .putString(KEY_TEXT_ALIGN, settings.textAlign)
                .putBoolean(KEY_INCLUDE_IMAGES, settings.includeBodyImages)
                .apply()
        }
    }
}
