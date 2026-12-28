package com.medium2kindle.app

import android.graphics.Typeface
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.launch

class WatchedCollectionsActivity : AppCompatActivity() {

    private lateinit var intervalGroup: RadioGroup
    private lateinit var lastSyncText: TextView
    private lateinit var syncNowButton: MaterialButton
    private lateinit var collectionNameInput: TextInputEditText
    private lateinit var collectionUrlInput: TextInputEditText
    private lateinit var collectionsContainer: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_watched_collections)

        findViewById<MaterialToolbar>(R.id.collectionsToolbar).setNavigationOnClickListener {
            finish()
        }

        intervalGroup = findViewById(R.id.intervalGroup)
        lastSyncText = findViewById(R.id.lastSyncText)
        syncNowButton = findViewById(R.id.syncNowButton)
        collectionNameInput = findViewById(R.id.collectionNameInput)
        collectionUrlInput = findViewById(R.id.collectionUrlInput)
        collectionsContainer = findViewById(R.id.collectionsContainer)

        when (CollectionStore.getIntervalHours(this)) {
            8L -> intervalGroup.check(R.id.interval8h)
            12L -> intervalGroup.check(R.id.interval12h)
            else -> intervalGroup.check(R.id.interval4h)
        }

        intervalGroup.setOnCheckedChangeListener { _, checkedId ->
            val hours = when (checkedId) {
                R.id.interval8h -> 8L
                R.id.interval12h -> 12L
                else -> 4L
            }
            CollectionStore.setIntervalHours(this, hours)
            SyncScheduler.reschedule(this)
            Toast.makeText(this, "Sync interval set to every ${hours}h.", Toast.LENGTH_SHORT).show()
        }

        syncNowButton.setOnClickListener {
            if (CollectionStore.getCollections(this).isEmpty()) {
                Toast.makeText(this, "Add at least one Medium collection first.", Toast.LENGTH_SHORT).show()
            } else {
                SyncScheduler.triggerNow(this)
                Toast.makeText(this, "Checking collection articles in background...", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<MaterialButton>(R.id.addCollectionButton).setOnClickListener {
            val url = collectionUrlInput.text?.toString().orEmpty().trim()
            val name = collectionNameInput.text?.toString().orEmpty().trim()
            if (!url.startsWith("http")) {
                Toast.makeText(this, "Enter a valid Medium List URL.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            CollectionStore.addCollection(this, name, url)
            SyncScheduler.reschedule(this)
            SyncScheduler.triggerNow(this)
            collectionNameInput.setText("")
            collectionUrlInput.setText("")
            renderCollections()
            Toast.makeText(this, "Collection added — syncing now!", Toast.LENGTH_SHORT).show()
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                TaskTrackerStore.observeTasks(this@WatchedCollectionsActivity).collect { tasks ->
                    updateSyncHeaderFromTasks(tasks)
                    renderCollections()
                }
            }
        }

        renderCollections()
    }

    override fun onResume() {
        super.onResume()
        TaskTrackerStore.refresh(this)
        updateSyncHeaderFromTasks(TaskTrackerStore.getTasks(this))
        renderCollections()
    }

    private fun updateSyncHeaderFromTasks(tasks: List<ConversionTask>) {
        val activeSync = tasks.firstOrNull {
            it.kind == TaskTrackerStore.KIND_COLLECTION && it.isActive()
        }
        if (activeSync != null) {
            lastSyncText.text = activeSync.stage.ifBlank { "Syncing collections..." }
            lastSyncText.setTextColor(ContextCompat.getColor(this, R.color.brand_green_text))
            syncNowButton.isEnabled = false
            syncNowButton.text = "Syncing..."
        } else {
            val status = CollectionStore.getLastSyncStatus(this)
            lastSyncText.text = status
            val isWarn = status.contains("404", ignoreCase = true) ||
                status.contains("error", ignoreCase = true) ||
                status.contains("private", ignoreCase = true) ||
                status.contains("blocked", ignoreCase = true) ||
                status.contains("Found 0", ignoreCase = true)
            lastSyncText.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (isWarn) R.color.status_error_text else R.color.text_secondary
                )
            )
            syncNowButton.isEnabled = true
            syncNowButton.text = "Sync Collections Now"
        }
    }

    private fun renderCollections() {
        collectionsContainer.removeAllViews()

        val list = CollectionStore.getCollections(this)
        if (list.isEmpty()) {
            val empty = TextView(this).apply {
                text = "No collections watched yet."
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                textSize = 14f
            }
            collectionsContainer.addView(empty)
            return
        }

        val sentUrls = CollectionStore.getSentUrls(this)
        val queueByKey = ArticleQueueStore.getQueue(this).associateBy {
            CollectionStore.canonicalStoryKey(it.url)
        }
        val density = resources.displayMetrics.density

        list.forEach { col ->
            val card = MaterialCardView(this).apply {
                radius = 14f * density
                strokeWidth = (1f * density).toInt()
                strokeColor = ContextCompat.getColor(context, R.color.divider_subtle)
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.card_surface))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (12f * density).toInt()
                }
            }

            val inner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                val pad = (16f * density).toInt()
                setPadding(pad, pad, pad, pad)
            }

            val titleView = TextView(this).apply {
                text = if (col.name.isNotBlank()) "[${col.name}]" else "No prefix (original title)"
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                textSize = 16f
                setTypeface(null, Typeface.BOLD)
            }

            val urlView = TextView(this).apply {
                text = col.url
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                textSize = 12f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, (3f * density).toInt(), 0, (4f * density).toInt())
            }

            val colStatusText = col.lastStatus.ifBlank { "Not synced yet — tap Sync." }
            val isColWarning = colStatusText.contains("404", ignoreCase = true) ||
                colStatusText.contains("error", ignoreCase = true) ||
                colStatusText.contains("private", ignoreCase = true) ||
                colStatusText.contains("blocked", ignoreCase = true) ||
                colStatusText.contains("Found 0", ignoreCase = true)
            val statusView = TextView(this).apply {
                text = colStatusText
                textSize = 12.5f
                setTextColor(
                    ContextCompat.getColor(
                        context,
                        when {
                            isColWarning -> R.color.status_error_text
                            col.articles.isNotEmpty() -> R.color.brand_green_text
                            else -> R.color.text_secondary
                        }
                    )
                )
                setPadding(0, 0, 0, (10f * density).toInt())
            }

            // Primary action row
            val btnRow1 = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            val syncBtn = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "Sync"
                textSize = 12.5f
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    marginEnd = (6f * density).toInt()
                }
                setOnClickListener {
                    SyncScheduler.triggerNow(this@WatchedCollectionsActivity)
                    Toast.makeText(this@WatchedCollectionsActivity, "Syncing collection...", Toast.LENGTH_SHORT).show()
                }
            }

            val editBtn = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "Edit Prefix"
                textSize = 12.5f
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
                setOnClickListener {
                    val input = android.widget.EditText(this@WatchedCollectionsActivity).apply {
                        setText(col.name)
                        hint = "Leave blank for no prefix"
                    }
                    MaterialAlertDialogBuilder(this@WatchedCollectionsActivity)
                        .setTitle("Edit Collection Prefix")
                        .setMessage("Articles from this list will be prefixed as [Prefix] Title (or leave blank for no prefix):")
                        .setView(input)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Save") { _, _ ->
                            CollectionStore.renameCollection(
                                this@WatchedCollectionsActivity,
                                col.url,
                                input.text.toString()
                            )
                            renderCollections()
                        }
                        .show()
                }
            }

            btnRow1.addView(syncBtn)
            btnRow1.addView(editBtn)

            // Secondary action row
            val btnRow2 = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (2f * density).toInt()
                }
            }

            if (col.articles.isNotEmpty()) {
                val resyncAllBtn = MaterialButton(
                    this,
                    null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle
                ).apply {
                    text = "Re-sync All"
                    textSize = 12.5f
                    setTextColor(ContextCompat.getColor(context, R.color.brand_green_text))
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f
                    ).apply {
                        marginEnd = (6f * density).toInt()
                    }
                    setOnClickListener {
                        MaterialAlertDialogBuilder(this@WatchedCollectionsActivity)
                            .setTitle("Re-send all ${col.articles.size} article(s)?")
                            .setMessage("This clears the \"Sent\" mark for articles in this list and triggers a fresh sync.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Re-sync All") { _, _ ->
                                CollectionStore.unmarkArticlesSent(
                                    this@WatchedCollectionsActivity,
                                    col.articles.map { it.url }
                                )
                                SyncScheduler.triggerNow(this@WatchedCollectionsActivity)
                                Toast.makeText(
                                    this@WatchedCollectionsActivity,
                                    "Re-sync started for all articles.",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            .show()
                    }
                }
                btnRow2.addView(resyncAllBtn)
            }

            val removeBtn = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "Remove"
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(context, R.color.status_error_text))
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
                setOnClickListener {
                    MaterialAlertDialogBuilder(this@WatchedCollectionsActivity)
                        .setTitle("Stop watching \"${col.name.ifBlank { "this collection" }}\"?")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Remove") { _, _ ->
                            CollectionStore.removeCollection(this@WatchedCollectionsActivity, col.url)
                            SyncScheduler.reschedule(this@WatchedCollectionsActivity)
                            renderCollections()
                        }
                        .show()
                }
            }
            btnRow2.addView(removeBtn)

            inner.addView(titleView)
            inner.addView(urlView)
            inner.addView(statusView)
            inner.addView(btnRow1)
            inner.addView(btnRow2)

            // Divider & discovered articles list
            val divider = View(this).apply {
                setBackgroundColor(ContextCompat.getColor(context, R.color.divider_subtle))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (1f * density).toInt().coerceAtLeast(1)
                ).apply {
                    topMargin = (12f * density).toInt()
                    bottomMargin = (10f * density).toInt()
                }
            }
            inner.addView(divider)

            val articlesHeader = TextView(this).apply {
                text = "ARTICLES IN COLLECTION (${col.articles.size})"
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                letterSpacing = 0.06f
                setPadding(0, 0, 0, (6f * density).toInt())
            }
            inner.addView(articlesHeader)

            if (col.articles.isEmpty()) {
                val emptyArticles = TextView(this).apply {
                    text = "No articles loaded yet. Make sure this Medium list is Public (or sign in to Medium in Account Settings), then tap Sync."
                    setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                    textSize = 12.5f
                }
                inner.addView(emptyArticles)
            } else {
                col.articles.forEachIndexed { idx, article ->
                    val storyKey = CollectionStore.canonicalStoryKey(article.url)
                    val queuedItem = queueByKey[storyKey]
                    val isSent = CollectionStore.isArticleSent(this, article.url, sentUrls)
                    val isFailed = queuedItem?.status == ArticleQueueStore.STATUS_FAILED ||
                        (!isSent && queuedItem == null && article.lastError.isNotBlank())
                    val isQueued = queuedItem != null && !isFailed

                    val (badgeLabel, badgeBgRes, badgeTextRes) = when {
                        isSent -> Triple("Sent", R.color.brand_green_soft, R.color.brand_green_text)
                        isQueued -> Triple("Queued", R.color.status_pending_bg, R.color.status_pending_text)
                        isFailed -> Triple("Failed", R.color.status_error_bg, R.color.status_error_text)
                        else -> Triple("Pending", R.color.status_neutral_bg, R.color.status_neutral_text)
                    }

                    val itemContainer = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL
                        setBackgroundColor(ContextCompat.getColor(context, R.color.paper_bg))
                        val hPad = (10f * density).toInt()
                        val vPad = (8f * density).toInt()
                        setPadding(hPad, vPad, hPad, vPad)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            if (idx > 0) topMargin = (6f * density).toInt()
                        }
                    }

                    val topLine = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }

                    val displayTitle = article.title.ifBlank {
                        CollectionStore.deriveArticleTitleFromUrl(article.url)
                    }
                    val aTitleView = TextView(this).apply {
                        text = displayTitle
                        setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                        textSize = 13.5f
                        setTypeface(null, Typeface.BOLD)
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        layoutParams = LinearLayout.LayoutParams(
                            0,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            1f
                        ).apply {
                            marginEnd = (8f * density).toInt()
                        }
                    }

                    val badgeView = TextView(this).apply {
                        text = badgeLabel
                        textSize = 11f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(ContextCompat.getColor(context, badgeTextRes))
                        setBackgroundColor(ContextCompat.getColor(context, badgeBgRes))
                        val bpH = (8f * density).toInt()
                        val bpV = (3f * density).toInt()
                        setPadding(bpH, bpV, bpH, bpV)
                    }

                    topLine.addView(aTitleView)
                    topLine.addView(badgeView)
                    itemContainer.addView(topLine)

                    val bottomLine = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            topMargin = (4f * density).toInt()
                        }
                    }

                    val subText = when {
                        isFailed -> article.lastError.ifBlank { queuedItem?.lastError.orEmpty() }
                        isQueued -> "Waiting in background queue..."
                        article.author.isNotBlank() -> article.author
                        else -> article.url.substringAfter("medium.com/").take(45)
                    }
                    val aSubView = TextView(this).apply {
                        text = subText
                        textSize = 11.5f
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(
                            ContextCompat.getColor(
                                context,
                                if (isFailed) R.color.status_error_text else R.color.text_secondary
                            )
                        )
                        layoutParams = LinearLayout.LayoutParams(
                            0,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            1f
                        ).apply {
                            marginEnd = (8f * density).toInt()
                        }
                    }

                    val sendBtn = MaterialButton(
                        this,
                        null,
                        com.google.android.material.R.attr.materialButtonOutlinedStyle
                    ).apply {
                        text = if (isSent) "Re-send" else "Send"
                        textSize = 11.5f
                        minHeight = 0
                        minimumHeight = 0
                        val padH = (10f * density).toInt()
                        val padV = (4f * density).toInt()
                        setPadding(padH, padV, padH, padV)
                        insetTop = 0
                        insetBottom = 0
                        setTextColor(ContextCompat.getColor(context, R.color.brand_green_text))
                        setOnClickListener {
                            CollectionStore.unmarkArticlesSent(
                                this@WatchedCollectionsActivity,
                                listOf(article.url)
                            )
                            val prefixedHint = if (col.name.isNotBlank()) {
                                "[${col.name}] $displayTitle"
                            } else {
                                displayTitle
                            }
                            val (_, queued) = ArticleQueueStore.enqueueAndGet(
                                this@WatchedCollectionsActivity,
                                QueuedArticle(
                                    url = article.url,
                                    titleHint = prefixedHint,
                                    cachedAuthor = article.author,
                                    collectionPrefix = col.name
                                )
                            )
                            TaskTrackerStore.ensureTaskForQueueItem(this@WatchedCollectionsActivity, queued)
                            SyncScheduler.scheduleQueueProcessing(this@WatchedCollectionsActivity)
                            renderCollections()
                            Toast.makeText(
                                this@WatchedCollectionsActivity,
                                "Queued \"$displayTitle\" for Kindle delivery.",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }

                    bottomLine.addView(aSubView)
                    bottomLine.addView(sendBtn)
                    itemContainer.addView(bottomLine)
                    inner.addView(itemContainer)
                }
            }

            card.addView(inner)
            collectionsContainer.addView(card)
        }
    }
}
