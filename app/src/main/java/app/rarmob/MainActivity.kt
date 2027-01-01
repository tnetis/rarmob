package app.rarmob

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.DocumentsContract
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import app.rarmob.extract.ArchiveInspection
import app.rarmob.extract.ArchiveListing
import app.rarmob.extract.ArchiveReader
import app.rarmob.extract.ExtractionSummary
import app.rarmob.extract.RawNameUtils
import app.rarmob.extract.SafDestination
import app.rarmob.ui.EntryAdapter
import app.rarmob.util.FormatUtils
import app.rarmob.util.PasswordEncoding
import app.rarmob.util.UriUtils
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity() {

    private lateinit var btnChooseArchive: Button
    private lateinit var btnChooseDestination: Button
    private lateinit var btnReload: Button
    private lateinit var btnExtract: Button
    private lateinit var btnCancel: Button
    private lateinit var tvArchive: TextView
    private lateinit var tvDestination: TextView
    private lateinit var tvStatus: TextView
    private lateinit var etPassword: EditText
    private lateinit var progress: ProgressBar
    private lateinit var lvEntries: ListView
    private lateinit var adapter: EntryAdapter

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cancelRequested = AtomicBoolean(false)

    private var archiveUri: Uri? = null
    private var treeUri: Uri? = null
    private var currentListing: ArchiveListing? = null
    private var rawOutputName: String? = null
    private var extracting = false
    private var lastProgressPost = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        btnChooseArchive = findViewById(R.id.btnChooseArchive)
        btnChooseDestination = findViewById(R.id.btnChooseDestination)
        btnReload = findViewById(R.id.btnReload)
        btnExtract = findViewById(R.id.btnExtract)
        btnCancel = findViewById(R.id.btnCancel)
        tvArchive = findViewById(R.id.tvArchive)
        tvDestination = findViewById(R.id.tvDestination)
        tvStatus = findViewById(R.id.tvStatus)
        etPassword = findViewById(R.id.etPassword)
        progress = findViewById(R.id.progress)
        lvEntries = findViewById(R.id.lvEntries)

        adapter = EntryAdapter(this)
        lvEntries.adapter = adapter

        btnChooseArchive.setOnClickListener { pickArchive() }
        btnChooseDestination.setOnClickListener { pickDestination() }
        btnReload.setOnClickListener { reloadArchive() }
        btnExtract.setOnClickListener { startExtraction() }
        btnCancel.setOnClickListener { requestCancel() }

        savedInstanceState?.getString(STATE_DESTINATION)?.let {
            treeUri = Uri.parse(it)
            updateDestinationLabel()
        }
        savedInstanceState?.getString(STATE_ARCHIVE)?.let {
            archiveUri = Uri.parse(it)
            inspectArchive(it, null)
        }

        updateButtons()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        archiveUri?.let { outState.putString(STATE_ARCHIVE, it.toString()) }
        treeUri?.let { outState.putString(STATE_DESTINATION, it.toString()) }
    }

    override fun onDestroy() {
        if (extracting) cancelRequested.set(true)
        mainHandler.removeCallbacksAndMessages(null)
        executor.shutdown()
        super.onDestroy()
    }

    @Deprecated("Uses the platform activity result API to keep the app AndroidX-free.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQUEST_ARCHIVE -> handleArchivePicked(data)
            REQUEST_DESTINATION -> handleDestinationPicked(data)
        }
    }

    private fun pickArchive() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(
                Intent.EXTRA_MIME_TYPES,
                arrayOf(
                    "application/zip",
                    "application/x-zip-compressed",
                    "application/x-tar",
                    "application/gzip",
                    "application/x-gzip",
                    "application/x-compressed-tar",
                    "application/x-bzip2",
                    "application/x-xz",
                    "application/octet-stream"
                )
            )
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
        startActivityForResult(intent, REQUEST_ARCHIVE)
    }

    private fun pickDestination() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            )
        }
        startActivityForResult(intent, REQUEST_DESTINATION)
    }

    private fun handleArchivePicked(data: Intent?) {
        val uri = data?.data ?: return
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        archiveUri = uri
        currentListing = null
        rawOutputName = null
        adapter.submit(emptyList())
        tvArchive.text = getString(R.string.no_archive_selected)
        tvStatus.text = getString(R.string.loading_archive)
        updateButtons()
        inspectArchive(uri.toString(), null)
    }

    private fun reloadArchive() {
        val uri = archiveUri ?: return
        val passwordBytes = takePasswordFromField()
        currentListing = null
        rawOutputName = null
        adapter.submit(emptyList())
        updateButtons()
        inspectArchive(uri.toString(), passwordBytes)
    }

    private fun takePasswordFromField(): ByteArray? {
        val editable = etPassword.text
        val chars = CharArray(editable.length) { index -> editable[index] }
        etPassword.setText("")
        return if (chars.isEmpty()) {
            chars.fill('\u0000')
            null
        } else {
            PasswordEncoding.toUtf8AndWipe(chars)
        }
    }

    private fun handleDestinationPicked(data: Intent?) {
        val uri = data?.data ?: return
        val persisted = runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }.isSuccess
        // If the provider does not offer persistable grants, the transient grant
        // still covers this session.
        treeUri = uri
        updateDestinationLabel()
        updateButtons()
    }

    private fun updateDestinationLabel() {
        val uri = treeUri
        if (uri == null) {
            tvDestination.text = getString(R.string.no_destination_selected)
            return
        }
        val rootId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
        val rootUri = if (rootId != null) {
            DocumentsContract.buildDocumentUriUsingTree(uri, rootId)
        } else {
            uri
        }
        val name = UriUtils.displayName(this, rootUri)
            ?: uri.lastPathSegment
            ?: getString(R.string.destination_selected)
        tvDestination.text = getString(R.string.destination_ready, name)
    }

    private fun inspectArchive(uriString: String, passwordBytes: ByteArray?) {
        val uri = Uri.parse(uriString)
        tvStatus.text = getString(R.string.loading_archive)
        executor.execute {
            var inspection: ArchiveInspection? = null
            var errorMessage: String? = null
            try {
                inspection = ArchiveReader.inspect(applicationContext, uri, passwordBytes)
            } catch (e: Exception) {
                errorMessage = e.message ?: e.javaClass.simpleName
            } finally {
                PasswordEncoding.wipe(passwordBytes)
            }
            mainHandler.post {
                if (isFinishing || isDestroyed) return@post
                val name = UriUtils.displayName(applicationContext, uri)
                    ?: uri.lastPathSegment
                    ?: getString(R.string.app_name)
                val result = inspection
                if (result == null) {
                    currentListing = null
                    rawOutputName = null
                    adapter.submit(emptyList())
                    tvArchive.text = getString(R.string.no_archive_selected)
                    tvStatus.text = getString(
                        R.string.inspect_failed,
                        errorMessage ?: "unknown error"
                    ) + "\n" + getString(R.string.password_retry_hint)
                    updateButtons()
                    return@post
                }
                val parsedEntries = result.entries

                val fallbackName = if (
                    parsedEntries.size == 1 &&
                    parsedEntries[0].isRegularFile &&
                    parsedEntries[0].path == "data"
                ) {
                    RawNameUtils.gzipOutputName(name)
                } else {
                    null
                }
                rawOutputName = fallbackName
                val displayEntries = if (fallbackName != null) {
                    listOf(parsedEntries[0].copy(path = fallbackName))
                } else {
                    parsedEntries
                }
                val listing = ArchiveListing(name, displayEntries, result.format)
                currentListing = listing
                val shown = displayEntries.take(MAX_DISPLAY_ENTRIES)
                adapter.submit(shown)
                val total = FormatUtils.formatBytes(listing.totalUncompressedBytes)
                val summary = if (displayEntries.size > MAX_DISPLAY_ENTRIES) {
                    getString(
                        R.string.archive_summary_truncated,
                        name,
                        displayEntries.size,
                        shown.size,
                        total
                    )
                } else {
                    getString(R.string.archive_summary, name, displayEntries.size, total)
                }
                tvArchive.text = if (listing.hasEncryptedEntries) {
                    summary + "\n" + getString(R.string.encrypted_entries)
                } else {
                    summary
                }
                tvStatus.text = getString(R.string.ready)
                updateButtons()
            }
        }
    }

    private fun startExtraction() {
        val archive = archiveUri ?: return
        val tree = treeUri ?: return
        val listing = currentListing ?: return
        if (listing.fileCount == 0) {
            tvStatus.text = getString(R.string.nothing_to_extract)
            return
        }

        val passwordBytes = takePasswordFromField()

        extracting = true
        cancelRequested.set(false)
        lastProgressPost = 0L
        progress.progress = 0
        progress.isIndeterminate = listing.totalUncompressedBytes <= 0L
        progress.visibility = View.VISIBLE
        tvStatus.text = getString(R.string.extracting)
        updateButtons()

        val totalBytes = listing.totalUncompressedBytes
        val fallbackName = rawOutputName

        executor.execute {
            var result = -1
            var error: Exception? = null
            var destination: SafDestination? = null
            try {
                val safDestination = SafDestination(
                    applicationContext,
                    tree,
                    fallbackName
                ) { cancelRequested.get() }
                safDestination.progressListener = { bytes, currentPath ->
                    val now = SystemClock.uptimeMillis()
                    if (now - lastProgressPost >= PROGRESS_INTERVAL_MS) {
                        lastProgressPost = now
                        mainHandler.post {
                            updateProgressUi(bytes, currentPath, totalBytes)
                        }
                    }
                }
                destination = safDestination
                result = ArchiveReader.extract(
                    applicationContext,
                    archive,
                    listing.format,
                    passwordBytes,
                    safDestination
                )
            } catch (e: Exception) {
                error = e
            } finally {
                PasswordEncoding.wipe(passwordBytes)
            }

            if (result != 0 || error != null) {
                destination?.let { runCatching { it.rollback() } }
            }
            val summary = destination?.summary() ?: ExtractionSummary(0, 0)
            val finalResult = result
            val finalError = error
            mainHandler.post {
                finishExtraction(finalResult, finalError, summary)
            }
        }
    }

    private fun updateProgressUi(bytes: Long, currentPath: String, totalBytes: Long) {
        if (!extracting) return
        progress.isIndeterminate = totalBytes <= 0L
        if (totalBytes > 0L) {
            val scaled = (bytes.coerceAtLeast(0L).toDouble() / totalBytes.toDouble())
            progress.progress = (scaled * 1000.0).toInt().coerceIn(0, 1000)
        }
        val label = currentPath.ifEmpty { "\u2026" }
        tvStatus.text = getString(
            R.string.extraction_progress,
            label,
            FormatUtils.formatBytes(bytes.coerceAtLeast(0L)),
            FormatUtils.formatBytes(totalBytes.coerceAtLeast(0L))
        )
    }

    private fun finishExtraction(result: Int, error: Exception?, summary: ExtractionSummary) {
        if (isFinishing || isDestroyed) return
        extracting = false
        cancelRequested.set(false)
        progress.visibility = View.GONE
        tvStatus.text = when {
            error != null -> getString(
                R.string.extraction_failed,
                error.message ?: "unknown error"
            )
            result == 1 -> getString(R.string.extraction_cancelled)
            else -> getString(
                R.string.extraction_done,
                summary.extractedFiles,
                summary.skippedEntries
            )
        }
        updateButtons()
    }

    private fun requestCancel() {
        if (!extracting) return
        cancelRequested.set(true)
        btnCancel.isEnabled = false
        tvStatus.text = getString(R.string.cancelling)
    }

    private fun updateButtons() {
        val busy = extracting
        btnChooseArchive.isEnabled = !busy
        btnChooseDestination.isEnabled = !busy
        btnReload.isEnabled = !busy
        btnReload.visibility = if (archiveUri != null && currentListing == null) {
            View.VISIBLE
        } else {
            View.GONE
        }
        btnExtract.isEnabled = !busy && archiveUri != null && treeUri != null &&
            (currentListing?.fileCount ?: 0) > 0
        btnCancel.isEnabled = busy
        etPassword.isEnabled = !busy
    }

    private companion object {
        const val REQUEST_ARCHIVE = 1001
        const val REQUEST_DESTINATION = 1002
        const val STATE_ARCHIVE = "archive"
        const val STATE_DESTINATION = "destination"
        const val MAX_DISPLAY_ENTRIES = 5000
        const val PROGRESS_INTERVAL_MS = 100L
    }
}
