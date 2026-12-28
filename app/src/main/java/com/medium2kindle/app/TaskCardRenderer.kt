package com.medium2kindle.app

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.LinearProgressIndicator

data class TaskCardCallbacks(
    val onCancel: (ConversionTask) -> Unit,
    val onRetry: (ConversionTask) -> Unit,
    val onRemove: (ConversionTask) -> Unit,
    val onShare: (ConversionTask) -> Unit,
    val onSave: (ConversionTask) -> Unit
)

object TaskCardRenderer {

    private class Holder(
        val kindBadge: TextView,
        val titleView: TextView,
        val statusBadge: TextView,
        val subtitleView: TextView,
        val stageView: TextView,
        val progressBar: LinearProgressIndicator,
        val progressMetaView: TextView,
        val timeView: TextView,
        val actionsRow: LinearLayout,
        val primaryBtn: MaterialButton,
        val secondaryBtn: MaterialButton,
        val tertiaryBtn: MaterialButton
    )

    fun render(
        context: Context,
        container: LinearLayout,
        tasks: List<ConversionTask>,
        callbacks: TaskCardCallbacks,
        useCardElevation: Boolean = false
    ) {
        val targetIds = tasks.map { it.id }.toSet()
        val existingById = mutableMapOf<String, View>()

        for (i in container.childCount - 1 downTo 0) {
            val child = container.getChildAt(i)
            val id = child.tag as? String
            if (id != null && id in targetIds) {
                existingById[id] = child
            } else {
                container.removeViewAt(i)
            }
        }

        tasks.forEachIndexed { index, task ->
            val card = existingById[task.id] ?: createCard(context, useCardElevation).also {
                it.tag = task.id
            }
            if (card.parent == null) {
                container.addView(card, index.coerceAtMost(container.childCount))
            } else if (container.getChildAt(index) !== card) {
                container.removeView(card)
                container.addView(card, index.coerceAtMost(container.childCount))
            }
            bindCard(context, card, task, callbacks)
        }
    }

    private fun createCard(context: Context, useCardElevation: Boolean): MaterialCardView {
        val density = context.resources.displayMetrics.density
        val card = MaterialCardView(context).apply {
            radius = 14f * density
            strokeWidth = (1f * density).toInt()
            strokeColor = ContextCompat.getColor(context, R.color.divider_subtle)
            setCardBackgroundColor(
                ContextCompat.getColor(
                    context,
                    if (useCardElevation) R.color.card_surface else R.color.paper_bg
                )
            )
            cardElevation = if (useCardElevation) 1f * density else 0f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (10f * density).toInt()
            }
        }

        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (14f * density).toInt()
            setPadding(pad, pad, pad, pad)
        }

        val topRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val kindBadge = TextView(context).apply {
            textSize = 10.5f
            setTypeface(null, Typeface.BOLD)
            setPadding((7f * density).toInt(), (3f * density).toInt(), (7f * density).toInt(), (3f * density).toInt())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (8f * density).toInt()
            }
        }

        val titleView = TextView(context).apply {
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            textSize = 14.5f
            setTypeface(null, Typeface.BOLD)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = (8f * density).toInt()
            }
        }

        val statusBadge = TextView(context).apply {
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setPadding((8f * density).toInt(), (3f * density).toInt(), (8f * density).toInt(), (3f * density).toInt())
        }

        topRow.addView(kindBadge)
        topRow.addView(titleView)
        topRow.addView(statusBadge)

        val subtitleView = TextView(context).apply {
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, (4f * density).toInt(), 0, 0)
        }

        val stageView = TextView(context).apply {
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            textSize = 12.5f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, (4f * density).toInt(), 0, (8f * density).toInt())
        }

        val progressBar = LinearProgressIndicator(context).apply {
            max = 100
            isIndeterminate = false
            trackThickness = (6f * density).toInt()
            trackCornerRadius = (3f * density).toInt()
            trackColor = ContextCompat.getColor(context, R.color.divider_subtle)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (6f * density).toInt()
            }
        }

        val metaRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (8f * density).toInt())
        }

        val progressMetaView = TextView(context).apply {
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            textSize = 11.5f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val timeView = TextView(context).apply {
            setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
            textSize = 11.5f
        }

        metaRow.addView(progressMetaView)
        metaRow.addView(timeView)

        val actionsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }

        val primaryBtn = createActionButton(context, density, marginEndDp = 6f)
        val secondaryBtn = createActionButton(context, density, marginEndDp = 6f)
        val tertiaryBtn = createActionButton(context, density, marginEndDp = 0f)

        actionsRow.addView(primaryBtn)
        actionsRow.addView(secondaryBtn)
        actionsRow.addView(tertiaryBtn)

        inner.addView(topRow)
        inner.addView(subtitleView)
        inner.addView(stageView)
        inner.addView(progressBar)
        inner.addView(metaRow)
        inner.addView(actionsRow)
        card.addView(inner)

        card.setTag(
            R.id.tag_task_holder,
            Holder(
                kindBadge = kindBadge,
                titleView = titleView,
                statusBadge = statusBadge,
                subtitleView = subtitleView,
                stageView = stageView,
                progressBar = progressBar,
                progressMetaView = progressMetaView,
                timeView = timeView,
                actionsRow = actionsRow,
                primaryBtn = primaryBtn,
                secondaryBtn = secondaryBtn,
                tertiaryBtn = tertiaryBtn
            )
        )
        return card
    }

    private fun createActionButton(
        context: Context,
        density: Float,
        marginEndDp: Float
    ): MaterialButton {
        return MaterialButton(
            context,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            textSize = 12f
            minHeight = (36f * density).toInt()
            minimumHeight = (36f * density).toInt()
            setPadding((10f * density).toInt(), (4f * density).toInt(), (10f * density).toInt(), (4f * density).toInt())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (marginEndDp > 0f) {
                    marginEnd = (marginEndDp * density).toInt()
                }
            }
        }
    }

    private fun bindCard(
        context: Context,
        card: View,
        task: ConversionTask,
        callbacks: TaskCardCallbacks
    ) {
        val h = card.getTag(R.id.tag_task_holder) as? Holder ?: return
        val density = context.resources.displayMetrics.density

        h.kindBadge.text = task.kindLabel()
        val (kindBg, kindFg) = when (task.kind) {
            TaskTrackerStore.KIND_PDF -> R.color.badge_pdf_bg to R.color.badge_pdf_text
            TaskTrackerStore.KIND_BOOK -> R.color.badge_book_bg to R.color.badge_book_text
            TaskTrackerStore.KIND_COLLECTION -> R.color.status_neutral_bg to R.color.status_neutral_text
            else -> R.color.brand_green_soft to R.color.brand_green_text
        }
        h.kindBadge.setTextColor(ContextCompat.getColor(context, kindFg))
        h.kindBadge.background = pillBg(ContextCompat.getColor(context, kindBg), 6f * density)

        h.titleView.text = task.title

        h.statusBadge.text = task.statusLabel()
        val (statusBg, statusFg, barColor) = when (task.status) {
            TaskTrackerStore.STATUS_RUNNING -> Triple(
                R.color.brand_green_soft,
                R.color.brand_green_text,
                R.color.brand_green
            )
            TaskTrackerStore.STATUS_COMPLETED -> Triple(
                R.color.brand_green_soft,
                R.color.brand_green_text,
                R.color.brand_green
            )
            TaskTrackerStore.STATUS_PENDING -> Triple(
                R.color.status_pending_bg,
                R.color.status_pending_text,
                R.color.status_pending_text
            )
            TaskTrackerStore.STATUS_FAILED -> Triple(
                R.color.status_error_bg,
                R.color.status_error_text,
                R.color.status_error_text
            )
            else -> Triple(
                R.color.status_neutral_bg,
                R.color.status_neutral_text,
                R.color.status_neutral_text
            )
        }
        h.statusBadge.setTextColor(ContextCompat.getColor(context, statusFg))
        h.statusBadge.background = pillBg(ContextCompat.getColor(context, statusBg), 8f * density)

        if (task.subtitle.isNotBlank()) {
            h.subtitleView.visibility = View.VISIBLE
            h.subtitleView.text = task.subtitle
        } else {
            h.subtitleView.visibility = View.GONE
        }

        val stageText = when {
            task.status == TaskTrackerStore.STATUS_FAILED && task.errorMessage.isNotBlank() ->
                task.errorMessage
            task.stage.isNotBlank() -> task.stage
            else -> task.statusLabel()
        }
        h.stageView.text = stageText
        h.stageView.setTextColor(
            ContextCompat.getColor(
                context,
                if (task.status == TaskTrackerStore.STATUS_FAILED) R.color.status_error_text else R.color.text_primary
            )
        )

        val targetProgress = when (task.status) {
            TaskTrackerStore.STATUS_COMPLETED -> 100
            else -> task.progress.coerceIn(0, 100)
        }
        h.progressBar.setIndicatorColor(ContextCompat.getColor(context, barColor))
        h.progressBar.setProgressCompat(targetProgress, true)

        h.progressMetaView.text = task.progressSummary()
        h.timeView.text = task.formattedUpdatedTime()

        configureButtons(context, h, task, callbacks)
    }

    private fun configureButtons(
        context: Context,
        h: Holder,
        task: ConversionTask,
        callbacks: TaskCardCallbacks
    ) {
        h.primaryBtn.visibility = View.GONE
        h.secondaryBtn.visibility = View.GONE
        h.tertiaryBtn.visibility = View.GONE

        when {
            task.isActive() -> {
                h.actionsRow.visibility = View.VISIBLE
                h.primaryBtn.visibility = View.VISIBLE
                h.primaryBtn.text = "Cancel"
                h.primaryBtn.setTextColor(ContextCompat.getColor(context, R.color.status_error_text))
                h.primaryBtn.setOnClickListener { callbacks.onCancel(task) }
            }
            task.status == TaskTrackerStore.STATUS_COMPLETED && task.hasOutputEpub() -> {
                h.actionsRow.visibility = View.VISIBLE
                h.primaryBtn.visibility = View.VISIBLE
                h.primaryBtn.text = "Share"
                h.primaryBtn.setTextColor(ContextCompat.getColor(context, R.color.brand_green_text))
                h.primaryBtn.setOnClickListener { callbacks.onShare(task) }

                h.secondaryBtn.visibility = View.VISIBLE
                h.secondaryBtn.text = "Save"
                h.secondaryBtn.setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                h.secondaryBtn.setOnClickListener { callbacks.onSave(task) }

                h.tertiaryBtn.visibility = View.VISIBLE
                h.tertiaryBtn.text = "Remove"
                h.tertiaryBtn.setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                h.tertiaryBtn.setOnClickListener { callbacks.onRemove(task) }
            }
            task.canRetry() -> {
                h.actionsRow.visibility = View.VISIBLE
                h.primaryBtn.visibility = View.VISIBLE
                h.primaryBtn.text = "Retry"
                h.primaryBtn.setTextColor(ContextCompat.getColor(context, R.color.brand_green_text))
                h.primaryBtn.setOnClickListener { callbacks.onRetry(task) }

                h.secondaryBtn.visibility = View.VISIBLE
                h.secondaryBtn.text = "Remove"
                h.secondaryBtn.setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                h.secondaryBtn.setOnClickListener { callbacks.onRemove(task) }
            }
            else -> {
                h.actionsRow.visibility = View.VISIBLE
                h.primaryBtn.visibility = View.VISIBLE
                h.primaryBtn.text = "Remove"
                h.primaryBtn.setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                h.primaryBtn.setOnClickListener { callbacks.onRemove(task) }
            }
        }
    }

    private fun pillBg(color: Int, radiusPx: Float): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = radiusPx
            setColor(color)
        }
}
