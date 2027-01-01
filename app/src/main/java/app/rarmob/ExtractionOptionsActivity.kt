package app.rarmob

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.widget.CheckBox
import android.widget.ImageButton
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import app.rarmob.extract.OverwritePolicy

class ExtractionOptionsActivity : Activity() {

    private lateinit var btnBack: ImageButton
    private lateinit var btnBrowse: android.widget.Button
    private lateinit var tvDestinationPath: TextView
    private lateinit var rbAsk: RadioButton
    private lateinit var rbOverwrite: RadioButton
    private lateinit var rbSkip: RadioButton
    private lateinit var cbFlatten: CheckBox
    private lateinit var cbSubfolder: CheckBox
    private lateinit var cbShowResult: CheckBox
    private lateinit var btnCancel: TextView
    private lateinit var btnSave: TextView
    private lateinit var btnHelp: TextView
    private lateinit var btnAccept: TextView

    private var treeUri: Uri? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_extraction_options)

        btnBack = findViewById(R.id.btnBack)
        btnBrowse = findViewById(R.id.btnBrowse)
        tvDestinationPath = findViewById(R.id.tvDestinationPath)
        rbAsk = findViewById(R.id.rbAsk)
        rbOverwrite = findViewById(R.id.rbOverwrite)
        rbSkip = findViewById(R.id.rbSkip)
        cbFlatten = findViewById(R.id.cbFlatten)
        cbSubfolder = findViewById(R.id.cbSubfolder)
        cbShowResult = findViewById(R.id.cbShowResult)
        btnCancel = findViewById(R.id.btnCancel)
        btnSave = findViewById(R.id.btnSave)
        btnHelp = findViewById(R.id.btnHelp)
        btnAccept = findViewById(R.id.btnAccept)

        val prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
        val policy = OverwritePolicy.fromName(
            intent.getStringExtra(EXTRA_POLICY) ?: prefs.getString(KEY_POLICY, OverwritePolicy.ASK.name)
        )
        when (policy) {
            OverwritePolicy.OVERWRITE -> rbOverwrite.isChecked = true
            OverwritePolicy.SKIP -> rbSkip.isChecked = true
            OverwritePolicy.ASK -> rbAsk.isChecked = true
        }
        cbFlatten.isChecked = if (intent.hasExtra(EXTRA_FLATTEN)) {
            intent.getBooleanExtra(EXTRA_FLATTEN, false)
        } else {
            prefs.getBoolean(KEY_FLATTEN, false)
        }
        cbSubfolder.isChecked = if (intent.hasExtra(EXTRA_SUBFOLDER)) {
            intent.getBooleanExtra(EXTRA_SUBFOLDER, false)
        } else {
            prefs.getBoolean(KEY_SUBFOLDER, false)
        }
        cbShowResult.isChecked = if (intent.hasExtra(EXTRA_SHOW_RESULT)) {
            intent.getBooleanExtra(EXTRA_SHOW_RESULT, true)
        } else {
            prefs.getBoolean(KEY_SHOW_RESULT, true)
        }

        val treeString = intent.getStringExtra(EXTRA_TREE_URI)
            ?: prefs.getString(KEY_DESTINATION, null)
        treeUri = treeString?.let { runCatching { Uri.parse(it) }.getOrNull() }
        updateDestinationLabel()

        btnBack.setOnClickListener { finish() }
        btnCancel.setOnClickListener { finish() }
        btnBrowse.setOnClickListener { pickDestination() }
        tvDestinationPath.setOnClickListener { pickDestination() }
        btnSave.setOnClickListener { saveSettings() }
        btnHelp.setOnClickListener { showHelp() }
        btnAccept.setOnClickListener { accept() }
    }

    @Deprecated("Uses the platform activity result API to keep the app AndroidX-free.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_DESTINATION || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        treeUri = uri
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .edit()
            .putString(KEY_DESTINATION, uri.toString())
            .apply()
        updateDestinationLabel()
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

    private fun updateDestinationLabel() {
        val uri = treeUri
        if (uri == null) {
            tvDestinationPath.text = getString(R.string.destination_not_selected)
            return
        }
        tvDestinationPath.text = destinationPathLabel(uri)
    }

    private fun destinationPathLabel(uri: Uri): String {
        val rootId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
        if (rootId != null && rootId.contains(':')) {
            val volume = rootId.substringBefore(':')
            val path = rootId.substringAfter(':').trimStart('/')
            val base = if (volume.isEmpty() || volume == "primary") {
                "/storage/emulated/0"
            } else {
                "/storage/$volume"
            }
            return if (path.isEmpty()) base else "$base/$path"
        }
        if (rootId != null) {
            val name = queryDocumentName(uri, rootId)
            if (!name.isNullOrEmpty()) return name
        }
        return uri.lastPathSegment ?: getString(R.string.destination_selected)
    }

    private fun queryDocumentName(tree: Uri, documentId: String): String? {
        return try {
            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, documentId)
            contentResolver.query(
                uri,
                arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun selectedPolicy(): OverwritePolicy = when {
        rbOverwrite.isChecked -> OverwritePolicy.OVERWRITE
        rbSkip.isChecked -> OverwritePolicy.SKIP
        else -> OverwritePolicy.ASK
    }

    private fun saveSettings() {
        val editor = getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
        editor.putString(KEY_POLICY, selectedPolicy().name)
        editor.putBoolean(KEY_FLATTEN, cbFlatten.isChecked)
        editor.putBoolean(KEY_SUBFOLDER, cbSubfolder.isChecked)
        editor.putBoolean(KEY_SHOW_RESULT, cbShowResult.isChecked)
        treeUri?.let { editor.putString(KEY_DESTINATION, it.toString()) }
        editor.apply()
        Toast.makeText(this, R.string.settings_saved, Toast.LENGTH_SHORT).show()
    }

    private fun showHelp() {
        AlertDialog.Builder(this)
            .setTitle(R.string.help)
            .setMessage(R.string.extraction_options_help)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private fun accept() {
        val uri = treeUri
        if (uri == null) {
            Toast.makeText(this, R.string.destination_required, Toast.LENGTH_SHORT).show()
            return
        }
        val result = Intent().apply {
            putExtra(EXTRA_TREE_URI, uri.toString())
            putExtra(EXTRA_POLICY, selectedPolicy().name)
            putExtra(EXTRA_FLATTEN, cbFlatten.isChecked)
            putExtra(EXTRA_SUBFOLDER, cbSubfolder.isChecked)
            putExtra(EXTRA_SHOW_RESULT, cbShowResult.isChecked)
        }
        setResult(RESULT_OK, result)
        finish()
    }

    companion object {
        const val EXTRA_TREE_URI = "tree_uri"
        const val EXTRA_POLICY = "policy"
        const val EXTRA_FLATTEN = "flatten"
        const val EXTRA_SUBFOLDER = "subfolder"
        const val EXTRA_SHOW_RESULT = "show_result"
        private const val REQUEST_DESTINATION = 3001
        private const val PREFS_NAME = "rarmob_settings"
        private const val KEY_POLICY = "overwrite_policy"
        private const val KEY_FLATTEN = "flatten_paths"
        private const val KEY_SUBFOLDER = "extract_subfolder"
        private const val KEY_SHOW_RESULT = "show_result"
        private const val KEY_DESTINATION = "last_destination"
    }
}
