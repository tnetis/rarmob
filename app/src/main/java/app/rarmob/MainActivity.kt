package app.rarmob

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.DocumentsContract
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import app.rarmob.extract.ArchiveFormat
import app.rarmob.extract.ArchiveInspection
import app.rarmob.extract.ArchiveListing
import app.rarmob.extract.ArchiveReader
import app.rarmob.extract.ExtractionOptions
import app.rarmob.extract.ExtractionSummary
import app.rarmob.extract.OverwritePolicy
import app.rarmob.extract.PathSanitizer
import app.rarmob.extract.RawNameUtils
import app.rarmob.extract.SafDestination
import app.rarmob.ui.EntryAdapter
import app.rarmob.util.FormatUtils
import app.rarmob.util.PasswordEncoding
import app.rarmob.util.UriUtils
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity() {

    private lateinit var btnBack: ImageButton
    private lateinit var btnChooseDestination: ImageButton
    private lateinit var btnExtract: ImageButton
    private lateinit var btnReload: ImageButton
    private lateinit var btnOverflow: ImageButton
    private lateinit var archiveHeader: LinearLayout
    private lateinit var tvArchiveName: TextView
    private lateinit var tvArchiveDest: TextView
    private lateinit var tvArchiveFormat: TextView
    private lateinit var tvArchiveSize: TextView
    private lateinit var progress: ProgressBar
    private lateinit var lvEntries: ListView
    private lateinit var tvBottom: TextView
    private lateinit var adapter: EntryAdapter

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cancelRequested = AtomicBoolean(false)

    private var archiveUri: Uri? = null
    private var treeUri: Uri? = null
    private var archiveName: String? = null
    private var currentListing: ArchiveListing? = null
    private var rawOutputName: String? = null
    private var inspectUsedPassword = false
    private var currentOptions: ExtractionOptions? = null
    @Volatile private var overwriteLatch: CountDownLatch? = null
    private var extracting = false
    private var lastProgressPost = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        btnBack = findViewById(R.id.btnBack)
        btnChooseDestination = findViewById(R.id.btnChooseDestination)
        btnExtract = findViewById(R.id.btnExtract)
        btnReload = findViewById(R.id.btnReload)
        btnOverflow = findViewById(R.id.btnOverflow)
        archiveHeader = findViewById(R.id.archiveHeader)
        tvArchiveName = findViewById(R.id.tvArchiveName)
        tvArchiveDest = findViewById(R.id.tvArchiveDest)
        tvArchiveFormat = findViewById(R.id.tvArchiveFormat)
        tvArchiveSize = findViewById(R.id.tvArchiveSize)
        progress = findViewById(R.id.progress)
        lvEntries = findViewById(R.id.lvEntries)
        tvBottom = findViewById(R.id.tvBottom)

        adapter = EntryAdapter(this)
        lvEntries.adapter = adapter
        lvEntries.setOnItemClickListener { _, _, position, _ ->
            if (!extracting) adapter.toggleSelection(position)
        }
        adapter.setOnSelectionChanged {
            if (!extracting) updateBottomBar()
        }

        btnBack.setOnClickListener { handleBack() }
        btnChooseDestination.setOnClickListener {
            if (!extracting) pickDestination()
        }
        btnExtract.setOnClickListener { onExtractClicked() }
        btnReload.setOnClickListener { if (!extracting) reloadOrRetry() }
        btnOverflow.setOnClickListener { showOverflow(it) }
        archiveHeader.setOnClickListener {
            if (!extracting) pickDestination()
        }

        savedInstanceState?.getString(STATE_DESTINATION)?.let {
            treeUri = Uri.parse(it)
            updateDestinationLabel()
        }
        val incoming = intent.getStringExtra(EXTRA_ARCHIVE_URI)
            ?: intent.dataString
            ?: savedInstanceState?.getString(STATE_ARCHIVE)
        if (incoming != null) {
            archiveUri = Uri.parse(incoming)
            runCatching {
                contentResolver.takePersistableUriPermission(
                    Uri.parse(incoming),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            inspectArchive(incoming, null)
        } else {
            updateHeader(null)
            tvBottom.text = getString(R.string.no_archive_selected)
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
        overwriteLatch?.countDown()
        mainHandler.removeCallbacksAndMessages(null)
        executor.shutdown()
        super.onDestroy()
    }

    @Deprecated("Uses the platform back button API to keep the app AndroidX-free.")
    override fun onBackPressed() {
        handleBack()
    }

    private fun handleBack() {
        if (extracting) {
            requestCancel()
        } else {
            finish()
        }
    }

    @Deprecated("Uses the platform activity result API to keep the app AndroidX-free.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQUEST_DESTINATION -> handleDestinationPicked(data)
            REQUEST_OPTIONS -> handleOptionsResult(data)
        }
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

    private fun handleDestinationPicked(data: Intent?) {
        val uri = data?.data ?: return
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        treeUri = uri
        updateDestinationLabel()
        updateButtons()
    }

    private fun updateDestinationLabel() {
        val uri = treeUri
        if (uri == null) {
            tvArchiveDest.text = getString(R.string.choose_destination)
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
        tvArchiveDest.text = getString(R.string.destination_ready, name)
    }

    private fun reloadOrRetry() {
        val uri = archiveUri ?: return
        if (currentListing == null) {
            showPasswordDialog(R.string.password_required, R.string.retry) { bytes ->
                inspectArchive(uri.toString(), bytes)
            }
        } else {
            inspectArchive(uri.toString(), null)
        }
    }

    private fun showPasswordDialog(
        titleRes: Int,
        positiveRes: Int,
        onPassword: (ByteArray?) -> Unit
    ) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = getString(R.string.password_hint)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setSingleLine(true)
            setTextColor(getColor(R.color.text_primary))
            setHintTextColor(getColor(R.color.text_secondary))
            backgroundTintList = ColorStateList.valueOf(getColor(R.color.accent))
        }
        val container = FrameLayout(this).apply {
            setPadding(dp(24), dp(8), dp(24), 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle(titleRes)
            .setView(container)
            .setPositiveButton(positiveRes) { _, _ ->
                val editable = input.text
                val chars = CharArray(editable.length) { index -> editable[index] }
                input.setText("")
                val bytes = if (chars.isEmpty()) {
                    chars.fill('\u0000')
                    null
                } else {
                    PasswordEncoding.toUtf8AndWipe(chars)
                }
                onPassword(bytes)
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> input.setText("") }
            .show()
    }

    private fun inspectArchive(uriString: String, passwordBytes: ByteArray?) {
        val uri = Uri.parse(uriString)
        val usedPassword = passwordBytes != null && passwordBytes.isNotEmpty()
        tvBottom.text = getString(R.string.loading_archive)
        updateButtons()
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
                archiveUri = uri
                if (result == null) {
                    currentListing = null
                    rawOutputName = null
                    archiveName = name
                    adapter.submit(emptyList())
                    updateHeader(null)
                    val message = errorMessage ?: "unknown error"
                    val failureText = getString(R.string.inspect_failed, message)
                    tvBottom.text = failureText
                    updateButtons()
                    if (isPasswordError(message)) {
                        showPasswordDialog(R.string.password_required, R.string.retry) { bytes ->
                            inspectArchive(uri.toString(), bytes)
                        }
                    } else {
                        AlertDialog.Builder(this)
                            .setTitle(R.string.inspect_failed_title)
                            .setMessage(message)
                            .setPositiveButton(android.R.string.ok, null)
                            .show()
                    }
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
                archiveName = name
                inspectUsedPassword = usedPassword
                adapter.submit(displayEntries.take(MAX_DISPLAY_ENTRIES))
                updateHeader(listing)
                updateBottomBar()
                updateButtons()
            }
        }
    }

    private fun isPasswordError(message: String): Boolean {
        val lower = message.lowercase(Locale.US)
        return lower.contains("password") ||
            lower.contains("passphrase") ||
            lower.contains("encrypt")
    }

    private fun updateHeader(listing: ArchiveListing?) {
        tvArchiveName.text = archiveName ?: getString(R.string.no_archive_selected)
        if (listing == null) {
            tvArchiveFormat.text = ""
            tvArchiveSize.text = ""
        } else {
            tvArchiveFormat.text = formatLabel(listing)
            tvArchiveSize.text = FormatUtils.formatBytes(listing.totalUncompressedBytes)
        }
    }

    private fun formatLabel(listing: ArchiveListing): String {
        if (listing.format == ArchiveFormat.RAR) return "RAR"
        if (listing.format == ArchiveFormat.SEVEN_Z) return "7Z"
        val lower = listing.archiveName.lowercase(Locale.US)
        return when {
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> "TAR.GZ"
            lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2") -> "TAR.BZ2"
            lower.endsWith(".tar.xz") || lower.endsWith(".txz") -> "TAR.XZ"
            lower.endsWith(".tar.zst") -> "TAR.ZST"
            else -> {
                val extension = lower.substringAfterLast('.', "")
                if (extension.isEmpty() || extension.length > 6) {
                    "ARCHIVE"
                } else {
                    extension.uppercase(Locale.US)
                }
            }
        }
    }

    private fun updateBottomBar() {
        if (extracting) return
        val name = archiveName ?: getString(R.string.no_archive_selected)
        val selected = adapter.selectedCount()
        tvBottom.text = if (selected > 0) {
            getString(R.string.archive_selection_summary, name, selected)
        } else {
            name
        }
    }

    private fun onExtractClicked() {
        if (extracting) return
        val listing = currentListing ?: return
        if (archiveUri == null) return
        if (listing.fileCount == 0) {
            tvBottom.text = getString(R.string.nothing_to_extract)
            return
        }
        val intent = Intent(this, ExtractionOptionsActivity::class.java).apply {
            treeUri?.let { putExtra(ExtractionOptionsActivity.EXTRA_TREE_URI, it.toString()) }
            currentOptions?.let { options ->
                putExtra(ExtractionOptionsActivity.EXTRA_POLICY, options.overwritePolicy.name)
                putExtra(ExtractionOptionsActivity.EXTRA_FLATTEN, options.flattenPaths)
                putExtra(ExtractionOptionsActivity.EXTRA_SUBFOLDER, options.extractToSubfolder)
                putExtra(ExtractionOptionsActivity.EXTRA_SHOW_RESULT, options.showSummary)
            }
        }
        startActivityForResult(intent, REQUEST_OPTIONS)
    }

    private fun handleOptionsResult(data: Intent?) {
        val uriString = data?.getStringExtra(ExtractionOptionsActivity.EXTRA_TREE_URI) ?: return
        treeUri = Uri.parse(uriString)
        currentOptions = ExtractionOptions(
            overwritePolicy = OverwritePolicy.fromName(
                data.getStringExtra(ExtractionOptionsActivity.EXTRA_POLICY)
            ),
            flattenPaths = data.getBooleanExtra(ExtractionOptionsActivity.EXTRA_FLATTEN, false),
            extractToSubfolder = data.getBooleanExtra(
                ExtractionOptionsActivity.EXTRA_SUBFOLDER,
                false
            ),
            showSummary = data.getBooleanExtra(ExtractionOptionsActivity.EXTRA_SHOW_RESULT, true)
        )
        updateDestinationLabel()
        updateButtons()
        val listing = currentListing ?: return
        if (listing.hasEncryptedEntries || inspectUsedPassword) {
            showPasswordDialog(R.string.password_required, R.string.extract) { bytes ->
                startExtraction(bytes)
            }
        } else {
            startExtraction(null)
        }
    }

    private fun askOverwrite(displayPath: String): Boolean {
        val latch = CountDownLatch(1)
        val overwrite = AtomicBoolean(false)
        overwriteLatch = latch
        mainHandler.post {
            if (isFinishing || isDestroyed) {
                latch.countDown()
                return@post
            }
            AlertDialog.Builder(this)
                .setTitle(R.string.overwrite_title)
                .setMessage(getString(R.string.overwrite_message, displayPath))
                .setCancelable(false)
                .setPositiveButton(R.string.overwrite) { _, _ ->
                    overwrite.set(true)
                    latch.countDown()
                }
                .setNegativeButton(R.string.skip) { _, _ -> latch.countDown() }
                .show()
        }
        return try {
            latch.await()
            overwrite.get()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } finally {
            overwriteLatch = null
        }
    }

    private fun subfolderNameForArchive(): String {
        val rawName = archiveName ?: "archive"
        val base = rawName.substringBeforeLast('.', rawName)
        return PathSanitizer.sanitize(base) ?: "Extracted"
    }

    private fun startExtraction(passwordBytes: ByteArray?) {
        val archive = archiveUri ?: return
        val tree = treeUri ?: return
        val listing = currentListing ?: return

        extracting = true
        cancelRequested.set(false)
        lastProgressPost = 0L
        progress.progress = 0
        progress.isIndeterminate = listing.totalUncompressedBytes <= 0L
        progress.visibility = View.VISIBLE
        tvBottom.text = getString(R.string.extracting)
        updateButtons()

        val totalBytes = listing.totalUncompressedBytes
        val fallbackName = rawOutputName
        val selection = adapter.selectedPaths()
        val options = currentOptions ?: ExtractionOptions()
        val subfolder = if (options.extractToSubfolder) subfolderNameForArchive() else null

        executor.execute {
            var result = -1
            var error: Exception? = null
            var destination: SafDestination? = null
            try {
                val safDestination = SafDestination(
                    applicationContext,
                    tree,
                    fallbackName,
                    if (selection.isEmpty()) null else selection,
                    options,
                    subfolder,
                    { path -> askOverwrite(path) }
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
            val scaled = bytes.coerceAtLeast(0L).toDouble() / totalBytes.toDouble()
            progress.progress = (scaled * 1000.0).toInt().coerceIn(0, 1000)
        }
        val label = currentPath.ifEmpty { "\u2026" }
        tvBottom.text = getString(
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
        updateButtons()
        val message = when {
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
        if (currentOptions?.showSummary == false) {
            tvBottom.text = message
        } else {
            updateBottomBar()
            AlertDialog.Builder(this)
                .setTitle(R.string.extract_screen_title)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    private fun requestCancel() {
        if (!extracting) return
        cancelRequested.set(true)
        tvBottom.text = getString(R.string.cancelling)
    }

    private fun updateButtons() {
        val busy = extracting
        btnBack.isEnabled = true
        btnChooseDestination.isEnabled = !busy
        btnExtract.isEnabled = !busy && currentListing != null && archiveUri != null
        btnReload.isEnabled = !busy
        btnOverflow.isEnabled = true
        archiveHeader.isEnabled = !busy
        lvEntries.isEnabled = !busy
    }

    private fun showOverflow(anchor: View) {
        val popup = PopupMenu(this, anchor)
        if (extracting) {
            popup.menu.add(0, MENU_CANCEL, 0, R.string.cancel_extraction)
        } else {
            popup.menu.add(0, MENU_PASSWORD, 0, R.string.password_title)
            popup.menu.add(0, MENU_RELOAD, 1, R.string.reload_archive)
            popup.menu.add(0, MENU_ABOUT, 2, R.string.about)
        }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_CANCEL -> requestCancel()
                MENU_PASSWORD -> showPasswordDialog(
                    R.string.password_title,
                    android.R.string.ok
                ) { bytes ->
                    archiveUri?.let { inspectArchive(it.toString(), bytes) }
                }
                MENU_RELOAD -> reloadOrRetry()
                MENU_ABOUT -> showAbout()
            }
            true
        }
        popup.show()
    }

    private fun showAbout() {
        AlertDialog.Builder(this)
            .setTitle(R.string.about)
            .setMessage(R.string.about_message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    companion object {
        const val EXTRA_ARCHIVE_URI = "archive_uri"
        private const val REQUEST_DESTINATION = 1002
        private const val REQUEST_OPTIONS = 1003
        private const val MENU_CANCEL = 1
        private const val MENU_PASSWORD = 2
        private const val MENU_RELOAD = 3
        private const val MENU_ABOUT = 4
        private const val STATE_ARCHIVE = "archive"
        private const val STATE_DESTINATION = "destination"
        private const val MAX_DISPLAY_ENTRIES = 5000
        private const val PROGRESS_INTERVAL_MS = 100L
    }
}
