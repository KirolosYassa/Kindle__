package com.medium2kindle.app

import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import java.io.File

class TasksActivity : AppCompatActivity() {

    private enum class Filter {
        ALL, ACTIVE, COMPLETED, FAILED
    }

    private lateinit var summaryText: TextView
    private lateinit var filterAllButton: MaterialButton
    private lateinit var filterActiveButton: MaterialButton
    private lateinit var filterCompletedButton: MaterialButton
    private lateinit var filterFailedButton: MaterialButton
    private lateinit var runQueueButton: MaterialButton
    private lateinit var clearFinishedButton: MaterialButton
    private lateinit var emptyText: TextView
    private lateinit var tasksListContainer: LinearLayout

    private var currentFilter = Filter.ALL
    private var latestTasks: List<ConversionTask> = emptyList()
    private var pendingSafExportFile: File? = null

    private val createDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/epub+zip")
    ) { uri ->
        val source = pendingSafExportFile
        pendingSafExportFile = null
        if (uri != null && source != null) {
            lifecycleScope.launch {
                try {
                    EpubExporter.copyToUri(this@TasksActivity, source, uri)
                    Toast.makeText(this@TasksActivity, "EPUB saved.", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    Toast.makeText(
                        this@TasksActivity,
                        "Export failed: ${e.message ?: "Unable to write file."}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private val taskCallbacks by lazy {
        TaskCardCallbacks(
            onCancel = { task ->
                TaskTrackerStore.cancelTask(this, task.id)
                Toast.makeText(this, "Cancelled \"${task.title}\".", Toast.LENGTH_SHORT).show()
            },
            onRetry = { task ->
                val ok = TaskTrackerStore.retryTask(this, task.id)
                if (ok) {
                    Toast.makeText(this, "Retrying \"${task.title}\"...", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Original source is no longer available to retry.", Toast.LENGTH_SHORT).show()
                }
            },
            onRemove = { task ->
                TaskTrackerStore.removeTask(this, task.id)
            },
            onShare = { task ->
                val file = File(task.outputEpubPath)
                if (file.exists()) {
                    KindleSender.shareEpubChooser(this, file, task.title)
                } else {
                    Toast.makeText(this, "EPUB file not found.", Toast.LENGTH_SHORT).show()
                }
            },
            onSave = { task ->
                exportEpub(File(task.outputEpubPath), task.title)
            }
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_tasks)

        findViewById<MaterialToolbar>(R.id.tasksToolbar).setNavigationOnClickListener {
            finish()
        }

        summaryText = findViewById(R.id.tasksSummaryText)
        filterAllButton = findViewById(R.id.filterAllButton)
        filterActiveButton = findViewById(R.id.filterActiveButton)
        filterCompletedButton = findViewById(R.id.filterCompletedButton)
        filterFailedButton = findViewById(R.id.filterFailedButton)
        runQueueButton = findViewById(R.id.tasksRunQueueButton)
        clearFinishedButton = findViewById(R.id.tasksClearFinishedButton)
        emptyText = findViewById(R.id.tasksEmptyText)
        tasksListContainer = findViewById(R.id.tasksListContainer)

        filterAllButton.setOnClickListener { setFilter(Filter.ALL) }
        filterActiveButton.setOnClickListener { setFilter(Filter.ACTIVE) }
        filterCompletedButton.setOnClickListener { setFilter(Filter.COMPLETED) }
        filterFailedButton.setOnClickListener { setFilter(Filter.FAILED) }

        runQueueButton.setOnClickListener {
            ArticleQueueStore.resetAllFailedToPending(this)
            ArticleQueueStore.getQueue(this).forEach {
                TaskTrackerStore.ensureTaskForQueueItem(this, it)
            }
            SyncScheduler.scheduleQueueProcessing(this)
            Toast.makeText(this, "Processing queue in background...", Toast.LENGTH_SHORT).show()
        }

        clearFinishedButton.setOnClickListener {
            val finishedCount = latestTasks.count { it.isFinished() }
            if (finishedCount == 0) {
                Toast.makeText(this, "No finished tasks to clear.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            MaterialAlertDialogBuilder(this)
                .setTitle("Clear Finished Tasks?")
                .setMessage("Remove $finishedCount completed/failed task record(s)? Active and pending tasks stay untouched.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear") { _, _ ->
                    TaskTrackerStore.clearFinished(this)
                }
                .show()
        }

        updateFilterStyles()

        lifecycleScope.launch {
            TaskTrackerStore.reconcileWithWorkManager(this@TasksActivity)
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                TaskTrackerStore.observeTasks(this@TasksActivity).collect { tasks ->
                    latestTasks = tasks
                    render(tasks)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        TaskTrackerStore.refresh(this)
    }

    private fun setFilter(filter: Filter) {
        currentFilter = filter
        updateFilterStyles()
        render(latestTasks)
    }

    private fun updateFilterStyles() {
        val pairs = listOf(
            Filter.ALL to filterAllButton,
            Filter.ACTIVE to filterActiveButton,
            Filter.COMPLETED to filterCompletedButton,
            Filter.FAILED to filterFailedButton
        )
        pairs.forEach { (filter, btn) ->
            val selected = filter == currentFilter
            if (selected) {
                btn.setBackgroundColor(ContextCompat.getColor(this, R.color.brand_green_soft))
                btn.setTextColor(ContextCompat.getColor(this, R.color.brand_green_text))
                btn.strokeColor = ContextCompat.getColorStateList(this, R.color.brand_green)
            } else {
                btn.setBackgroundColor(ContextCompat.getColor(this, android.R.color.transparent))
                btn.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
                btn.strokeColor = ContextCompat.getColorStateList(this, R.color.divider_subtle)
            }
        }
    }

    private fun render(allTasks: List<ConversionTask>) {
        val runningCount = allTasks.count { it.status == TaskTrackerStore.STATUS_RUNNING }
        val pendingCount = allTasks.count { it.status == TaskTrackerStore.STATUS_PENDING }
        val completedCount = allTasks.count { it.status == TaskTrackerStore.STATUS_COMPLETED }
        val failedCount = allTasks.count {
            it.status == TaskTrackerStore.STATUS_FAILED || it.status == TaskTrackerStore.STATUS_CANCELLED
        }

        val summaryParts = mutableListOf<String>()
        if (runningCount > 0) summaryParts.add("$runningCount converting")
        if (pendingCount > 0) summaryParts.add("$pendingCount pending")
        if (completedCount > 0) summaryParts.add("$completedCount completed")
        if (failedCount > 0) summaryParts.add("$failedCount failed/cancelled")
        summaryText.text = if (summaryParts.isEmpty()) {
            "No active or recorded tasks yet."
        } else {
            summaryParts.joinToString(" • ")
        }

        filterAllButton.text = "All (${allTasks.size})"
        filterActiveButton.text = "Active (${runningCount + pendingCount})"
        filterCompletedButton.text = "Done ($completedCount)"
        filterFailedButton.text = "Failed ($failedCount)"

        val queueCount = ArticleQueueStore.getQueue(this).size
        runQueueButton.visibility = if (queueCount > 0) View.VISIBLE else View.GONE
        clearFinishedButton.isEnabled = (completedCount + failedCount) > 0

        val filtered = when (currentFilter) {
            Filter.ALL -> allTasks
            Filter.ACTIVE -> allTasks.filter { it.isActive() }
            Filter.COMPLETED -> allTasks.filter { it.status == TaskTrackerStore.STATUS_COMPLETED }
            Filter.FAILED -> allTasks.filter {
                it.status == TaskTrackerStore.STATUS_FAILED || it.status == TaskTrackerStore.STATUS_CANCELLED
            }
        }

        if (filtered.isEmpty()) {
            emptyText.visibility = View.VISIBLE
            tasksListContainer.visibility = View.GONE
            tasksListContainer.removeAllViews()
        } else {
            emptyText.visibility = View.GONE
            tasksListContainer.visibility = View.VISIBLE
            TaskCardRenderer.render(
                context = this,
                container = tasksListContainer,
                tasks = filtered,
                callbacks = taskCallbacks,
                useCardElevation = true
            )
        }
    }

    private fun exportEpub(epubFile: File, title: String) {
        if (!epubFile.exists()) {
            Toast.makeText(this, "EPUB file not found.", Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            try {
                when (val res = EpubExporter.exportToDownloads(this@TasksActivity, epubFile, title)) {
                    is ExportResult.Saved -> {
                        Toast.makeText(this@TasksActivity, "Saved to ${res.displayLocation}", Toast.LENGTH_LONG).show()
                    }
                    is ExportResult.NeedsSafPicker -> {
                        pendingSafExportFile = epubFile
                        createDocumentLauncher.launch(res.suggestedFileName)
                    }
                }
            } catch (e: Exception) {
                Toast.makeText(this@TasksActivity, "Export failed: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
