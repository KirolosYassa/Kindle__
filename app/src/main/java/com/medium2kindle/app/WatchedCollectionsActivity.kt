package com.medium2kindle.app

import android.os.Bundle
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText

class WatchedCollectionsActivity : AppCompatActivity() {

    private lateinit var intervalGroup: RadioGroup
    private lateinit var lastSyncText: TextView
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

        findViewById<MaterialButton>(R.id.syncNowButton).setOnClickListener {
            if (CollectionStore.getCollections(this).isEmpty()) {
                Toast.makeText(this, "Add at least one Medium collection first.", Toast.LENGTH_SHORT).show()
            } else {
                SyncScheduler.triggerNow(this)
                Toast.makeText(this, "Background sync started! Check status in a moment.", Toast.LENGTH_SHORT).show()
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
            collectionNameInput.setText("")
            collectionUrlInput.setText("")
            renderCollections()
            Toast.makeText(this, "Collection added to background sync.", Toast.LENGTH_SHORT).show()
        }

        renderCollections()
    }

    override fun onResume() {
        super.onResume()
        renderCollections()
    }

    private fun renderCollections() {
        lastSyncText.text = CollectionStore.getLastSyncStatus(this)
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
                    bottomMargin = (10f * density).toInt()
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
                setTypeface(null, android.graphics.Typeface.BOLD)
            }

            val urlView = TextView(this).apply {
                text = col.url
                setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
                textSize = 13f
                setPadding(0, (4f * density).toInt(), 0, (10f * density).toInt())
            }

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }

            val editBtn = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "Edit Prefix"
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                ).apply {
                    marginEnd = (8f * density).toInt()
                }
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

            val removeBtn = MaterialButton(
                this,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "Remove"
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

            btnRow.addView(editBtn)
            btnRow.addView(removeBtn)
            inner.addView(titleView)
            inner.addView(urlView)
            inner.addView(btnRow)
            card.addView(inner)
            collectionsContainer.addView(card)
        }
    }
}
