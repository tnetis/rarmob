package app.rarmob

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import app.rarmob.ui.BrowserAdapter
import app.rarmob.ui.BrowserItem

class BrowserActivity : Activity() {

    private lateinit var btnMenu: ImageButton
    private lateinit var btnPickFolder: ImageButton
    private lateinit var btnOpenArchive: ImageButton
    private lateinit var btnOverflow: ImageButton
    private lateinit var folderHeader: LinearLayout
    private lateinit var tvFolderTitle: TextView
    private lateinit var tvFolderSubtitle: TextView
    private lateinit var btnChooseFolder: ImageButton
    private lateinit var emptyState: LinearLayout
    private lateinit var btnGrantFolder: Button
    private lateinit var lvBrowser: ListView
    private lateinit var tvPath: TextView
    private lateinit var drawerScrim: View
    private lateinit var drawerPanel: LinearLayout
    private lateinit var drawerItems: LinearLayout
    private lateinit var adapter: BrowserAdapter

    private var treeUri: Uri? = null
    private var rootDocumentId: String? = null
    private var currentDocumentId: String? = null
    private var rootName: String? = null
    private var currentFolderName: String? = null
    private val parentStack = ArrayList<Pair<String, String>>()
    private var selectedUri: String? = null
    private var drawerOpen = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_browser)

        btnMenu = findViewById(R.id.btnMenu)
        btnPickFolder = findViewById(R.id.btnPickFolder)
        btnOpenArchive = findViewById(R.id.btnOpenArchive)
        btnOverflow = findViewById(R.id.btnOverflow)
        folderHeader = findViewById(R.id.folderHeader)
        tvFolderTitle = findViewById(R.id.tvFolderTitle)
        tvFolderSubtitle = findViewById(R.id.tvFolderSubtitle)
        btnChooseFolder = findViewById(R.id.btnChooseFolder)
        emptyState = findViewById(R.id.emptyState)
        btnGrantFolder = findViewById(R.id.btnGrantFolder)
        lvBrowser = findViewById(R.id.lvBrowser)
        tvPath = findViewById(R.id.tvPath)
        drawerScrim = findViewById(R.id.drawerScrim)
        drawerPanel = findViewById(R.id.drawerPanel)
        drawerItems = findViewById(R.id.drawerItems)

        adapter = BrowserAdapter(this)
        lvBrowser.adapter = adapter

        btnMenu.setOnClickListener { toggleDrawer() }
        btnOverflow.setOnClickListener { showOverflowMenu(it) }
        drawerScrim.setOnClickListener { closeDrawer() }
        setupDrawer()
        btnPickFolder.setOnClickListener { pickFolder() }
        btnChooseFolder.setOnClickListener { pickFolder() }
        btnGrantFolder.setOnClickListener { pickFolder() }
        btnOpenArchive.setOnClickListener { pickArchive() }
        folderHeader.setOnClickListener {
            if (treeUri == null) pickFolder() else goUp()
        }
        lvBrowser.setOnItemClickListener { _, _, position, _ ->
            openItem(adapter.getItem(position))
        }

        restoreState(savedInstanceState)
        if (treeUri == null) {
            updateEmptyState()
        } else {
            loadCurrentFolder()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        treeUri?.let { outState.putString(STATE_TREE, it.toString()) }
        rootDocumentId?.let { outState.putString(STATE_ROOT_ID, it) }
        currentDocumentId?.let { outState.putString(STATE_CURRENT_ID, it) }
        rootName?.let { outState.putString(STATE_ROOT_NAME, it) }
        currentFolderName?.let { outState.putString(STATE_CURRENT_NAME, it) }
        selectedUri?.let { outState.putString(STATE_SELECTED, it) }
        outState.putStringArrayList(STATE_STACK_IDS, ArrayList(parentStack.map { it.first }))
        outState.putStringArrayList(STATE_STACK_NAMES, ArrayList(parentStack.map { it.second }))
    }

    @Deprecated("Uses the platform back button API to keep the app AndroidX-free.")
    override fun onBackPressed() {
        if (drawerOpen) {
            closeDrawer()
        } else if (treeUri != null && parentStack.isNotEmpty()) {
            goUp()
        } else {
            super.onBackPressed()
        }
    }

    @Deprecated("Uses the platform activity result API to keep the app AndroidX-free.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQUEST_FOLDER -> handleFolderPicked(data)
            REQUEST_ARCHIVE -> handleArchivePicked(data)
        }
    }

    private fun restoreState(state: Bundle?) {
        if (state == null) return
        val savedTree = state.getString(STATE_TREE) ?: return
        treeUri = Uri.parse(savedTree)
        rootDocumentId = state.getString(STATE_ROOT_ID)
        currentDocumentId = state.getString(STATE_CURRENT_ID)
        rootName = state.getString(STATE_ROOT_NAME)
        currentFolderName = state.getString(STATE_CURRENT_NAME)
        selectedUri = state.getString(STATE_SELECTED)
        val ids = state.getStringArrayList(STATE_STACK_IDS) ?: ArrayList()
        val names = state.getStringArrayList(STATE_STACK_NAMES) ?: ArrayList()
        parentStack.clear()
        for (index in 0 until minOf(ids.size, names.size)) {
            parentStack.add(ids[index] to names[index])
        }
        adapter.setSelected(selectedUri)
    }

    private fun setupDrawer() {
        addDrawerSection(R.string.drawer_section_commands)
        addDrawerItem(
            R.drawable.ic_folder_open,
            R.string.open_folder,
            R.string.drawer_open_folder_subtitle
        ) {
            closeDrawer()
            pickFolder()
        }
        addDrawerItem(
            R.drawable.ic_archive_action,
            R.string.open_archive,
            R.string.drawer_open_archive_subtitle
        ) {
            closeDrawer()
            pickArchive()
        }
        addDrawerSection(R.string.drawer_section_favorites)
        addDrawerItem(
            R.drawable.ic_device_storage,
            R.string.drawer_device_storage,
            R.string.drawer_device_storage_subtitle
        ) {
            closeDrawer()
            pickFolderForVolume(removable = false)
        }
        addDrawerItem(
            R.drawable.ic_sd_card,
            R.string.drawer_sd_card,
            R.string.drawer_sd_card_subtitle
        ) {
            closeDrawer()
            pickFolderForVolume(removable = true)
        }
        addDrawerSection(R.string.about)
        addDrawerItem(
            R.drawable.ic_info,
            R.string.drawer_about,
            R.string.drawer_about_subtitle
        ) {
            closeDrawer()
            showAbout()
        }
    }

    private fun addDrawerSection(titleRes: Int) {
        val header = TextView(this)
        header.text = getString(titleRes)
        header.setTextColor(getColor(R.color.text_primary))
        header.textSize = 18f
        header.setTypeface(header.typeface, android.graphics.Typeface.BOLD)
        header.setPadding(dp(20), dp(18), dp(20), dp(6))
        drawerItems.addView(header)
    }

    private fun addDrawerItem(iconRes: Int, titleRes: Int, subtitleRes: Int, action: () -> Unit) {
        val view = layoutInflater.inflate(R.layout.item_drawer, drawerItems, false)
        view.findViewById<ImageView>(R.id.ivDrawerIcon).setImageResource(iconRes)
        view.findViewById<TextView>(R.id.tvDrawerTitle).text = getString(titleRes)
        view.findViewById<TextView>(R.id.tvDrawerSubtitle).text = getString(subtitleRes)
        view.setOnClickListener { action() }
        drawerItems.addView(view)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun toggleDrawer() {
        if (drawerOpen) closeDrawer() else openDrawer()
    }

    private fun openDrawer() {
        drawerOpen = true
        drawerScrim.visibility = View.VISIBLE
        drawerPanel.visibility = View.VISIBLE
    }

    private fun closeDrawer() {
        drawerOpen = false
        drawerScrim.visibility = View.GONE
        drawerPanel.visibility = View.GONE
    }

    private fun pickFolderForVolume(removable: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val storageManager = getSystemService(StorageManager::class.java)
            if (storageManager != null) {
                val volume = if (removable) {
                    storageManager.storageVolumes.firstOrNull { !it.isPrimary }
                } else {
                    storageManager.primaryStorageVolume
                }
                if (removable && volume == null) {
                    Toast.makeText(this, R.string.no_sd_card, Toast.LENGTH_SHORT).show()
                    return
                }
                if (volume != null) {
                    val intent = volume.createOpenDocumentTreeIntent().apply {
                        addFlags(
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                                Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
                        )
                    }
                    startActivityForResult(intent, REQUEST_FOLDER)
                    return
                }
            }
        }
        pickFolder()
    }

    private fun pickFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            )
        }
        startActivityForResult(intent, REQUEST_FOLDER)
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
                    "application/vnd.rar",
                    "application/x-rar-compressed",
                    "application/x-7z-compressed",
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

    private fun handleFolderPicked(data: Intent?) {
        val uri = data?.data ?: return
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        treeUri = uri
        rootDocumentId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
        currentDocumentId = rootDocumentId
        rootName = queryDocumentName(uri, rootDocumentId) ?: getString(R.string.device_storage)
        currentFolderName = rootName
        parentStack.clear()
        selectedUri = null
        adapter.setSelected(null)
        loadCurrentFolder()
    }

    private fun handleArchivePicked(data: Intent?) {
        val uri = data?.data ?: return
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        selectedUri = uri.toString()
        adapter.setSelected(selectedUri)
        openExtractScreen(uri)
    }

    private fun openExtractScreen(uri: Uri) {
        val intent = Intent(this, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_ARCHIVE_URI, uri.toString())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(intent)
    }

    private fun queryDocumentName(tree: Uri, documentId: String?): String? {
        if (documentId == null) return null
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

    private fun loadCurrentFolder() {
        val tree = treeUri ?: return
        val documentId = currentDocumentId ?: return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, documentId)
        val items = ArrayList<BrowserItem>()

        try {
            contentResolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                    DocumentsContract.Document.COLUMN_SIZE,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
                ),
                null,
                null,
                null
            )?.use { cursor ->
                val idIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val sizeIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
                val modifiedIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                if (idIndex < 0 || nameIndex < 0) return@use

                while (cursor.moveToNext()) {
                    val id = cursor.getString(idIndex) ?: continue
                    val name = cursor.getString(nameIndex) ?: continue
                    val mime = if (mimeIndex >= 0 && !cursor.isNull(mimeIndex)) {
                        cursor.getString(mimeIndex)
                    } else {
                        null
                    }
                    val isDirectory = mime == DocumentsContract.Document.MIME_TYPE_DIR
                    val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                        cursor.getLong(sizeIndex)
                    } else {
                        -1L
                    }
                    val modified = if (modifiedIndex >= 0 && !cursor.isNull(modifiedIndex)) {
                        cursor.getLong(modifiedIndex)
                    } else {
                        0L
                    }
                    items.add(
                        BrowserItem(
                            name = name,
                            documentId = id,
                            uri = DocumentsContract.buildDocumentUriUsingTree(tree, id),
                            isDirectory = isDirectory,
                            size = size,
                            lastModified = modified
                        )
                    )
                }
            }
        } catch (_: Exception) {
            Toast.makeText(this, R.string.cannot_read_folder, Toast.LENGTH_SHORT).show()
        }

        items.sortWith(Comparator { first, second ->
            if (first.isDirectory != second.isDirectory) {
                if (first.isDirectory) -1 else 1
            } else {
                first.name.compareTo(second.name, ignoreCase = true)
            }
        })

        adapter.setSelected(selectedUri)
        adapter.submit(items)
        updateFolderUi(items.size)
    }

    private fun updateFolderUi(itemCount: Int) {
        emptyState.visibility = View.GONE
        lvBrowser.visibility = View.VISIBLE
        tvFolderTitle.text = currentFolderName ?: rootName ?: getString(R.string.device_storage)
        tvFolderSubtitle.text = getString(R.string.browser_items_count, itemCount)
        tvPath.text = buildPath()
    }

    private fun updateEmptyState() {
        emptyState.visibility = View.VISIBLE
        lvBrowser.visibility = View.GONE
        adapter.submit(emptyList())
        tvFolderTitle.text = getString(R.string.device_storage)
        tvFolderSubtitle.text = getString(R.string.choose_folder_hint)
        tvPath.text = "/"
    }

    private fun buildPath(): String {
        val components = ArrayList<String>()
        for (entry in parentStack) components.add(entry.second)
        val current = currentFolderName ?: rootName
        if (current != null) components.add(current)
        if (components.isEmpty()) return "/"
        return "/" + components.joinToString("/")
    }

    private fun openItem(item: BrowserItem) {
        if (item.isDirectory) {
            val parentId = currentDocumentId ?: return
            val parentName = currentFolderName ?: rootName ?: getString(R.string.device_storage)
            parentStack.add(parentId to parentName)
            currentDocumentId = item.documentId
            currentFolderName = item.name
            selectedUri = null
            adapter.setSelected(null)
            loadCurrentFolder()
        } else {
            selectedUri = item.uri.toString()
            adapter.setSelected(selectedUri)
            openExtractScreen(item.uri)
        }
    }

    private fun goUp() {
        if (parentStack.isEmpty()) return
        val previous = parentStack.removeAt(parentStack.size - 1)
        currentDocumentId = previous.first
        currentFolderName = previous.second
        selectedUri = null
        adapter.setSelected(null)
        loadCurrentFolder()
    }

    private fun showOverflowMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, MENU_OPEN_FOLDER, 0, R.string.open_folder)
        popup.menu.add(0, MENU_OPEN_ARCHIVE, 1, R.string.open_archive)
        popup.menu.add(0, MENU_ABOUT, 2, R.string.about)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MENU_OPEN_FOLDER -> pickFolder()
                MENU_OPEN_ARCHIVE -> pickArchive()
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

    private companion object {
        const val REQUEST_FOLDER = 2001
        const val REQUEST_ARCHIVE = 2002
        const val MENU_OPEN_FOLDER = 1
        const val MENU_OPEN_ARCHIVE = 2
        const val MENU_ABOUT = 3
        const val STATE_TREE = "tree"
        const val STATE_ROOT_ID = "root_id"
        const val STATE_CURRENT_ID = "current_id"
        const val STATE_ROOT_NAME = "root_name"
        const val STATE_CURRENT_NAME = "current_name"
        const val STATE_SELECTED = "selected"
        const val STATE_STACK_IDS = "stack_ids"
        const val STATE_STACK_NAMES = "stack_names"
    }
}
