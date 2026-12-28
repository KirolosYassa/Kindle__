package com.medium2kindle.app

import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object BookMetadataDialog {

    fun show(
        activity: AppCompatActivity,
        currentTitle: String,
        currentAuthor: String,
        autoEmailEnabled: Boolean,
        onConfirm: (title: String, author: String, coverUrl: String, sendToKindle: Boolean) -> Unit
    ) {
        val density = activity.resources.displayMetrics.density
        var selectedCoverUrl = ""
        var searchJob: Job? = null
        var previewJob: Job? = null

        val scroll = ScrollView(activity).apply {
            isFillViewport = false
        }
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val padH = (20f * density).toInt()
            val padV = (12f * density).toInt()
            setPadding(padH, padV, padH, padV)
        }
        scroll.addView(root)

        // Search bar row
        val searchLabel = sectionLabel(activity, "SEARCH OFFICIAL BOOK CATALOGS")
        root.addView(searchLabel)

        val searchRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8f * density).toInt()
            }
        }

        val searchInput = styledInput(
            activity,
            density,
            hint = "Book title (Arabic or English)",
            initial = BookMetadataFetcher.cleanBookQuery(currentTitle).ifBlank { currentTitle }
        ).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (8f * density).toInt()
            }
        }

        val searchBtn = MaterialButton(activity).apply {
            text = "Search"
            textSize = 13f
            setBackgroundColor(ContextCompat.getColor(activity, R.color.brand_green))
            setTextColor(0xFFFFFFFF.toInt())
            cornerRadius = (10f * density).toInt()
        }
        searchRow.addView(searchInput)
        searchRow.addView(searchBtn)
        root.addView(searchRow)

        val searchStatus = TextView(activity).apply {
            text = "Searching Goodreads, Apple Books & Open Library..."
            textSize = 12f
            setTextColor(ContextCompat.getColor(activity, R.color.text_secondary))
            setPadding(0, 0, 0, (6f * density).toInt())
        }
        root.addView(searchStatus)

        val resultsContainer = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (12f * density).toInt()
            }
        }
        root.addView(resultsContainer)

        // Cover preview row
        val previewRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBox(
                fillColor = ContextCompat.getColor(activity, R.color.paper_bg),
                strokeColor = ContextCompat.getColor(activity, R.color.divider_subtle),
                strokeWidthPx = (1f * density).toInt(),
                radiusPx = 10f * density
            )
            val p = (10f * density).toInt()
            setPadding(p, p, p, p)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (12f * density).toInt()
            }
        }

        val previewImage = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = roundedBox(
                fillColor = ContextCompat.getColor(activity, R.color.status_neutral_bg),
                strokeColor = ContextCompat.getColor(activity, R.color.divider_subtle),
                strokeWidthPx = (1f * density).toInt(),
                radiusPx = 6f * density
            )
            layoutParams = LinearLayout.LayoutParams(
                (56f * density).toInt(),
                (84f * density).toInt()
            ).apply {
                marginEnd = (12f * density).toInt()
            }
        }

        val previewTextCol = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val previewTitle = TextView(activity).apply {
            text = "No cover image selected"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
        }

        val previewHint = TextView(activity).apply {
            text = "Will generate Medium2Kindle Card Cover fallback."
            textSize = 11.5f
            setTextColor(ContextCompat.getColor(activity, R.color.text_secondary))
            setPadding(0, (2f * density).toInt(), 0, (4f * density).toInt())
        }

        val clearCoverBtn = MaterialButton(
            activity,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = "Clear Cover"
            textSize = 11.5f
            minHeight = 0
            minimumHeight = 0
            strokeWidth = 0
            insetTop = 0
            insetBottom = 0
            setPadding(0, 0, 0, 0)
            visibility = View.GONE
            setTextColor(ContextCompat.getColor(activity, R.color.status_error_text))
        }

        previewTextCol.addView(previewTitle)
        previewTextCol.addView(previewHint)
        previewTextCol.addView(clearCoverBtn)
        previewRow.addView(previewImage)
        previewRow.addView(previewTextCol)
        root.addView(previewRow)

        // Editable Official Title & Author
        root.addView(sectionLabel(activity, "OFFICIAL BOOK TITLE"))
        val titleInput = styledInput(activity, density, hint = "Official book title", initial = currentTitle).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10f * density).toInt()
            }
        }
        root.addView(titleInput)

        root.addView(sectionLabel(activity, "OFFICIAL AUTHOR"))
        val authorInput = styledInput(activity, density, hint = "Author name", initial = currentAuthor)
        root.addView(authorInput)

        fun updateCoverSelection(url: String) {
            selectedCoverUrl = url.trim()
            previewJob?.cancel()
            if (selectedCoverUrl.isBlank()) {
                previewImage.setImageDrawable(null)
                previewTitle.text = "No cover image selected"
                previewHint.text = "Will generate Medium2Kindle Card Cover fallback."
                clearCoverBtn.visibility = View.GONE
            } else {
                previewTitle.text = "Official Full-Bleed Cover selected"
                previewHint.text = "Loading preview..."
                clearCoverBtn.visibility = View.VISIBLE
                previewJob = activity.lifecycleScope.launch {
                    val bytes = withContext(Dispatchers.IO) {
                        EpubBuilder.downloadAsKindleJpeg(selectedCoverUrl)
                    }
                    if (bytes != null) {
                        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        if (bmp != null) {
                            previewImage.setImageBitmap(bmp)
                            previewHint.text = "Full-bleed 800×1200 cover will be applied."
                        } else {
                            previewHint.text = "Preview unavailable; will fallback if download fails."
                        }
                    } else {
                        previewHint.text = "Could not load preview; will fallback if needed."
                    }
                }
            }
        }

        clearCoverBtn.setOnClickListener {
            updateCoverSelection("")
        }

        fun runSearch() {
            val q = searchInput.text?.toString().orEmpty().trim()
            if (q.length < 2) {
                searchStatus.text = "Enter at least 2 characters to search."
                return
            }
            searchJob?.cancel()
            searchStatus.text = "Searching Goodreads, Apple Books & Open Library..."
            resultsContainer.removeAllViews()
            searchJob = activity.lifecycleScope.launch {
                val matches = BookMetadataFetcher.searchCandidates(q, authorInput.text?.toString().orEmpty())
                if (matches.isEmpty()) {
                    searchStatus.text = "No matches found — try a shorter title or edit manually below."
                    return@launch
                }
                val shown = matches.take(5)
                searchStatus.text = "Found ${matches.size} match(es) — tap one to apply:"
                shown.forEachIndexed { idx, match ->
                    val card = MaterialCardView(activity).apply {
                        radius = 10f * density
                        strokeWidth = (1f * density).toInt()
                        strokeColor = ContextCompat.getColor(activity, R.color.divider_subtle)
                        setCardBackgroundColor(ContextCompat.getColor(activity, R.color.card_surface))
                        isClickable = true
                        isFocusable = true
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            if (idx > 0) topMargin = (6f * density).toInt()
                        }
                        setOnClickListener {
                            titleInput.setText(match.title)
                            if (match.author.isNotBlank()) authorInput.setText(match.author)
                            updateCoverSelection(match.coverUrl)
                        }
                    }

                    val row = LinearLayout(activity).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        val ph = (10f * density).toInt()
                        val pv = (8f * density).toInt()
                        setPadding(ph, pv, ph, pv)
                    }

                    val textCol = LinearLayout(activity).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginEnd = (8f * density).toInt()
                        }
                    }

                    val mTitle = TextView(activity).apply {
                        text = match.title
                        textSize = 13f
                        setTypeface(null, Typeface.BOLD)
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
                    }

                    val mSub = TextView(activity).apply {
                        val authorPart = match.author.ifBlank { "Unknown Author" }
                        text = "By $authorPart • ${match.source}"
                        textSize = 11.5f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(ContextCompat.getColor(activity, R.color.text_secondary))
                    }

                    textCol.addView(mTitle)
                    textCol.addView(mSub)

                    val hasCover = match.coverUrl.isNotBlank()
                    val badge = TextView(activity).apply {
                        text = if (hasCover) "Official Cover" else "Text only"
                        textSize = 10.5f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(
                            ContextCompat.getColor(
                                activity,
                                if (hasCover) R.color.brand_green_text else R.color.status_neutral_text
                            )
                        )
                        background = roundedBox(
                            fillColor = ContextCompat.getColor(
                                activity,
                                if (hasCover) R.color.brand_green_soft else R.color.status_neutral_bg
                            ),
                            strokeColor = 0,
                            strokeWidthPx = 0,
                            radiusPx = 6f * density
                        )
                        setPadding((7f * density).toInt(), (3f * density).toInt(), (7f * density).toInt(), (3f * density).toInt())
                    }

                    row.addView(textCol)
                    row.addView(badge)
                    card.addView(row)
                    resultsContainer.addView(card)
                }
            }
        }

        searchBtn.setOnClickListener { runSearch() }

        val positiveLabel = if (autoEmailEnabled) "Apply & Email to Kindle" else "Apply & Open Kindle"
        val dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("Edit Book Title, Author & Cover")
            .setView(scroll)
            .setNegativeButton("Cancel", null)
            .setNeutralButton("Apply Only") { _, _ ->
                val chosenTitle = titleInput.text?.toString().orEmpty().trim().ifBlank { currentTitle }
                val chosenAuthor = authorInput.text?.toString().orEmpty().trim().ifBlank { "Unknown Author" }
                onConfirm(chosenTitle, chosenAuthor, selectedCoverUrl, false)
            }
            .setPositiveButton(positiveLabel) { _, _ ->
                val chosenTitle = titleInput.text?.toString().orEmpty().trim().ifBlank { currentTitle }
                val chosenAuthor = authorInput.text?.toString().orEmpty().trim().ifBlank { "Unknown Author" }
                onConfirm(chosenTitle, chosenAuthor, selectedCoverUrl, true)
            }
            .setOnDismissListener {
                searchJob?.cancel()
                previewJob?.cancel()
            }
            .create()

        dialog.show()
        runSearch()
    }

    private fun sectionLabel(activity: AppCompatActivity, text: String): TextView {
        val density = activity.resources.displayMetrics.density
        return TextView(activity).apply {
            this.text = text
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            letterSpacing = 0.06f
            setTextColor(ContextCompat.getColor(activity, R.color.text_secondary))
            setPadding(0, 0, 0, (4f * density).toInt())
        }
    }

    private fun styledInput(
        activity: AppCompatActivity,
        density: Float,
        hint: String,
        initial: String
    ): EditText {
        return EditText(activity).apply {
            this.hint = hint
            setText(initial)
            textSize = 14f
            setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
            setHintTextColor(ContextCompat.getColor(activity, R.color.text_secondary))
            background = roundedBox(
                fillColor = ContextCompat.getColor(activity, R.color.card_surface),
                strokeColor = ContextCompat.getColor(activity, R.color.input_stroke),
                strokeWidthPx = (1f * density).toInt(),
                radiusPx = 10f * density
            )
            val ph = (12f * density).toInt()
            val pv = (10f * density).toInt()
            setPadding(ph, pv, ph, pv)
            setSingleLine(false)
            maxLines = 2
        }
    }

    private fun roundedBox(
        fillColor: Int,
        strokeColor: Int,
        strokeWidthPx: Int,
        radiusPx: Float
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radiusPx
        setColor(fillColor)
        if (strokeWidthPx > 0) {
            setStroke(strokeWidthPx, strokeColor)
        }
    }
}
